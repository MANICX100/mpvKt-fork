package live.mehiz.mpvkt.ui.player

import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.core.net.toUri
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.database.MpvKtDatabase
import live.mehiz.mpvkt.database.entities.CustomButtonEntity
import live.mehiz.mpvkt.preferences.AudioPreferences
import live.mehiz.mpvkt.preferences.GesturePreferences
import live.mehiz.mpvkt.preferences.PlayerPreferences
import live.mehiz.mpvkt.ui.custombuttons.CustomButtonsUiState
import live.mehiz.mpvkt.ui.custombuttons.getButtons
import org.koin.java.KoinJavaComponent.inject
import java.lang.ref.WeakReference
import kotlin.properties.ReadOnlyProperty
import kotlin.reflect.KProperty

class PlayerViewModelProviderFactory(
  private val activity: PlayerActivity,
) : ViewModelProvider.Factory {
  @Suppress("UNCHECKED_CAST")
  override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
    return PlayerViewModel(activity) as T
  }
}

@Suppress("TooManyFunctions")
class PlayerViewModel(
  activity: PlayerActivity,
) : ViewModel() {
  private val appContext: Context = activity.applicationContext
  private val activityRef = WeakReference(activity)
  private val audioManager: AudioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
  private val inputMethodManager: InputMethodManager =
    appContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

  private val playerPreferences: PlayerPreferences by inject(PlayerPreferences::class.java)
  private val gesturePreferences: GesturePreferences by inject(GesturePreferences::class.java)
  private val audioPreferences: AudioPreferences by inject(AudioPreferences::class.java)
  private val mpvKtDatabase: MpvKtDatabase by inject(MpvKtDatabase::class.java)
  private val json: Json by inject(Json::class.java)

  init {
    viewModelScope.launch(Dispatchers.IO) {
      try {
        val buttons = mpvKtDatabase.customButtonDao().getCustomButtons().first()
        buttons.firstOrNull { it.id == playerPreferences.primaryCustomButtonId.get() }?.let {
          _primaryButton.update { _ -> it }
          // If the button text is not empty, it has been set buy a lua script in which
          // case we don't want to override it
          if (_primaryButtonTitle.value.isEmpty()) setPrimaryCustomButtonTitle(it)
        }
        activityRef.get()?.setupCustomButtons(buttons)
        _customButtons.update { _ -> CustomButtonsUiState.Success(buttons) }
      } catch (e: Exception) {
        Log.e(TAG, e.message ?: "Unable to fetch buttons")
        _customButtons.update { _ -> CustomButtonsUiState.Error(e.message ?: "Unable to fetch buttons") }
      }
    }
  }

  private val _customButtons = MutableStateFlow<CustomButtonsUiState>(CustomButtonsUiState.Loading)
  val customButtons = _customButtons.asStateFlow()

  private val _primaryButton = MutableStateFlow<CustomButtonEntity?>(null)
  val primaryButton = _primaryButton.asStateFlow()

  private val _primaryButtonTitle = MutableStateFlow("")
  val primaryButtonTitle = _primaryButtonTitle.asStateFlow()

  val paused by MpvEngine.propBoolean["pause"].collectAsState(viewModelScope)
  val pos by MpvEngine.propInt["time-pos"].collectAsState(viewModelScope)
  val duration by MpvEngine.propInt["duration"].collectAsState(viewModelScope)
  private val currentMPVVolume by MpvEngine.propInt["volume"].collectAsState(viewModelScope)

  val currentVolume = MutableStateFlow(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
  private val volumeBoostCap by MpvEngine.propInt["volume-max"].collectAsState(viewModelScope)

  // Parse track-list JSON once off the main thread and share across subtitle and audio consumers.
  private val allTracks: StateFlow<ImmutableList<TrackNode>> = MpvEngine.propNode["track-list"]
    .map { node ->
      runCatching { node?.toObject<List<TrackNode>>(json) }.getOrNull()?.toImmutableList() ?: persistentListOf()
    }
    .flowOn(Dispatchers.Default)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentListOf())

  val subtitleTracks: StateFlow<ImmutableList<TrackNode>> = allTracks
    .map { tracks -> tracks.filter { it.isSubtitle }.toImmutableList() }
    .flowOn(Dispatchers.Default)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentListOf())

  val audioTracks: StateFlow<ImmutableList<TrackNode>> = allTracks
    .map { tracks -> tracks.filter { it.isAudio }.toImmutableList() }
    .flowOn(Dispatchers.Default)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentListOf())

  val chapters = MpvEngine.propNode["chapter-list"]
    .map { node ->
      (runCatching { node?.toObject<List<ChapterNode>>(json) }.getOrNull() ?: emptyList())
        .map { it.toSegment() }
        .toImmutableList()
    }
    .flowOn(Dispatchers.Default)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentListOf())

  private val _controlsShown = MutableStateFlow(true)
  val controlsShown = _controlsShown.asStateFlow()
  private val _seekBarShown = MutableStateFlow(false)
  val seekBarShown = _seekBarShown.asStateFlow()
  private val _areControlsLocked = MutableStateFlow(false)
  val areControlsLocked = _areControlsLocked.asStateFlow()

  val playerUpdate = MutableStateFlow<PlayerUpdates>(PlayerUpdates.None)
  val isBrightnessSliderShown = MutableStateFlow(false)
  val isVolumeSliderShown = MutableStateFlow(false)
  val currentBrightness = MutableStateFlow(
    runCatching {
      Settings.System.getFloat(appContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        .normalize(0f, 255f, 0f, 1f)
    }.getOrElse { 0f },
  )

  val sheetShown = MutableStateFlow(Sheets.None)
  val panelShown = MutableStateFlow(Panels.None)

  // Pair(startingPosition, seekAmount)
  val gestureSeekAmount = MutableStateFlow<Pair<Int, Int>?>(null)

  private val _seekText = MutableStateFlow<String?>(null)
  val seekText = _seekText.asStateFlow()
  private val _doubleTapSeekAmount = MutableStateFlow(0)
  val doubleTapSeekAmount = _doubleTapSeekAmount.asStateFlow()
  private val _isSeekingForwards = MutableStateFlow(false)
  val isSeekingForwards = _isSeekingForwards.asStateFlow()

  private var timerJob: Job? = null
  private val _remainingTime = MutableStateFlow(0)
  val remainingTime = _remainingTime.asStateFlow()

  fun startTimer(seconds: Int) {
    timerJob?.cancel()
    _remainingTime.value = seconds
    if (seconds < 1) return
    timerJob = viewModelScope.launch {
      for (time in seconds downTo 0) {
        _remainingTime.value = time
        delay(1000)
      }
      MpvEngine.setPropertyBoolean("pause", true)
      Toast.makeText(appContext, appContext.getString(R.string.toast_sleep_timer_ended), Toast.LENGTH_SHORT).show()
    }
  }

  fun cycleDecoders() {
    MpvEngine.setPropertyString(
      "hwdec",
      when (Decoder.getDecoderFromValue(MpvEngine.getPropertyString("hwdec-current") ?: return)) {
        Decoder.HWPlus -> Decoder.HW.value
        Decoder.HW -> Decoder.SW.value
        Decoder.SW -> Decoder.HWPlus.value
        Decoder.AutoCopy -> Decoder.SW.value
        Decoder.Auto -> Decoder.SW.value
      },
    )
  }

  fun addAudio(uri: Uri) {
    val url = uri.toString()
    val path = if (url.startsWith("content://")) url.toUri().openContentFd(appContext) else url
    MpvEngine.command("audio-add", path ?: return, "cached")
  }

  fun addSubtitle(uri: Uri) {
    val url = uri.toString()
    val path = if (url.startsWith("content://")) url.toUri().openContentFd(appContext) else url
    MpvEngine.command("sub-add", path ?: return, "cached")
  }

  fun selectSub(id: Int) {
    val selectedSubs = Pair(MpvEngine.getPropertyInt("sid"), MpvEngine.getPropertyInt("secondary-sid"))
    when (id) {
      selectedSubs.first -> Pair(selectedSubs.second, null)
      selectedSubs.second -> Pair(selectedSubs.first, null)
      else -> if (selectedSubs.first != null) Pair(selectedSubs.first, id) else Pair(id, null)
    }.let {
      it.second?.let { id -> MpvEngine.setPropertyInt("secondary-sid", id) }
        ?: MpvEngine.setPropertyBoolean("secondary-sid", false)
      it.first?.let { id -> MpvEngine.setPropertyInt("sid", id) }
        ?: MpvEngine.setPropertyBoolean("sid", false)
    }
  }

  fun pauseUnpause() = MpvEngine.command("cycle", "pause")
  fun pause() = MpvEngine.setPropertyBoolean("pause", true)
  fun unpause() = MpvEngine.setPropertyBoolean("pause", false)

  private val showStatusBar = playerPreferences.showSystemStatusBar.get()
  fun showControls() {
    if (sheetShown.value != Sheets.None || panelShown.value != Panels.None) return
    if (showStatusBar) activityRef.get()?.windowInsetsController?.show(WindowInsetsCompat.Type.statusBars())
    _controlsShown.update { true }
  }

  fun hideControls() {
    activityRef.get()?.windowInsetsController?.hide(WindowInsetsCompat.Type.statusBars())
    _controlsShown.update { false }
  }

  fun hideSeekBar() {
    _seekBarShown.update { false }
  }

  fun showSeekBar() {
    if (sheetShown.value != Sheets.None) return
    _seekBarShown.update { true }
  }

  fun lockControls() {
    _areControlsLocked.update { true }
  }

  fun unlockControls() {
    _areControlsLocked.update { false }
  }

  fun seekBy(offset: Int, precise: Boolean = false) {
    MpvEngine.command("seek", offset.toString(), if (precise) "relative+exact" else "relative")
  }

  fun seekTo(position: Int, precise: Boolean = true) {
    if (position !in 0..(MpvEngine.getPropertyInt("duration") ?: 0)) return
    MpvEngine.command("seek", position.toString(), if (precise) "absolute" else "absolute+keyframes")
  }

  fun changeBrightnessBy(change: Float) {
    changeBrightnessTo(currentBrightness.value + change)
  }

  fun changeBrightnessTo(
    brightness: Float,
  ) {
    val act = activityRef.get() ?: return
    act.window.attributes = act.window.attributes.apply {
      screenBrightness = brightness.coerceIn(0f, 1f).also {
        currentBrightness.update { _ -> it }
      }
    }
  }

  fun displayBrightnessSlider() {
    isBrightnessSliderShown.update { true }
  }

  val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
  fun changeVolumeBy(change: Int) {
    val mpvVolume = MpvEngine.getPropertyInt("volume")
    if ((volumeBoostCap ?: audioPreferences.volumeBoostCap.get()) > 0 && currentVolume.value == maxVolume) {
      if (mpvVolume == 100 && change < 0) changeVolumeTo(currentVolume.value + change)
      val finalMPVVolume = (mpvVolume?.plus(change))?.coerceAtLeast(100) ?: 100
      if (finalMPVVolume in 100..(volumeBoostCap ?: audioPreferences.volumeBoostCap.get()) + 100) {
        changeMPVVolumeTo(finalMPVVolume)
        return
      }
    }
    changeVolumeTo(currentVolume.value + change)
  }

  fun changeVolumeTo(volume: Int) {
    val newVolume = volume.coerceIn(0..maxVolume)
    audioManager.setStreamVolume(
      AudioManager.STREAM_MUSIC,
      newVolume,
      0,
    )
    currentVolume.update { newVolume }
  }

  fun changeMPVVolumeTo(volume: Int) {
    MpvEngine.setPropertyInt("volume", volume)
  }

  fun setMPVVolume(volume: Int) {
    if (volume != currentMPVVolume) displayVolumeSlider()
  }

  fun displayVolumeSlider() {
    isVolumeSliderShown.update { true }
  }

  private fun getDisplayAspectRatio(): Double {
    val act = activityRef.get() ?: return -1.0
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val bounds = act.windowManager.currentWindowMetrics.bounds
      if (bounds.height() > 0) bounds.width() / bounds.height().toDouble() else -1.0
    } else {
      val dm = DisplayMetrics()
      @Suppress("DEPRECATION")
      act.windowManager.defaultDisplay.getRealMetrics(dm)
      if (dm.heightPixels > 0) dm.widthPixels / dm.heightPixels.toDouble() else -1.0
    }
  }

  fun changeVideoAspect(aspect: VideoAspect) {
    val (pan, ratio) = when (aspect) {
      VideoAspect.Crop -> 1.0 to -1.0
      VideoAspect.Fit -> 0.0 to -1.0
      VideoAspect.Stretch -> 0.0 to getDisplayAspectRatio()
    }
    MpvEngine.setPropertyDouble("panscan", pan)
    MpvEngine.setPropertyDouble("video-aspect-override", ratio)
    playerPreferences.videoAspect.set(aspect)
    playerUpdate.update { PlayerUpdates.AspectRatio }
  }

  fun cycleScreenRotations() {
    val act = activityRef.get() ?: return
    act.requestedOrientation = when (act.requestedOrientation) {
      ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
      ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
      ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
      -> {
        playerPreferences.orientation.set(PlayerOrientation.SensorPortrait)
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
      }

      else -> {
        playerPreferences.orientation.set(PlayerOrientation.SensorLandscape)
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
      }
    }
  }

  @Suppress("CyclomaticComplexMethod", "LongMethod")
  fun handleLuaInvocation(property: String, value: String) {
    val data = value
      .removePrefix("\"")
      .removeSuffix("\"")
      .ifEmpty { return }

    when (property.substringAfterLast("/")) {
      "show_text" -> playerUpdate.update { PlayerUpdates.ShowText(data) }
      "toggle_ui" -> {
        when (data) {
          "show" -> showControls()
          "toggle" -> {
            if (controlsShown.value) hideControls() else showControls()
          }

          "hide" -> {
            sheetShown.update { Sheets.None }
            panelShown.update { Panels.None }
            hideControls()
          }
        }
      }

      "show_panel" -> {
        when (data) {
          "subtitle_settings" -> panelShown.update { Panels.SubtitleSettings }
          "subtitle_delay" -> panelShown.update { Panels.SubtitleDelay }
          "audio_delay" -> panelShown.update { Panels.AudioDelay }
          "video_filters" -> panelShown.update { Panels.VideoFilters }
        }
      }

      "set_button_title" -> {
        _primaryButtonTitle.update { _ -> data }
      }

      "reset_button_title" -> {
        _customButtons.value.getButtons().firstOrNull { it.id == playerPreferences.primaryCustomButtonId.get() }?.let {
          setPrimaryCustomButtonTitle(it)
        }
      }

      "seek_to_with_text" -> {
        val parts = data.split("|", limit = 2)
        val seekValue = parts.getOrNull(0)?.toIntOrNull()
        if (seekValue != null) seekToWithText(seekValue, parts.getOrNull(1))
      }

      "seek_by_with_text" -> {
        val parts = data.split("|", limit = 2)
        val seekValue = parts.getOrNull(0)?.toIntOrNull()
        if (seekValue != null) seekByWithText(seekValue, parts.getOrNull(1))
      }

      "seek_by" -> data.toIntOrNull()?.let { seekByWithText(it, null) }
      "seek_to" -> data.toIntOrNull()?.let { seekToWithText(it, null) }
      "toggle_button" -> {
        fun showButton() {
          if (_primaryButton.value == null) {
            _primaryButton.update {
              customButtons.value.getButtons().firstOrNull { it.id == playerPreferences.primaryCustomButtonId.get() }
            }
          }
        }
        when (data) {
          "show" -> showButton()
          "toggle" if _primaryButton.value != null -> showButton()
          else -> _primaryButton.update { null }
        }
      }

      "software_keyboard" -> when (data) {
        "show" -> forceShowSoftwareKeyboard()
        "hide" -> forceHideSoftwareKeyboard()
        "toggle" if !inputMethodManager.isActive -> forceShowSoftwareKeyboard()
        else -> forceHideSoftwareKeyboard()
      }
    }

    MpvEngine.setPropertyString(property, "")
  }

  private fun forceShowSoftwareKeyboard() {
    inputMethodManager.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
  }

  private fun forceHideSoftwareKeyboard() {
    inputMethodManager.toggleSoftInput(InputMethodManager.SHOW_IMPLICIT, 0)
  }

  private fun seekToWithText(seekValue: Int, text: String?) {
    _isSeekingForwards.value = seekValue > 0
    _doubleTapSeekAmount.value = seekValue - (pos ?: return)
    _seekText.update { text }
    seekTo(seekValue, playerPreferences.preciseSeeking.get())
    if (playerPreferences.showSeekBarWhenSeeking.get()) showSeekBar()
  }

  private fun seekByWithText(value: Int, text: String?) {
    _doubleTapSeekAmount.update {
      if (value < 0 && it < 0 || (pos ?: return) + value > (duration ?: return)) 0 else it + value
    }
    _seekText.update { text }
    _isSeekingForwards.value = value > 0
    seekBy(value, playerPreferences.preciseSeeking.get())
    if (playerPreferences.showSeekBarWhenSeeking.get()) showSeekBar()
  }

  private val doubleTapToSeekDuration = gesturePreferences.doubleTapToSeekDuration.get()

  fun updateSeekAmount(amount: Int) {
    _doubleTapSeekAmount.update { amount }
  }

  fun updateSeekText(text: String?) {
    _seekText.update { text }
  }

  fun leftSeek() {
    if ((pos ?: return) > 0) _doubleTapSeekAmount.value -= doubleTapToSeekDuration
    _isSeekingForwards.value = false
    seekBy(-doubleTapToSeekDuration, playerPreferences.preciseSeeking.get())
    if (playerPreferences.showSeekBarWhenSeeking.get()) showSeekBar()
  }

  fun rightSeek() {
    if ((pos ?: return) < (duration ?: return)) {
      _doubleTapSeekAmount.value += doubleTapToSeekDuration
    }
    _isSeekingForwards.value = true
    seekBy(doubleTapToSeekDuration, playerPreferences.preciseSeeking.get())
    if (playerPreferences.showSeekBarWhenSeeking.get()) showSeekBar()
  }

  fun handleLeftDoubleTap() {
    when (gesturePreferences.leftSingleActionGesture.get()) {
      SingleActionGesture.Seek -> {
        leftSeek()
      }

      SingleActionGesture.PlayPause -> {
        pauseUnpause()
      }

      SingleActionGesture.Custom -> {
        MpvEngine.command("keypress", CustomKeyCodes.DoubleTapLeft.keyCode)
      }

      SingleActionGesture.None -> {}
    }
  }

  fun handleCenterDoubleTap() {
    when (gesturePreferences.centerSingleActionGesture.get()) {
      SingleActionGesture.PlayPause -> {
        pauseUnpause()
      }

      SingleActionGesture.Custom -> {
        MpvEngine.command("keypress", CustomKeyCodes.DoubleTapCenter.keyCode)
      }

      SingleActionGesture.Seek -> {}
      SingleActionGesture.None -> {}
    }
  }

  fun handleRightDoubleTap() {
    when (gesturePreferences.rightSingleActionGesture.get()) {
      SingleActionGesture.Seek -> {
        rightSeek()
      }

      SingleActionGesture.PlayPause -> {
        pauseUnpause()
      }

      SingleActionGesture.Custom -> {
        MpvEngine.command("keypress", CustomKeyCodes.DoubleTapRight.keyCode)
      }

      SingleActionGesture.None -> {}
    }
  }

  fun setPrimaryCustomButtonTitle(button: CustomButtonEntity) {
    _primaryButtonTitle.update { _ -> button.title }
  }
}

fun Float.normalize(inMin: Float, inMax: Float, outMin: Float, outMax: Float): Float {
  return (this - inMin) * (outMax - outMin) / (inMax - inMin) + outMin
}

fun CustomButtonEntity.execute() {
  MpvEngine.command("script-message", "call_button_$id")
}

fun CustomButtonEntity.executeLongClick() {
  MpvEngine.command("script-message", "call_button_${id}_long")
}

fun <T> Flow<T>.collectAsState(scope: CoroutineScope, initialValue: T? = null) =
  object : ReadOnlyProperty<Any?, T?> {
    @Volatile
    private var value: T? = initialValue
    init { scope.launch { collect { value = it } } }
    override fun getValue(thisRef: Any?, property: KProperty<*>) = value
  }
