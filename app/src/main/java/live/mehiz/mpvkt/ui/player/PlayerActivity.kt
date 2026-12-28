package live.mehiz.mpvkt.ui.player

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.MediaStore
import android.util.Log
import android.util.Rational
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.core.net.toUri
import androidx.core.text.isDigitsOnly
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import com.github.k1rakishou.fsaf.FileManager
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import live.mehiz.mpvkt.BuildConfig
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.database.entities.CustomButtonEntity
import live.mehiz.mpvkt.database.entities.PlaybackStateEntity
import live.mehiz.mpvkt.domain.playbackstate.repository.PlaybackStateRepository
import live.mehiz.mpvkt.preferences.AdvancedPreferences
import live.mehiz.mpvkt.preferences.AudioPreferences
import live.mehiz.mpvkt.preferences.GesturePreferences
import live.mehiz.mpvkt.preferences.PlayerPreferences
import live.mehiz.mpvkt.preferences.SubtitlesPreferences
import live.mehiz.mpvkt.ui.player.controls.PlayerControls
import live.mehiz.mpvkt.ui.theme.MpvKtTheme
import live.mehiz.mpvkt.util.ConfigDirs
import live.mehiz.mpvkt.util.NativePerfBridge
import org.koin.android.ext.android.inject
import java.io.File
import kotlin.math.roundToInt

@Suppress("TooManyFunctions", "LargeClass")
class PlayerActivity : ComponentActivity() {

