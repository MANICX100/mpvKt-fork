package live.mehiz.mpvkt.ui.player.controls

import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.graphics.ExperimentalAnimationGraphicsApi
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.constraintlayout.compose.ConstraintLayout
import androidx.constraintlayout.compose.Dimension
import `is`.xyz.mpv.Utils
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.preferences.AudioPreferences
import live.mehiz.mpvkt.preferences.PlayerPreferences
import live.mehiz.mpvkt.preferences.preference.collectAsState
import live.mehiz.mpvkt.preferences.preference.deleteAndGet
import live.mehiz.mpvkt.preferences.preference.minusAssign
import live.mehiz.mpvkt.preferences.preference.plusAssign
import live.mehiz.mpvkt.ui.custombuttons.getButtons
import live.mehiz.mpvkt.ui.player.Decoder.Companion.getDecoderFromValue
import live.mehiz.mpvkt.ui.player.MpvEngine
import live.mehiz.mpvkt.ui.player.Panels
import live.mehiz.mpvkt.ui.player.PlayerActivity
import live.mehiz.mpvkt.ui.player.PlayerUpdates
import live.mehiz.mpvkt.ui.player.PlayerViewModel
import live.mehiz.mpvkt.ui.player.Sheets
import live.mehiz.mpvkt.ui.player.VideoAspect
import live.mehiz.mpvkt.ui.player.controls.components.BrightnessSlider
import live.mehiz.mpvkt.ui.player.controls.components.ControlsButton
import live.mehiz.mpvkt.ui.player.controls.components.MultipleSpeedPlayerUpdate
import live.mehiz.mpvkt.ui.player.controls.components.SeekbarWithTimers
import live.mehiz.mpvkt.ui.player.controls.components.TextPlayerUpdate
import live.mehiz.mpvkt.ui.player.controls.components.VolumeSlider
import live.mehiz.mpvkt.ui.player.controls.components.sheets.toFixed
import live.mehiz.mpvkt.ui.theme.playerRippleConfiguration
import live.mehiz.mpvkt.ui.theme.spacing
import org.koin.compose.koinInject
import kotlin.math.abs

@Suppress("CompositionLocalAllowlist")
val LocalPlayerButtonsClickEvent = staticCompositionLocalOf { {} }