  private val viewModel: PlayerViewModel by viewModels<PlayerViewModel> { PlayerViewModelProviderFactory(this) }
  private val playerObserver by lazy { PlayerObserver(this) }
  private val playbackStateRepository: PlaybackStateRepository by inject()
  val player by lazy { MPVView(this) }
  private val controlsView by lazy { ComposeView(this) }
  private val rootLayout by lazy {
    FrameLayout(this).apply {
      setBackgroundColor(android.graphics.Color.BLACK)
      fitsSystemWindows = false
      val matchParent = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
      )
      addView(player, FrameLayout.LayoutParams(matchParent.width, matchParent.height, Gravity.CENTER))
      addView(controlsView, matchParent)
    }
  }
  val windowInsetsController by lazy { WindowCompat.getInsetsController(window, window.decorView) }
  val audioManager by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
  private var mediaSession: MediaSession? = null
  private val playerPreferences: PlayerPreferences by inject()
  private val audioPreferences: AudioPreferences by inject()
  private val subtitlesPreferences: SubtitlesPreferences by inject()
  private val advancedPreferences: AdvancedPreferences by inject()
  private val gesturePreferences: GesturePreferences by inject()
  private val fileManager: FileManager by inject()

  private var fileName = ""
  private var mediaPlaybackService: MediaPlaybackService? = null
  private var serviceBound = false
  private var perfBoostHandle = 0L
  private val boostLock = Any()
  private var restoreJob: Job? = null
  private var lastContainerFps = 0.0
  private var lastPlaybackSpeed = 1.0
  private var localPlayback = false
  private var skipsLateFrames = false
  private var speedMonitor: Job? = null
  private var playbackPaused = true
  private var reducedSpeed: Double? = null
  private var originalSpeed: Double? = null

  private var audioFocusRequest: AudioFocusRequestCompat? = null
  private var wasPausedBeforeFocusLoss: Boolean? = null
  private var wasDucked = false

  private val pipRect = android.graphics.Rect()
  private var hasPipRect = false
  val isPipSupported by lazy {
    packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
  }
  private var pipReceiver: BroadcastReceiver? = null

  private val noisyReceiver = object : BroadcastReceiver() {
    var initialized = false
    override fun onReceive(context: Context?, intent: Intent?) {
      if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
        viewModel.pause()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      }
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    setContentView(rootLayout)

    val initialIntent = intent
    val probe = probeLocalVideo(initialIntent)
    setupMPV()
    perfBoostHandle = NativePerfBridge.beginPlaybackBoost()
    setupAudio()
    setupMediaSession()
    if (Log.isLoggable("MpvBenchmark", Log.DEBUG)) {
      lifecycleScope.launch {
        val keys = arrayOf(
          "time-pos", "avsync", "frame-drop-count", "decoder-frame-drop-count", "mistimed-frame-count",
          "vo-delayed-frame-count", "hwdec-current", "current-ao", "speed", "audio-pts", "demuxer-cache-duration",
          "audio-delay", "eof-reached", "video-sync", "pause", "estimated-frame-number",
        )
        while (!player.isExiting) {
          delay(50)
          Log.i("MpvBenchmark", keys.joinToString(" ") { MpvEngine.getPropertyString(it) ?: "-" })
        }
      }
    }
    lifecycleScope.launch {
      val aspect = probe?.await() ?: 0.0
      if (player.isExiting || initialIntent !== intent) return@launch
      getPlayableUri(intent)?.let {
        configurePlayback(it)
        if (localPlayback) player.enableDirectOutput(aspect)
        player.playFile(it)
      }
    }
    setOrientation()

    controlsView.setContent {
      MpvKtTheme {
        PlayerControls(
          viewModel = viewModel,
          onBackPress = ::finish,
          modifier = if (isPipSupported) {
            Modifier.onGloballyPositioned {
              val b = it.boundsInWindow()
              pipRect.set(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
              hasPipRect = true
            }
          } else {
            Modifier
          },
        )
      }
    }
  }

  private fun probeLocalVideo(intent: Intent) = intent.data?.takeIf { uri ->
    val media = uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY &&
      uri.pathSegments.getOrNull(1) in listOf("video", "file")
    val local = uri.scheme == "file" || media
    val mp4 = intent.type == "video/mp4" || uri.path?.endsWith(".mp4", ignoreCase = true) == true
    val speed = requestedSpeed() ?: playerPreferences.defaultSpeed.get().toDouble()
    val eligible = local && mp4 && speed <= 1.0
    eligible && intent.action == Intent.ACTION_VIEW && !intent.hasExtra("subs")
  }?.let { lifecycleScope.async(Dispatchers.IO) { player.probeDirectOutput(it) } }

  private fun getPlayableUri(intent: Intent): String? {
    val uri = parsePathFromIntent(intent)
    return if (uri?.startsWith("content://") == true) uri.toUri().openContentFd(this) else uri
  }

  private fun configurePlayback(path: String) {
    speedMonitor?.cancel()
    reducedSpeed = null
    originalSpeed = null
    // MediaStore can expose local media through an fd or a per-user mount.
    // Keep network buffering for arbitrary providers, including cloud pickers.
    val uri = intent.data
    localPlayback = path.startsWith("/storage/emulated/") || path.startsWith("/sdcard/") ||
      (uri?.authority == MediaStore.AUTHORITY && uri.pathSegments.getOrNull(1) in listOf("video", "audio", "file"))
    MpvEngine.setPropertyString("cache", if (localPlayback) "no" else "auto")
    val speed = requestedSpeed() ?: playerPreferences.defaultSpeed.get().toDouble()
    if (MpvEngine.getPropertyDouble("speed") != speed) MpvEngine.setPropertyDouble("speed", speed)
    updateReadahead(speed)
    updateFrameSkipping(speed)
  }

  // Above 1x, let the decoder skip frames no other frame needs once video runs
  // late. That recovers sync sooner than decoding frames the output discards.
  private fun updateFrameSkipping(speed: Double) {
    val skip = speed > 1.0
    // Leave a framedrop mode from the user's mpv.conf alone.
    if (skip == skipsLateFrames || (skip && MpvEngine.getPropertyString("framedrop") != "vo")) return
    MpvEngine.setPropertyString("framedrop", if (skip) "decoder+vo" else "vo")
    skipsLateFrames = skip
  }

  // Scale the threaded demuxer reserve with playback speed.
  private fun updateReadahead(speed: Double) {
    val seconds = when {
      !localPlayback -> 3.0
      speed <= 1.0 -> 0.125
      else -> speed.coerceAtMost(6.0)
    }
    MpvEngine.setPropertyDouble("demuxer-readahead-secs", seconds)
  }

  private fun requestedSpeed(): Double? =
    intent.getFloatExtra("playback_speed", Float.NaN).takeIf { it in 0.25f..6f }?.toDouble()

  // Dropping late output frames cannot help when the decoder itself falls behind.
  // Check media-time error in wall-clock units, and ignore isolated clock jumps.
  private fun monitorSpeed(speed: Double) {
    speedMonitor?.cancel()
    if (speed != reducedSpeed) {
      reducedSpeed = null
      originalSpeed = null
    }
    if (speed <= 1.0 || playbackPaused) return
    speedMonitor = lifecycleScope.launch {
      var previousLag = 0.0
      if (reducedSpeed != null) delay(600)
      while (!player.isExiting) {
        delay(if (speed >= 3.0) 50L else 100L)
        val lag = (MpvEngine.getPropertyDouble("avsync") ?: 0.0) / speed
        // A speed change can produce a large but shrinking error as queued audio drains.
        if (previousLag > 0.035 && lag >= previousLag && canReduceSpeed(speed)) {
          reduceSpeed(speed)
          break
        }
        previousLag = lag
      }
    }
  }

  private fun canReduceSpeed(speed: Double): Boolean =
    MpvEngine.getPropertyBoolean("seeking") == false &&
      MpvEngine.getPropertyBoolean("paused-for-cache") != true &&
      MpvEngine.getPropertyDouble("speed") == speed

  private fun reduceSpeed(speed: Double) {
    // Leave 25% decoding headroom, rounding down to a quarter-speed step.
    val next = (speed * 3).toInt().coerceAtLeast(4) / 4.0
    if (originalSpeed == null) originalSpeed = speed
    reducedSpeed = next
    val audioPosition = MpvEngine.getPropertyDouble("audio-pts")?.takeIf { it.isFinite() && it >= 0.0 }
    MpvEngine.setPropertyDouble("speed", next)
    // Flush frames queued at the old speed. Never seek a live stream.
    if (localPlayback && audioPosition != null && MpvEngine.getPropertyBoolean("seekable") == true) {
      MpvEngine.command("seek", audioPosition.toString(), "absolute+exact")
    }
    viewModel.playerUpdate.value = PlayerUpdates.ShowText(getString(R.string.speed_reduced_for_sync, next))
  }

  override fun onDestroy() {
    Log.d(TAG, "Exiting")
    audioFocusRequest?.let {
      AudioManagerCompat.abandonAudioFocusRequest(audioManager, it)
    }
    audioFocusRequest = null
    wasPausedBeforeFocusLoss = null
    wasDucked = false
    mediaSession?.let {
      it.isActive = false
      it.release()
    }
    mediaSession = null
    if (noisyReceiver.initialized) {
      runCatching { unregisterReceiver(noisyReceiver) }
      noisyReceiver.initialized = false
    }
    pipReceiver?.let {
      runCatching { unregisterReceiver(it) }
      pipReceiver = null
    }
    if (serviceBound) {
      runCatching { unbindService(serviceConnection) }
      serviceBound = false
      mediaPlaybackService = null
    }

    player.isExiting = true
    if (isFinishing) {
      MpvEngine.command("stop")
    }
    MpvEngine.removeObserver(playerObserver)
    // Call player.destroyPlayer() so BaseMPVView removes its SurfaceHolder.Callback and detaches MpvEngine
    player.destroyPlayer()
    synchronized(boostLock) {
      NativePerfBridge.endPlaybackBoost(perfBoostHandle)
      perfBoostHandle = 0L
    }

    super.onDestroy()
  }

  override fun onPause() {
    if (!isInPictureInPictureMode &&
      !playerPreferences.automaticBackgroundPlayback.get()
    ) {
      viewModel.pause()
    }
    saveVideoPlaybackState(fileName)
    super.onPause()
  }

  override fun finish() {
    setReturnIntent()
    super.finish()
  }

  override fun onStop() {
    saveVideoPlaybackState(fileName)
    if (!serviceBound && playerPreferences.automaticBackgroundPlayback.get()) {
      startBackgroundPlayback()
    } else {
      viewModel.pause()
      if (serviceBound) {
        runCatching { unbindService(serviceConnection) }
        serviceBound = false
        mediaPlaybackService = null
      }
    }
    window.attributes.screenBrightness.let {
      if (playerPreferences.rememberBrightness.get() && it != -1f) {
        playerPreferences.defaultBrightness.set(it)
      }
    }
    super.onStop()
  }

  @SuppressLint("NewApi")
  override fun onUserLeaveHint() {
    if (isPipSupported && viewModel.paused == false && playerPreferences.automaticallyEnterPip.get()) {
      enterPictureInPictureMode()
    }
    super.onUserLeaveHint()
  }

  @SuppressLint("NewApi")
  override fun onBackPressed() {
    if (isPipSupported && viewModel.paused == false && playerPreferences.automaticallyEnterPip.get()) {
      if (viewModel.sheetShown.value == Sheets.None && viewModel.panelShown.value == Panels.None) {
        enterPictureInPictureMode()
      }
    } else {
      super.onBackPressed()
    }
  }

  override fun onStart() {
    super.onStart()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isPipSupported) {
      setPictureInPictureParams(createPipParams())
    }
    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.setFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    rootLayout.systemUiVisibility =
      View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
      View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
      View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
      View.SYSTEM_UI_FLAG_LOW_PROFILE
    windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
    windowInsetsController.hide(WindowInsetsCompat.Type.navigationBars())
    windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    requestMaxDisplayRefreshRate()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      window.attributes.layoutInDisplayCutoutMode = if (playerPreferences.drawOverDisplayCutout.get()) {
        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
      } else {
        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
      }
    }

    if (playerPreferences.rememberBrightness.get()) {
      playerPreferences.defaultBrightness.get().let {
        if (it != -1f) viewModel.changeBrightnessTo(it)
      }
    }

    if (serviceBound) {
      endBackgroundPlayback()
    }
  }

  private fun copyMPVAssets() {
    val stamp = File(filesDir, ".assets_v${BuildConfig.VERSION_CODE}")
    val assetsReady = stamp.exists() &&
      File(filesDir, "fonts.conf").exists() &&
      File(filesDir, "cacert.pem").exists()
    if (!assetsReady) {
      try {
        Utils.copyAssets(this@PlayerActivity)
        stamp.createNewFile()
      } catch (e: Exception) {
        Log.e(TAG, "Failed to copy MPV assets: ${e.message}")
      }
      try {
        copyMPVScripts()
      } catch (e: Exception) {
        Log.e(TAG, "Failed to copy MPV scripts: ${e.message}")
      }
    } else {
      val scriptFile = File(File(ConfigDirs.configPath(this), "scripts"), "mpvkt.lua")
      if (!scriptFile.exists()) {
        runCatching { copyMPVScripts() }
      }
    }
    try {
      copyMPVConfigFiles()
    } catch (e: Exception) {
      Log.e(TAG, "Failed to copy MPV config files: ${e.message}")
    }
    // Non-blocking background sync of public assets and fonts to minimize startup TTFF
    lifecycleScope.launch(Dispatchers.IO) {
      syncInternalAssetsToPublicConfig()
      try {
        copyMPVFonts()
      } catch (e: Exception) {
        Log.e(TAG, "Failed to copy fonts: ${e.message}")
      }
    }
  }

  private fun syncInternalAssetsToPublicConfig() {
    try {
      val publicConfigDir = ConfigDirs.configDir(this@PlayerActivity)
      filesDir.listFiles()?.filter { it.isFile }?.forEach { file ->
        val dest = File(publicConfigDir, file.name)
        if (!dest.exists() || dest.length() != file.length()) {
          runCatching {
            dest.parentFile?.mkdirs()
            file.copyTo(dest, overwrite = true)
          }.onFailure { e ->
            Log.e(TAG, "Failed to copy ${file.name} to config dir: ${e.message}")
          }
        }
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed to copy assets to public config dir: ${e.message}")
    }
  }

  private fun requestMaxDisplayRefreshRate() {
    runCatching {
      val currentDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        display
      } else {
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay
      }
      val currentMode = currentDisplay?.mode
      val bestMode = if (currentDisplay != null && currentMode != null) {
        currentDisplay.supportedModes
          .filter { it.physicalWidth == currentMode.physicalWidth && it.physicalHeight == currentMode.physicalHeight }
          .maxByOrNull { it.refreshRate }
      } else {
        null
      }
      bestMode?.let { player.updateSurfaceFrameRate(it.refreshRate) }
      if (bestMode != null && window.attributes.preferredDisplayModeId != bestMode.modeId) {
        window.attributes = window.attributes.apply {
          preferredDisplayModeId = bestMode.modeId
        }
      }
    }
  }

  private fun updateEffectivePlaybackCadence() {
    val fps = lastContainerFps
    if (fps <= 0.0) return
    val effectiveFps = (fps * lastPlaybackSpeed).coerceIn(1.0, 240.0)
    val targetNs = (1_000_000_000.0 / effectiveFps).toLong()
    synchronized(boostLock) {
      NativePerfBridge.updateTargetFrameDuration(perfBoostHandle, targetNs)
    }
  }

  private fun setupMPV() {
    copyMPVAssets()
    val configPath = ConfigDirs.configPath(this)
    val cachePath = ConfigDirs.cachePath(this)
    player.initializePlayer(configPath, cachePath)
    // Use public watch_later dir so Syncthing can sync resume positions
    MpvEngine.setOptionString("watch-later-directory", ConfigDirs.watchLaterPath(this))
    MpvEngine.setOptionString("save-watch-later", "yes")
    MpvEngine.addObserver(playerObserver)
  }

  private fun setupAudio() {
    audioPreferences.audioChannels.get().let { MpvEngine.setPropertyString(it.property, it.value) }

    val request = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN).also {
      it.setAudioAttributes(
        AudioAttributesCompat.Builder().setUsage(AudioAttributesCompat.USAGE_MEDIA)
          .setContentType(AudioAttributesCompat.CONTENT_TYPE_MUSIC).build(),
      )
      it.setOnAudioFocusChangeListener(audioFocusChangeListener)
    }.build()
    AudioManagerCompat.requestAudioFocus(audioManager, request).let {
      if (it == AudioManager.AUDIOFOCUS_REQUEST_FAILED) return@let
      audioFocusRequest = request
    }
  }

  private fun copyMPVConfigFiles() {
    val applicationPath = ConfigDirs.configPath(this)
    val storageUri = advancedPreferences.mpvConfStorageUri.get()
    if (storageUri.isNotBlank()) {
      val copied = runCatching {
        val mpvConf = fileManager.fromUri(storageUri.toUri())
          ?: error("Couldn't resolve mpvConfig directory")
        if (!fileManager.exists(mpvConf)) error("Couldn't access mpv configuration directory")
        fileManager.copyDirectoryWithContent(mpvConf, fileManager.fromPath(applicationPath), true)
      }.onFailure { e ->
        Log.e("PlayerActivity", "Couldn't copy mpv configuration files: ${e.message}")
      }.isSuccess
      if (copied) return
    }
    // Preserve externally managed/synced mpv.conf & input.conf when in-app preference is empty
    val prefMpvConf = advancedPreferences.mpvConf.get()
    val mpvConfFile = File(applicationPath, "mpv.conf")
    if (prefMpvConf.isNotEmpty() || !mpvConfFile.exists()) {
      writeIfChanged(mpvConfFile, prefMpvConf)
    }
    val prefInputConf = advancedPreferences.inputConf.get()
    val inputConfFile = File(applicationPath, "input.conf")
    if (prefInputConf.isNotEmpty() || !inputConfFile.exists()) {
      writeIfChanged(inputConfFile, prefInputConf)
    }
  }

  private fun copyMPVScripts() {
    val applicationPath = ConfigDirs.configPath(this)
    val scriptsDir = File(applicationPath, "scripts").apply { mkdirs() }

    val scriptContent = assets.open("mpvkt.lua").bufferedReader().use { it.readText() }
    writeIfChanged(File(scriptsDir, "mpvkt.lua"), scriptContent)
  }

  private fun writeIfChanged(file: File, content: String) {
    if (file.exists() && runCatching { file.readText() }.getOrNull() == content) return
    file.parentFile?.mkdirs()
    file.writeText(content)
  }

  fun setupCustomButtons(buttons: List<CustomButtonEntity>) {
    val applicationPath = ConfigDirs.configPath(this)
    val scriptsDir = File(applicationPath, "scripts").apply { mkdirs() }
    val file = File(scriptsDir, "custombuttons.lua")

    if (buttons.isEmpty()) {
      if (file.exists()) file.delete()
      return
    }

    val customButtonsContent = buildString {
      appendLine("local lua_modules = mp.find_config_file('scripts')")
      appendLine("if lua_modules then")
      appendLine("package.path = package.path .. ';' .. lua_modules .. '/?.lua;' .. lua_modules .. '/?/init.lua'")
      appendLine("end")
      appendLine("local mpvkt = require 'mpvkt'")
      buttons.forEach { button ->
        appendLine("function button${button.id}()")
        appendLine(button.content)
        appendLine("end")
        appendLine("mp.register_script_message('call_button_${button.id}', button${button.id})")
        appendLine("function button${button.id}long()")
        appendLine(button.longPressContent)
        appendLine("end")
        appendLine("mp.register_script_message('call_button_${button.id}_long', button${button.id}long)")
      }
    }

    writeIfChanged(file, customButtonsContent)
    MpvEngine.command("load-script", file.absolutePath)
  }

  private fun copyDefaultSubfont(cachePath: String) {
    val subfontFile = File(cachePath, "subfont.ttf")
    if (subfontFile.exists()) return
    subfontFile.parentFile?.mkdirs()
    resources.assets.open("subfont.ttf").use { input ->
      subfontFile.outputStream().use { output -> input.copyTo(output) }
    }
  }

  private fun copyMPVFonts() {
    try {
      val cachePath = ConfigDirs.cachePath(this)
      copyDefaultSubfont(cachePath)

      val fontsFolderUri = subtitlesPreferences.fontsFolder.get()
      val fontsDir = fontsFolderUri.takeIf { it.isNotBlank() }?.let { fileManager.fromUri(it.toUri()) }
      if (fontsDir != null && fileManager.exists(fontsDir)) {
        fileManager.copyDirectoryWithContent(fontsDir, fileManager.fromPath(cachePath), false)
      }
    } catch (e: Exception) {
      Log.e("PlayerActivity", "Couldn't copy fonts to application directory: ${e.message}")
    }
  }

  private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener {
    when (it) {
      AudioManager.AUDIOFOCUS_LOSS,
      AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
      -> {
        if (wasPausedBeforeFocusLoss == null) {
          wasPausedBeforeFocusLoss = viewModel.paused ?: false
        }
        viewModel.pause()
      }

      AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
        if (!wasDucked) {
          wasDucked = true
          MpvEngine.command("multiply", "volume", "0.5")
        }
      }

      AudioManager.AUDIOFOCUS_GAIN -> {
        if (wasDucked) {
          wasDucked = false
          MpvEngine.command("multiply", "volume", "2")
        }
        if (wasPausedBeforeFocusLoss == false) {
          viewModel.unpause()
        }
        wasPausedBeforeFocusLoss = null
      }

      AudioManager.AUDIOFOCUS_REQUEST_FAILED -> {
        Log.d("PlayerActivity", "didn't get audio focus")
      }
    }
  }

  override fun onResume() {
    super.onResume()

    viewModel.currentVolume.update {
      audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).also {
        if (it < viewModel.maxVolume) viewModel.changeMPVVolumeTo(100)
      }
    }
  }

  private val serviceConnection = object : ServiceConnection {
    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
      val binder = service as MediaPlaybackService.MediaPlaybackBinder
      val boundService = binder.getService()
      mediaPlaybackService = boundService
      serviceBound = true

      val title = fileName
      val artist = MpvEngine.getPropertyString("metadata/artist") ?: ""
      boundService.setMediaInfo(title = title, artist = artist, thumbnail = null)
      lifecycleScope.launch(Dispatchers.IO) {
        val thumbnail = runCatching { MpvEngine.grabThumbnail(512) }.getOrNull()
        withContext(Dispatchers.Main) {
          if (serviceBound && mediaPlaybackService === boundService && thumbnail != null) {
            boundService.setMediaInfo(title = title, artist = artist, thumbnail = thumbnail)
          }
        }
      }
    }

    override fun onServiceDisconnected(name: ComponentName?) {
      mediaPlaybackService = null
      serviceBound = false
    }
  }

  private fun startBackgroundPlayback() {
    val intent = Intent(this, MediaPlaybackService::class.java)
    startService(intent)
    bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
  }

  private fun endBackgroundPlayback() {
    if (serviceBound) {
      runCatching { unbindService(serviceConnection) }
      serviceBound = false
    }
    stopService(Intent(this, MediaPlaybackService::class.java))
    mediaPlaybackService = null
  }

  private fun setIntentExtras(extras: Bundle?) {
    if (extras == null) return

    extras.getString("title")?.let { MpvEngine.setPropertyString("force-media-title", it) }
    if (extras.containsKey("position")) MpvEngine.setPropertyInt("time-pos", extras.getInt("position") / 1000)

    // subtitles
    if (extras.containsKey("subs")) {
      val subList = Utils.getParcelableArray<Uri>(extras, "subs")
      val subsToEnable = Utils.getParcelableArray<Uri>(extras, "subs.enable")

      for (suburi in subList) {
        val subfile = suburi.resolveUri(this) ?: continue
        val flag = if (subsToEnable.any { it == suburi }) "select" else "auto"

        Log.v(TAG, "Adding subtitles from intent extras: $subfile")
        MpvEngine.command("sub-add", subfile, flag)
      }
    }

    extras.getStringArray("headers")?.let { headers ->
      if (headers.size >= 2 && headers[0].startsWith("User-Agent", true)) {
        MpvEngine.setPropertyString("user-agent", headers[1])
      }
      val headersString = headers.asSequence().drop(2).chunked(2)
        .filter { it.size == 2 }
        .associate { it[0] to it[1] }
        .map { "${it.key}: ${it.value.replace(",", "\\,")}" }
        .joinToString(",")
      if (headersString.isNotEmpty()) {
        MpvEngine.setPropertyString("http-header-fields", headersString)
      }
    }
  }

  @Suppress("NestedBlockDepth")
  private fun parsePathFromIntent(intent: Intent): String? {
    return when (intent.action) {
      Intent.ACTION_VIEW -> intent.data?.resolveUri(this)
      Intent.ACTION_SEND -> {
        if (intent.hasExtra(Intent.EXTRA_STREAM)) {
          intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.resolveUri(this)
        } else {
          intent.getStringExtra(Intent.EXTRA_TEXT)?.let {
            val uri = it.trim().toUri()
            if (uri.isHierarchical && !uri.isRelative) uri.resolveUri(this) else null
          }
        }
      }

      else -> intent.getStringExtra("uri")
    }
  }

  private fun getFileName(intent: Intent): String {
    val uri = if (intent.type == "text/plain") {
      intent.getStringExtra(Intent.EXTRA_TEXT)?.toUri()
    } else {
      (intent.data ?: intent.getParcelableExtra(Intent.EXTRA_STREAM))
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && uri != null && uri.scheme == "content") {
      runCatching {
        contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null)?.use { cursor ->
          if (cursor.moveToFirst()) return cursor.getString(0)
        }
      }
    }
    return uri?.lastPathSegment?.substringAfterLast("/") ?: uri?.path ?: ""
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    if (!isInPictureInPictureMode) {
      viewModel.changeVideoAspect(playerPreferences.videoAspect.get())
    } else {
      viewModel.hideControls()
    }
    super.onConfigurationChanged(newConfig)
  }

  internal fun onObserverEvent(property: String, value: Boolean) {
    if (player.isExiting) return
    if (property == "pause") {
      playbackPaused = value
      if (value) speedMonitor?.cancel() else monitorSpeed(lastPlaybackSpeed)
    }
    when (property) {
      "pause" if value -> window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      "pause" -> window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      "eof-reached" if value && playerPreferences.closeAfterReachingEndOfVideo.get() -> finishAndRemoveTask()
    }
  }

  internal fun onObserverEvent(property: String, value: String) {
    if (player.isExiting) return
    if ((property == "sid" || property == "secondary-sid") && value.toIntOrNull() != null) player.useGpu()
    when (property.substringBeforeLast("/")) {
      "user-data/mpvkt" -> viewModel.handleLuaInvocation(property, value)
    }
  }

  @SuppressLint("NewApi")
  internal fun onObserverEvent(property: String, value: Double) {
    if (player.isExiting) return
    when (property) {
      "video-params/aspect" -> {
        player.updateDirectAspect(value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isPipSupported) {
          setPictureInPictureParams(createPipParams())
        }
      }

      "container-fps" -> {
        lastContainerFps = value
        updateEffectivePlaybackCadence()
      }

      "speed" -> {
        // The direct surface can block the decoder when playback outruns the display.
        if (value > 1.0) player.useGpu()
        lastPlaybackSpeed = value
        monitorSpeed(value)
        if (localPlayback) updateReadahead(value)
        updateFrameSkipping(value)
        updateEffectivePlaybackCadence()
      }
    }
  }

  internal fun event(eventId: Int) {
    if (player.isExiting) return
    when (eventId) {
      MPV.mpvEvent.MPV_EVENT_FILE_LOADED -> {
        fileName = getFileName(intent)
        setIntentExtras(intent.extras)
        val mediaTitle = MpvEngine.getPropertyString("media-title")
        if (mediaTitle.isNullOrBlank() || mediaTitle.isDigitsOnly()) {
          MpvEngine.setPropertyString("media-title", fileName)
        }
        restoreJob?.cancel()
        restoreJob = lifecycleScope.launch {
          loadVideoPlaybackState(fileName)
        }
        setOrientation()
        viewModel.changeVideoAspect(playerPreferences.videoAspect.get())
      }

      MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
        player.isExiting = false
        player.verifyDirectOutput()
        MpvEngine.getPropertyDouble("container-fps")?.let { lastContainerFps = it }
        MpvEngine.getPropertyDouble("speed")?.let { lastPlaybackSpeed = it }
        monitorSpeed(lastPlaybackSpeed)
        updateEffectivePlaybackCadence()
        lifecycleScope.launch(Dispatchers.Default) {
          // Never pass a closed ADPF session to the worker during teardown.
          synchronized(boostLock) {
            if (!player.isExiting) NativePerfBridge.refreshBoostThreads(perfBoostHandle)
          }
        }
      }
    }
  }

  private fun speedToSave(): Double {
    val current = MpvEngine.getPropertyDouble("speed") ?: playerPreferences.defaultSpeed.get().toDouble()
    return originalSpeed?.takeIf { current == reducedSpeed } ?: current
  }

  private fun saveVideoPlaybackState(mediaTitle: String) {
    if (mediaTitle.isBlank() || player.isExiting) return
    // Snapshot mpv properties synchronously on the main thread before IO dispatch
    // to prevent races or NPEs if mpv is destroyed concurrently.
    val savePos = playerPreferences.savePositionOnQuit.get()
    val pos = viewModel.pos ?: 0
    val duration = viewModel.duration ?: 0
    val playbackSpeed = speedToSave()
    val sid = player.sid
    val subDelay = ((MpvEngine.getPropertyDouble("sub-delay") ?: 0.0) * 1000).toInt()
    val subSpeed = MpvEngine.getPropertyDouble("sub-speed") ?: 1.0
    val secondarySid = player.secondarySid
    val secondarySubDelay = ((MpvEngine.getPropertyDouble("secondary-sub-delay") ?: 0.0) * 1000).toInt()
    val aid = player.aid
    val audioDelay = ((MpvEngine.getPropertyDouble("audio-delay") ?: 0.0) * 1000).roundToInt()

    lifecycleScope.launch(NonCancellable + Dispatchers.IO) {
      val oldState = if (savePos) null else playbackStateRepository.getVideoDataByTitle(mediaTitle)
      Log.d(TAG, "Saving playback state")
      playbackStateRepository.upsert(
        PlaybackStateEntity(
          mediaTitle = mediaTitle,
          lastPosition = if (savePos) {
            if (pos < duration - 1) pos else 0
          } else {
            oldState?.lastPosition ?: 0
          },
          playbackSpeed = playbackSpeed,
          sid = sid,
          subDelay = subDelay,
          subSpeed = subSpeed,
          secondarySid = secondarySid,
          secondarySubDelay = secondarySubDelay,
          aid = aid,
          audioDelay = audioDelay,
        ),
      )
    }
  }

  private suspend fun loadVideoPlaybackState(mediaTitle: String) {
    val state = if (mediaTitle.isBlank()) null else playbackStateRepository.getVideoDataByTitle(mediaTitle)
    if (player.isExiting || mediaTitle != fileName) return
    val getDelay: (Int, Int?) -> Double = { preferenceDelay, stateDelay ->
      (stateDelay ?: preferenceDelay) / 1000.0
    }
    val subDelay = getDelay(subtitlesPreferences.defaultSubDelay.get(), state?.subDelay)
    val secondarySubDelay = getDelay(subtitlesPreferences.defaultSecondarySubDelay.get(), state?.secondarySubDelay)
    val audioDelay = getDelay(audioPreferences.defaultAudioDelay.get(), state?.audioDelay)
    state?.let {
      player.sid = it.sid
      player.secondarySid = it.secondarySid
      player.aid = it.aid
      MpvEngine.setPropertyDouble("sub-delay", subDelay)
      MpvEngine.setPropertyDouble("secondary-sub-delay", secondarySubDelay)
      if (requestedSpeed() == null) MpvEngine.setPropertyDouble("speed", it.playbackSpeed)
    }
    // mpv retains the previous file's offset when loading another file in this activity.
    if (MpvEngine.getPropertyDouble("audio-delay") != audioDelay) {
      MpvEngine.setPropertyDouble("audio-delay", audioDelay)
    }
    if (!intent.hasExtra("position") && playerPreferences.savePositionOnQuit.get()) {
      state?.lastPosition?.let { if (it != 0) MpvEngine.setPropertyInt("time-pos", it) }
    }
    MpvEngine.setPropertyDouble("sub-speed", state?.subSpeed ?: subtitlesPreferences.defaultSubSpeed.get().toDouble())
  }

  private fun setReturnIntent() {
    Log.d(TAG, "setting return intent")
    setResult(
      RESULT_OK,
      Intent(RESULT_INTENT).apply {
        viewModel.pos?.let { putExtra("position", it * 1000) }
        viewModel.duration?.let { putExtra("duration", it * 1000) }
      },
    )
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)

    getPlayableUri(intent)?.let {
      restoreJob?.cancel()
      setIntent(intent)
      player.useGpu()
      configurePlayback(it)
      MpvEngine.command("loadfile", it)
    }
  }

  @RequiresApi(Build.VERSION_CODES.O)
  fun createPipParams(): PictureInPictureParams {
    val builder = PictureInPictureParams.Builder()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      builder.setTitle(MpvEngine.getPropertyString("media-title") ?: fileName)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val autoEnter = playerPreferences.automaticallyEnterPip.get()
      builder.setAutoEnterEnabled(viewModel.paused == false && autoEnter)
      builder.setSeamlessResizeEnabled(viewModel.paused == false && autoEnter)
    }
    builder.setActions(createPipActions(this, viewModel.paused == true))
    if (hasPipRect) builder.setSourceRectHint(pipRect)
    val height = MpvEngine.getPropertyInt("video-params/h") ?: 0
    val aspect = player.getVideoOutAspect() ?: 0.0
    if (height > 0 && aspect > 0.0) {
      val width = (height * aspect).toInt()
      if (width > 0) {
        val rational = Rational(height, width).toFloat()
        if (rational in 0.42..2.38) builder.setAspectRatio(Rational(width, height))
      }
    }
    return builder.build()
  }

  override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
    if (!isInPictureInPictureMode) {
      pipReceiver?.let {
        runCatching { unregisterReceiver(it) }
        pipReceiver = null
      }
      super.onPictureInPictureModeChanged(false, newConfig)
      return
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      setPictureInPictureParams(createPipParams())
    }
    viewModel.hideControls()
    viewModel.hideSeekBar()
    viewModel.isBrightnessSliderShown.update { false }
    viewModel.isVolumeSliderShown.update { false }
    viewModel.sheetShown.update { Sheets.None }
    pipReceiver?.let {
      runCatching { unregisterReceiver(it) }
      pipReceiver = null
    }
    pipReceiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context?, intent: Intent?) {
        if (intent == null || intent.action != PIP_INTENTS_FILTER) return
        when (intent.getIntExtra(PIP_INTENT_ACTION, 0)) {
          PIP_PAUSE -> viewModel.pause()
          PIP_PLAY -> viewModel.unpause()
          PIP_FF -> viewModel.handleRightDoubleTap()
          PIP_FR -> viewModel.handleLeftDoubleTap()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          setPictureInPictureParams(createPipParams())
        }
      }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      registerReceiver(pipReceiver, IntentFilter(PIP_INTENTS_FILTER), RECEIVER_NOT_EXPORTED)
    } else {
      registerReceiver(pipReceiver, IntentFilter(PIP_INTENTS_FILTER))
    }
    super.onPictureInPictureModeChanged(true, newConfig)
  }

  private fun setOrientation() {
    requestedOrientation = when (playerPreferences.orientation.get()) {
      PlayerOrientation.Free -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
      PlayerOrientation.Video -> if ((player.getVideoOutAspect() ?: 0.0) > 1.0) {
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
      } else {
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
      }

      PlayerOrientation.Portrait -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
      PlayerOrientation.ReversePortrait -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
      PlayerOrientation.SensorPortrait -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
      PlayerOrientation.Landscape -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
      PlayerOrientation.ReverseLandscape -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
      PlayerOrientation.SensorLandscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
    when (keyCode) {
      KeyEvent.KEYCODE_VOLUME_UP -> {
        viewModel.changeVolumeBy(1)
        viewModel.displayVolumeSlider()
      }

      KeyEvent.KEYCODE_VOLUME_DOWN -> {
        viewModel.changeVolumeBy(-1)
        viewModel.displayVolumeSlider()
      }

      KeyEvent.KEYCODE_DPAD_RIGHT -> viewModel.handleLeftDoubleTap()
      KeyEvent.KEYCODE_DPAD_LEFT -> viewModel.handleRightDoubleTap()
      KeyEvent.KEYCODE_SPACE -> viewModel.pauseUnpause()
      KeyEvent.KEYCODE_MEDIA_STOP -> finishAndRemoveTask()

      KeyEvent.KEYCODE_MEDIA_REWIND -> viewModel.handleLeftDoubleTap()
      KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> viewModel.handleRightDoubleTap()

      // other keys should be bound by the user in input.conf ig
      else -> {
        event?.let { player.onKey(it) }
        super.onKeyDown(keyCode, event)
      }
    }
    return true
  }

  override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
    if (event != null && player.onKey(event)) return true
    return super.onKeyUp(keyCode, event)
  }

  private fun setupMediaSession() {
    val previousAction = gesturePreferences.mediaPreviousGesture.get()
    val playAction = gesturePreferences.mediaPlayGesture.get()
    val nextAction = gesturePreferences.mediaNextGesture.get()

    mediaSession = MediaSession(this, "PlayerActivity").apply {
      setCallback(
        object : MediaSession.Callback() {
          override fun onSetPlaybackSpeed(speed: Float) {
            if (speed in 0.25f..6f) MpvEngine.setPropertyFloat("speed", speed)
          }

          override fun onPlay() {
            when (playAction) {
              SingleActionGesture.None -> {}
              SingleActionGesture.Seek -> {}
              SingleActionGesture.PlayPause -> {
                super.onPlay()
                viewModel.unpause()
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
              }

              SingleActionGesture.Custom -> {
                MpvEngine.command("keypress", CustomKeyCodes.MediaPlay.keyCode)
              }
            }
          }

          override fun onPause() {
            when (playAction) {
              SingleActionGesture.None -> {}
              SingleActionGesture.Seek -> {}
              SingleActionGesture.PlayPause -> {
                super.onPause()
                viewModel.pause()
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
              }

              SingleActionGesture.Custom -> {
                MpvEngine.command("keypress", CustomKeyCodes.MediaPlay.keyCode)
              }
            }
          }

          override fun onSkipToPrevious() {
            when (previousAction) {
              SingleActionGesture.None -> {}
              SingleActionGesture.Seek -> {
                viewModel.leftSeek()
              }

              SingleActionGesture.PlayPause -> {
                viewModel.pauseUnpause()
              }

              SingleActionGesture.Custom -> {
                MpvEngine.command("keypress", CustomKeyCodes.MediaPrevious.keyCode)
              }
            }
          }

          override fun onSkipToNext() {
            when (nextAction) {
              SingleActionGesture.None -> {}
              SingleActionGesture.Seek -> {
                viewModel.rightSeek()
              }

              SingleActionGesture.PlayPause -> {
                viewModel.pauseUnpause()
              }

              SingleActionGesture.Custom -> {
                MpvEngine.command("keypress", CustomKeyCodes.MediaNext.keyCode)
              }
            }
          }

          override fun onStop() {
            super.onStop()
            isActive = false
            this@PlayerActivity.onStop()
          }
        },
      )
      setPlaybackState(
        PlaybackState.Builder()
          .setActions(
            PlaybackState.ACTION_PLAY or
              PlaybackState.ACTION_PAUSE or
              PlaybackState.ACTION_STOP or
              PlaybackState.ACTION_SKIP_TO_PREVIOUS or
              PlaybackState.ACTION_SKIP_TO_NEXT or
              (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) PlaybackState.ACTION_SET_PLAYBACK_SPEED else 0L),
          )
          .build(),
      )
      isActive = true
    }

    val filter = IntentFilter().apply { addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY) }
    registerReceiver(noisyReceiver, filter)
    noisyReceiver.initialized = true
  }

  companion object {
    // action of result intent
    private const val RESULT_INTENT = "live.mehiz.mpvkt.ui.player.PlayerActivity.result"
  }
}

const val TAG = "mpvKt"