@OptIn(ExperimentalAnimationGraphicsApi::class, ExperimentalMaterial3Api::class)
@Composable
@Suppress("CyclomaticComplexMethod", "ViewModelForwarding")
fun PlayerControls(
  viewModel: PlayerViewModel,
  onBackPress: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val spacing = MaterialTheme.spacing
  val playerPreferences = koinInject<PlayerPreferences>()
  val audioPreferences = koinInject<AudioPreferences>()
  val interactionSource = remember { MutableInteractionSource() }
  val controlsShown by viewModel.controlsShown.collectAsState()
  val areControlsLocked by viewModel.areControlsLocked.collectAsState()
  val seekBarShown by viewModel.seekBarShown.collectAsState()
  val pausedForCache by MpvEngine.propBoolean["paused-for-cache"].collectAsState()
  val paused by MpvEngine.propBoolean["pause"].collectAsState()
  val gestureSeekAmount by viewModel.gestureSeekAmount.collectAsState()
  var isSeeking by remember { mutableStateOf(false) }
  var resetControls by remember { mutableStateOf(true) }
  val playerTimeToDisappear by playerPreferences.playerTimeToDisappear.collectAsState()

  val onOpenSheet: (Sheets) -> Unit = remember(viewModel) {
    val handler: (Sheets) -> Unit = { sheet ->
      viewModel.sheetShown.update { sheet }
      if (sheet == Sheets.None) {
        viewModel.showControls()
      } else {
        viewModel.hideControls()
        viewModel.panelShown.update { Panels.None }
      }
    }
    handler
  }
  val onOpenPanel: (Panels) -> Unit = remember(viewModel) {
    val handler: (Panels) -> Unit = { panel ->
      viewModel.panelShown.update { panel }
      if (panel == Panels.None) {
        viewModel.showControls()
      } else {
        viewModel.hideControls()
        viewModel.sheetShown.update { Sheets.None }
      }
    }
    handler
  }

  LaunchedEffect(
    controlsShown,
    paused,
    isSeeking,
    resetControls,
  ) {
    if (controlsShown && paused == false && !isSeeking) {
      delay(playerTimeToDisappear.toLong())
      viewModel.hideControls()
    }
  }

  val transparentOverlayState = animateFloatAsState(
    targetValue = if (controlsShown && !areControlsLocked) .8f else 0f,
    animationSpec = playerControlsExitAnimationSpec(),
    label = "controls_transparent_overlay",
  )
  val scrimBrush = remember {
    Brush.verticalGradient(
      Pair(0f, Color.Black),
      Pair(.2f, Color.Transparent),
      Pair(.7f, Color.Transparent),
      Pair(1f, Color.Black),
    )
  }

  GestureHandler(
    viewModel = viewModel,
    interactionSource = interactionSource,
  )
  DoubleTapSeekOverlay(
    viewModel = viewModel,
    playerPreferences = playerPreferences,
    interactionSource = interactionSource,
  )

  CompositionLocalProvider(
    LocalRippleConfiguration provides playerRippleConfiguration,
    LocalPlayerButtonsClickEvent provides { resetControls = !resetControls },
    LocalContentColor provides Color.White,
  ) {
    CompositionLocalProvider(
      LocalLayoutDirection provides LayoutDirection.Ltr,
    ) {
      ConstraintLayout(
        modifier = modifier
          .fillMaxSize()
          .drawBehind {
            val alpha = transparentOverlayState.value
            if (alpha > 0f) {
              drawRect(brush = scrimBrush, alpha = alpha)
            }
          }
          .padding(horizontal = spacing.medium),
      ) {
        val (topLeftControls, topRightControls) = createRefs()
        val (volumeSlider, brightnessSlider) = createRefs()
        val unlockControlsButton = createRef()
        val (bottomRightControls, bottomLeftControls) = createRefs()
        val playerPauseButton = createRef()
        val seekbar = createRef()
        val (playerUpdates) = createRefs()

        val isBrightnessSliderShown by viewModel.isBrightnessSliderShown.collectAsState()
        val isVolumeSliderShown by viewModel.isVolumeSliderShown.collectAsState()
        val swapVolumeAndBrightness by playerPreferences.swapVolumeAndBrightness.collectAsState()
        val reduceMotion by playerPreferences.reduceMotion.collectAsState()

        AnimatedVisibility(
          isBrightnessSliderShown,
          enter =
          if (!reduceMotion) {
            slideInHorizontally(playerControlsEnterAnimationSpec()) {
              if (swapVolumeAndBrightness) -it else it
            } +
              fadeIn(
                playerControlsEnterAnimationSpec(),
              )
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit =
          if (!reduceMotion) {
            slideOutHorizontally(playerControlsExitAnimationSpec()) {
              if (swapVolumeAndBrightness) -it else it
            } +
              fadeOut(
                playerControlsExitAnimationSpec(),
              )
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(brightnessSlider) {
            if (swapVolumeAndBrightness) {
              start.linkTo(parent.start, spacing.medium)
            } else {
              end.linkTo(parent.end, spacing.medium)
            }
            top.linkTo(parent.top)
            bottom.linkTo(parent.bottom)
          },
        ) {
          val brightness by viewModel.currentBrightness.collectAsState()
          LaunchedEffect(brightness) {
            delay(2000)
            viewModel.isBrightnessSliderShown.update { false }
          }
          BrightnessSlider(brightness, 0f..1f)
        }

        AnimatedVisibility(
          isVolumeSliderShown,
          enter =
          if (!reduceMotion) {
            slideInHorizontally(playerControlsEnterAnimationSpec()) {
              if (swapVolumeAndBrightness) it else -it
            } +
              fadeIn(
                playerControlsEnterAnimationSpec(),
              )
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit =
          if (!reduceMotion) {
            slideOutHorizontally(playerControlsExitAnimationSpec()) {
              if (swapVolumeAndBrightness) it else -it
            } +
              fadeOut(
                playerControlsExitAnimationSpec(),
              )
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(volumeSlider) {
            if (swapVolumeAndBrightness) {
              end.linkTo(parent.end, spacing.medium)
            } else {
              start.linkTo(parent.start, spacing.medium)
            }
            top.linkTo(parent.top)
            bottom.linkTo(parent.bottom)
          },
        ) {
          val volume by viewModel.currentVolume.collectAsState()
          val mpvVolume by MpvEngine.propInt["volume"].collectAsState()
          val boostCap by audioPreferences.volumeBoostCap.collectAsState()
          val displayVolumeAsPercentage by playerPreferences.displayVolumeAsPercentage.collectAsState()
          LaunchedEffect(volume, mpvVolume) {
            delay(2000)
            viewModel.isVolumeSliderShown.update { false }
          }
          VolumeSlider(
            volume,
            mpvVolume = mpvVolume ?: 100,
            range = 0..viewModel.maxVolume,
            boostRange = if (boostCap > 0) 0..boostCap else null,
            displayAsPercentage = displayVolumeAsPercentage,
          )
        }

        val currentPlayerUpdate by viewModel.playerUpdate.collectAsState()
        LaunchedEffect(currentPlayerUpdate) {
          if (currentPlayerUpdate is PlayerUpdates.MultipleSpeed || currentPlayerUpdate is PlayerUpdates.None) {
            return@LaunchedEffect
          }
          delay(2000)
          viewModel.playerUpdate.update { PlayerUpdates.None }
        }
        AnimatedVisibility(
          currentPlayerUpdate !is PlayerUpdates.None,
          enter = fadeIn(playerControlsEnterAnimationSpec()),
          exit = fadeOut(playerControlsExitAnimationSpec()),
          modifier = Modifier.constrainAs(playerUpdates) {
            linkTo(parent.start, parent.end)
            linkTo(parent.top, parent.bottom, bias = 0.2f)
          },
        ) {
          when (val update = currentPlayerUpdate) {
            is PlayerUpdates.MultipleSpeed -> {
              val holdForMultipleSpeed by playerPreferences.holdForMultipleSpeed.collectAsState()
              MultipleSpeedPlayerUpdate(currentSpeed = holdForMultipleSpeed)
            }

            is PlayerUpdates.AspectRatio -> {
              val aspectRatio by playerPreferences.videoAspect.collectAsState()
              TextPlayerUpdate(stringResource(aspectRatio.titleRes))
            }

            is PlayerUpdates.ShowText -> TextPlayerUpdate(update.value)
            PlayerUpdates.None -> {}
          }
        }

        AnimatedVisibility(
          controlsShown && areControlsLocked,
          enter = fadeIn(),
          exit = fadeOut(),
          modifier = Modifier.constrainAs(unlockControlsButton) {
            top.linkTo(parent.top, spacing.medium)
            start.linkTo(parent.start, spacing.medium)
          },
        ) {
          ControlsButton(
            Icons.Filled.Lock,
            onClick = { viewModel.unlockControls() },
          )
        }

        AnimatedVisibility(
          visible = (controlsShown && !areControlsLocked || gestureSeekAmount != null) || pausedForCache == true,
          enter = fadeIn(playerControlsEnterAnimationSpec()),
          exit = fadeOut(playerControlsExitAnimationSpec()),
          modifier = Modifier.constrainAs(playerPauseButton) {
            end.linkTo(parent.absoluteRight)
            start.linkTo(parent.absoluteLeft)
            top.linkTo(parent.top)
            bottom.linkTo(parent.bottom)
          },
        ) {
          val showLoadingCircle by playerPreferences.showLoadingCircle.collectAsState()
          val icon = AnimatedImageVector.animatedVectorResource(R.drawable.anim_play_to_pause)
          val interaction = remember { MutableInteractionSource() }
          when {
            gestureSeekAmount != null -> {
              val seek = gestureSeekAmount!!
              Text(
                stringResource(
                  R.string.player_gesture_seek_indicator,
                  if (seek.second >= 0) '+' else '-',
                  Utils.prettyTime(abs(seek.second)),
                  Utils.prettyTime(seek.first + seek.second),
                ),
                style = MaterialTheme.typography.headlineMedium.copy(
                  shadow = Shadow(Color.Black, blurRadius = 5f),
                ),
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
              )
            }

            pausedForCache == true && showLoadingCircle -> {
              CircularProgressIndicator(
                Modifier.size(96.dp),
                strokeWidth = 6.dp,
              )
            }

            controlsShown && !areControlsLocked -> Image(
              painter = rememberAnimatedVectorPainter(icon, paused == false),
              modifier = Modifier
                .size(96.dp)
                .clip(CircleShape)
                .clickable(
                  interaction,
                  ripple(),
                  onClick = viewModel::pauseUnpause,
                )
                .padding(spacing.medium),
              contentDescription = null,
            )
          }
        }

        AnimatedVisibility(
          visible = (controlsShown || seekBarShown) && !areControlsLocked,
          enter = if (!reduceMotion) {
            slideInVertically(playerControlsEnterAnimationSpec()) { it } +
              fadeIn(playerControlsEnterAnimationSpec())
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit = if (!reduceMotion) {
            slideOutVertically(playerControlsExitAnimationSpec()) { it } +
              fadeOut(playerControlsExitAnimationSpec())
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(seekbar) {
            bottom.linkTo(parent.bottom, spacing.medium)
          },
        ) {
          // Scoped inside AnimatedVisibility so time-pos/remaining/cache updates never recompose
          // anything during playback when controls and seekbar are hidden.
          val position by MpvEngine.propInt["time-pos"].collectAsState()
          val duration by MpvEngine.propInt["duration"].collectAsState()
          val invertDuration by playerPreferences.invertDuration.collectAsState()
          val readAhead by MpvEngine.propFloat["demuxer-cache-time"].collectAsState()
          val remaining by MpvEngine.propFloat["playtime-remaining"].collectAsState()
          val preciseSeeking by playerPreferences.preciseSeeking.collectAsState()
          val chapters by viewModel.chapters.collectAsState()
          SeekbarWithTimers(
            position = position?.toFloat() ?: 0f,
            duration = duration?.toFloat() ?: 0f,
            remaining = remaining ?: 0f,
            readAheadValue = readAhead ?: 0f,
            onValueChange = {
              isSeeking = true
              viewModel.seekTo(it.toInt(), preciseSeeking)
            },
            onValueChangeFinished = { isSeeking = false },
            timersInverted = Pair(false, invertDuration),
            durationTimerOnCLick = { playerPreferences.invertDuration.set(!invertDuration) },
            positionTimerOnClick = {},
            chapters = chapters,
          )
        }

        AnimatedVisibility(
          controlsShown && !areControlsLocked,
          enter = if (!reduceMotion) {
            slideInHorizontally(playerControlsEnterAnimationSpec()) { -it } +
              fadeIn(playerControlsEnterAnimationSpec())
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit = if (!reduceMotion) {
            slideOutHorizontally(playerControlsExitAnimationSpec()) { -it } +
              fadeOut(playerControlsExitAnimationSpec())
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(topLeftControls) {
            top.linkTo(parent.top, spacing.medium)
            start.linkTo(parent.start)
            width = Dimension.fillToConstraints
            end.linkTo(topRightControls.start)
          },
        ) {
          val mediaTitle by MpvEngine.propString["media-title"].collectAsState()
          TopLeftPlayerControls(
            mediaTitle = mediaTitle ?: "",
            onBackClick = onBackPress,
          )
        }

        // Top right controls
        AnimatedVisibility(
          controlsShown && !areControlsLocked,
          enter = if (!reduceMotion) {
            slideInHorizontally(playerControlsEnterAnimationSpec()) { it } +
              fadeIn(playerControlsEnterAnimationSpec())
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit = if (!reduceMotion) {
            slideOutHorizontally(playerControlsExitAnimationSpec()) { it } +
              fadeOut(playerControlsExitAnimationSpec())
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(topRightControls) {
            top.linkTo(parent.top, spacing.medium)
            end.linkTo(parent.end)
          },
        ) {
          val mpvDecoder by MpvEngine.propString["hwdec-current"].collectAsState()
          val decoder = remember(mpvDecoder) { getDecoderFromValue(mpvDecoder ?: "auto") }
          val chapters by viewModel.chapters.collectAsState()
          val showChaptersButton by playerPreferences.showChaptersButton.collectAsState()
          TopRightPlayerControls(
            decoder = decoder,
            onDecoderClick = { viewModel.cycleDecoders() },
            onDecoderLongClick = { onOpenSheet(Sheets.Decoders) },
            isChaptersVisible = showChaptersButton && chapters.isNotEmpty(),
            onChaptersClick = { onOpenSheet(Sheets.Chapters) },
            onSubtitlesClick = { onOpenSheet(Sheets.SubtitleTracks) },
            onSubtitlesLongClick = { onOpenPanel(Panels.SubtitleSettings) },
            onAudioClick = { onOpenSheet(Sheets.AudioTracks) },
            onAudioLongClick = { onOpenPanel(Panels.AudioDelay) },
            onMoreClick = { onOpenSheet(Sheets.More) },
            onMoreLongClick = { onOpenPanel(Panels.VideoFilters) },
          )
        }

        // Bottom right controls
        AnimatedVisibility(
          controlsShown && !areControlsLocked,
          enter = if (!reduceMotion) {
            slideInHorizontally(playerControlsEnterAnimationSpec()) { it } +
              fadeIn(playerControlsEnterAnimationSpec())
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit = if (!reduceMotion) {
            slideOutHorizontally(playerControlsExitAnimationSpec()) { it } +
              fadeOut(playerControlsExitAnimationSpec())
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(bottomRightControls) {
            bottom.linkTo(seekbar.top)
            end.linkTo(seekbar.end)
          },
        ) {
          val activity = LocalActivity.current as? PlayerActivity
          val customButton by viewModel.primaryButton.collectAsState()
          val customButtonTitle by viewModel.primaryButtonTitle.collectAsState()
          val aspectRatio by playerPreferences.videoAspect.collectAsState()
          BottomRightPlayerControls(
            customButton = customButton,
            customButtonTitle = customButtonTitle,
            isPipAvailable = activity?.isPipSupported == true,
            onPipClick = {
              activity?.let { act ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                  act.enterPictureInPictureMode(act.createPipParams())
                } else {
                  @Suppress("DEPRECATION")
                  act.enterPictureInPictureMode()
                }
              }
            },
            onAspectClick = {
              viewModel.changeVideoAspect(
                when (aspectRatio) {
                  VideoAspect.Fit -> VideoAspect.Stretch
                  VideoAspect.Stretch -> VideoAspect.Crop
                  VideoAspect.Crop -> VideoAspect.Fit
                },
              )
            },
          )
        }

        // Bottom left controls
        AnimatedVisibility(
          controlsShown && !areControlsLocked,
          enter = if (!reduceMotion) {
            slideInHorizontally(playerControlsEnterAnimationSpec()) { -it } +
              fadeIn(playerControlsEnterAnimationSpec())
          } else {
            fadeIn(playerControlsEnterAnimationSpec())
          },
          exit = if (!reduceMotion) {
            slideOutHorizontally(playerControlsExitAnimationSpec()) { -it } +
              fadeOut(playerControlsExitAnimationSpec())
          } else {
            fadeOut(playerControlsExitAnimationSpec())
          },
          modifier = Modifier.constrainAs(bottomLeftControls) {
            bottom.linkTo(seekbar.top)
            start.linkTo(seekbar.start)
            width = Dimension.fillToConstraints
            end.linkTo(bottomRightControls.start)
          },
        ) {
          val playbackSpeed by MpvEngine.propFloat["speed"].collectAsState()
          val currentChapter by MpvEngine.propInt["chapter"].collectAsState()
          val chapters by viewModel.chapters.collectAsState()
          val showChapterIndicator by playerPreferences.currentChaptersIndicator.collectAsState()
          BottomLeftPlayerControls(
            playbackSpeed = playbackSpeed ?: playerPreferences.defaultSpeed.get(),
            showChapterIndicator = showChapterIndicator,
            currentChapter = chapters.getOrNull(currentChapter ?: 0),
            onLockControls = viewModel::lockControls,
            onCycleRotation = viewModel::cycleScreenRotations,
            onPlaybackSpeedChange = {
              MpvEngine.setPropertyFloat("speed", it)
              playerPreferences.defaultSpeed.set(it)
            },
            onOpenSheet = onOpenSheet,
          )
        }
      }
    }

    PlayerSheetsHost(
      viewModel = viewModel,
      playerPreferences = playerPreferences,
      onOpenSheet = onOpenSheet,
      onOpenPanel = onOpenPanel,
    )

    val panel by viewModel.panelShown.collectAsState()
    PlayerPanels(
      panelShown = panel,
      onDismissRequest = { onOpenPanel(Panels.None) },
    )
  }
}

@Composable
private fun DoubleTapSeekOverlay(
  viewModel: PlayerViewModel,
  playerPreferences: PlayerPreferences,
  interactionSource: MutableInteractionSource,
) {
  val doubleTapSeekAmount by viewModel.doubleTapSeekAmount.collectAsState()
  if (doubleTapSeekAmount == 0) return
  val seekText by viewModel.seekText.collectAsState()
  val showDoubleTapOvals by playerPreferences.showDoubleTapOvals.collectAsState()
  val showSeekIcon by playerPreferences.showSeekIcon.collectAsState()
  val showSeekTime by playerPreferences.showSeekTimeWhileSeeking.collectAsState()
  DoubleTapToSeekOvals(
    amount = doubleTapSeekAmount,
    text = seekText,
    showOvals = showDoubleTapOvals,
    showSeekIcon = showSeekIcon,
    showSeekTime = showSeekTime,
    interactionSource = interactionSource,
  )
}

@Composable
@Suppress("ViewModelForwarding")
private fun PlayerSheetsHost(
  viewModel: PlayerViewModel,
  playerPreferences: PlayerPreferences,
  onOpenSheet: (Sheets) -> Unit,
  onOpenPanel: (Panels) -> Unit,
) {
  val sheetShown by viewModel.sheetShown.collectAsState()
  if (sheetShown == Sheets.None) return

  val subtitles by viewModel.subtitleTracks.collectAsState()
  val audioTracks by viewModel.audioTracks.collectAsState()
  val chapters by viewModel.chapters.collectAsState()
  val currentChapter by MpvEngine.propInt["chapter"].collectAsState()
  val mpvDecoder by MpvEngine.propString["hwdec-current"].collectAsState()
  val decoder = remember(mpvDecoder) { getDecoderFromValue(mpvDecoder ?: "auto") }
  val playbackSpeed by MpvEngine.propFloat["speed"].collectAsState()
  val sleepTimerTimeRemaining by viewModel.remainingTime.collectAsState()
  val speedPresets by playerPreferences.speedPresets.collectAsState()
  val sortedSpeedPresets = remember(speedPresets) {
    speedPresets.mapNotNull { it.toFloatOrNull() }.sorted()
  }
  val customButtons by viewModel.customButtons.collectAsState()
  val buttonsList = remember(customButtons) { customButtons.getButtons().toImmutableList() }

  PlayerSheets(
    sheetShown = sheetShown,
    subtitles = subtitles,
    onAddSubtitle = viewModel::addSubtitle,
    onSelectSubtitle = viewModel::selectSub,
    audioTracks = audioTracks,
    onAddAudio = viewModel::addAudio,
    onSelectAudio = {
      if (MpvEngine.getPropertyInt("aid") == it.id) {
        MpvEngine.setPropertyBoolean("aid", false)
      } else {
        MpvEngine.setPropertyInt("aid", it.id)
      }
    },
    chapter = chapters.getOrNull(currentChapter ?: 0),
    chapters = chapters,
    onSeekToChapter = {
      MpvEngine.setPropertyInt("chapter", it)
      viewModel.unpause()
    },
    decoder = decoder,
    onUpdateDecoder = { MpvEngine.setPropertyString("hwdec", it.value) },
    speed = playbackSpeed ?: playerPreferences.defaultSpeed.get(),
    onSpeedChange = { MpvEngine.setPropertyFloat("speed", it.toFixed(2)) },
    onMakeDefaultSpeed = { playerPreferences.defaultSpeed.set(it.toFixed(2)) },
    onAddSpeedPreset = { playerPreferences.speedPresets += it.toFixed(2).toString() },
    onRemoveSpeedPreset = { playerPreferences.speedPresets -= it.toFixed(2).toString() },
    onResetSpeedPresets = playerPreferences.speedPresets::delete,
    speedPresets = sortedSpeedPresets,
    onResetDefaultSpeed = {
      MpvEngine.setPropertyFloat("speed", playerPreferences.defaultSpeed.deleteAndGet().toFixed(2))
    },
    sleepTimerTimeRemaining = sleepTimerTimeRemaining,
    onStartSleepTimer = viewModel::startTimer,
    buttons = buttonsList,
    onOpenPanel = onOpenPanel,
    onDismissRequest = { onOpenSheet(Sheets.None) },
  )
}

fun <T> playerControlsExitAnimationSpec(): FiniteAnimationSpec<T> = tween(
  durationMillis = 300,
  easing = FastOutSlowInEasing,
)

fun <T> playerControlsEnterAnimationSpec(): FiniteAnimationSpec<T> = tween(
  durationMillis = 100,
  easing = LinearOutSlowInEasing,
)
