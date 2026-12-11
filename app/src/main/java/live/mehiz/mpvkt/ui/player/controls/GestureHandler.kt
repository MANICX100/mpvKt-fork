package live.mehiz.mpvkt.ui.player.controls

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeGestures
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.preferences.AudioPreferences
import live.mehiz.mpvkt.preferences.PlayerPreferences
import live.mehiz.mpvkt.presentation.components.LeftSideOvalShape
import live.mehiz.mpvkt.presentation.components.RightSideOvalShape
import live.mehiz.mpvkt.ui.player.MpvEngine
import live.mehiz.mpvkt.ui.player.Panels
import live.mehiz.mpvkt.ui.player.PlayerUpdates
import live.mehiz.mpvkt.ui.player.PlayerViewModel
import live.mehiz.mpvkt.ui.player.controls.components.DoubleTapSeekTriangles
import live.mehiz.mpvkt.ui.theme.playerRippleConfiguration
import org.koin.compose.koinInject

@Suppress("CyclomaticComplexMethod", "MultipleEmitters")
@Composable
fun GestureHandler(
  viewModel: PlayerViewModel,
  interactionSource: MutableInteractionSource,
  modifier: Modifier = Modifier
) {
  val playerPreferences = koinInject<PlayerPreferences>()
  val audioPreferences = koinInject<AudioPreferences>()
  val areControlsLocked by viewModel.areControlsLocked.collectAsState()
  var isDoubleTapSeeking by remember { mutableStateOf(false) }
  var isLongPressing by remember { mutableStateOf(false) }
  val haptics = LocalHapticFeedback.current

  // Isolated effect so GestureHandler never recomposes on playback ticks or seek updates.
  DoubleTapSeekResetEffect(
    seekAmountFlow = viewModel.doubleTapSeekAmount,
    onReset = {
      isDoubleTapSeeking = false
      viewModel.updateSeekAmount(0)
      viewModel.updateSeekText(null)
    },
    onHideSeekBar = viewModel::hideSeekBar,
  )

  Box(
    modifier = modifier
      .fillMaxSize()
      .windowInsetsPadding(WindowInsets.safeGestures)
      .pointerInput(Unit) {
        var originalSpeed = MpvEngine.getPropertyFloat("speed") ?: 1f
        detectTapGestures(
          onTap = {
            if (viewModel.controlsShown.value) viewModel.hideControls() else viewModel.showControls()
          },
          onDoubleTap = {
            if (viewModel.areControlsLocked.value || isDoubleTapSeeking) return@detectTapGestures
            if (it.x > size.width * 3 / 5) {
              if (!viewModel.isSeekingForwards.value) viewModel.updateSeekAmount(0)
              viewModel.handleRightDoubleTap()
              isDoubleTapSeeking = true
            } else if (it.x < size.width * 2 / 5) {
              if (viewModel.isSeekingForwards.value) viewModel.updateSeekAmount(0)
              viewModel.handleLeftDoubleTap()
              isDoubleTapSeeking = true
            } else {
              viewModel.handleCenterDoubleTap()
            }
          },
          onPress = {
            if (viewModel.panelShown.value != Panels.None && !playerPreferences.allowGesturesInPanels.get()) {
              viewModel.panelShown.update { Panels.None }
            }
            if (!viewModel.areControlsLocked.value && isDoubleTapSeeking && viewModel.doubleTapSeekAmount.value != 0) {
              if (it.x > size.width * 3 / 5) {
                if (!viewModel.isSeekingForwards.value) viewModel.updateSeekAmount(0)
                viewModel.handleRightDoubleTap()
              } else if (it.x < size.width * 2 / 5) {
                if (viewModel.isSeekingForwards.value) viewModel.updateSeekAmount(0)
                viewModel.handleLeftDoubleTap()
              } else {
                viewModel.handleCenterDoubleTap()
              }
            } else {
              isDoubleTapSeeking = false
            }
            val press = PressInteraction.Press(
              it.copy(x = if (it.x > size.width * 3 / 5) it.x - size.width * 0.6f else it.x),
            )
            interactionSource.emit(press)
            tryAwaitRelease()
            if (isLongPressing) {
              isLongPressing = false
              MpvEngine.setPropertyFloat("speed", originalSpeed)
              viewModel.playerUpdate.update { PlayerUpdates.None }
            }
            interactionSource.emit(PressInteraction.Release(press))
          },
          onLongPress = {
            val multipleSpeedGesture = playerPreferences.holdForMultipleSpeed.get()
            if (multipleSpeedGesture == 0f || viewModel.areControlsLocked.value) return@detectTapGestures
            if (!isLongPressing && viewModel.paused == false) {
              originalSpeed = MpvEngine.getPropertyFloat("speed") ?: return@detectTapGestures
              haptics.performHapticFeedback(HapticFeedbackType.LongPress)
              isLongPressing = true
              MpvEngine.setPropertyFloat("speed", multipleSpeedGesture)
              viewModel.playerUpdate.update { PlayerUpdates.MultipleSpeed }
            }
          },
        )
      }
      .pointerInput(areControlsLocked) {
        if (!playerPreferences.horizontalSeekGesture.get() || areControlsLocked) return@pointerInput
        var startingPosition = viewModel.pos ?: 0
        var startingX = 0f
        var wasPlayerAlreadyPause = false
        detectHorizontalDragGestures(
          onDragStart = {
            startingPosition = viewModel.pos ?: 0
            startingX = it.x
            wasPlayerAlreadyPause = viewModel.paused ?: false
            viewModel.pause()
          },
          onDragEnd = {
            viewModel.gestureSeekAmount.update { null }
            viewModel.hideSeekBar()
            if (!wasPlayerAlreadyPause) viewModel.unpause()
          },
        ) { change, dragAmount ->
          val pos = viewModel.pos ?: 0
          val dur = viewModel.duration ?: 0
          if (pos <= 0 && dragAmount < 0) return@detectHorizontalDragGestures
          if (pos >= dur && dragAmount > 0) return@detectHorizontalDragGestures
          val preciseSeeking = playerPreferences.preciseSeeking.get()
          val showSeekbarWhenSeeking = playerPreferences.showSeekBarWhenSeeking.get()
          calculateNewHorizontalGestureValue(
            startingPosition,
            startingX,
            change.position.x,
            0.15f
          ).let {
            viewModel.gestureSeekAmount.update { _ ->
              Pair(
                startingPosition,
                (it - startingPosition)
                  .coerceIn(0 - startingPosition, (dur - startingPosition)),
              )
            }
            viewModel.seekTo(it, preciseSeeking)
          }

          if (showSeekbarWhenSeeking) viewModel.showSeekBar()
        }
      }
      .pointerInput(areControlsLocked) {
        val brightnessGesture = playerPreferences.brightnessGesture.get()
        val volumeGesture = playerPreferences.volumeGesture.get()
        if ((!brightnessGesture && !volumeGesture) || areControlsLocked) return@pointerInput
        var startingY = 0f
        var mpvVolumeStartingY = 0f
        var originalVolume = viewModel.currentVolume.value
        var originalMPVVolume = MpvEngine.getPropertyInt("volume")
        var originalBrightness = viewModel.currentBrightness.value
        val brightnessGestureSens = 0.001f
        val volumeGestureSens = 0.03f
        val mpvVolumeGestureSens = 0.02f
        val volumeBoostingCap = audioPreferences.volumeBoostCap.get()
        val isIncreasingVolumeBoost: (Float) -> Boolean = {
          val curVol = viewModel.currentVolume.value
          val curMpvVol = MpvEngine.getPropertyInt("volume") ?: 100
          volumeBoostingCap > 0 && curVol == viewModel.maxVolume &&
            curMpvVol - 100 < volumeBoostingCap && it < 0
        }
        val isDecreasingVolumeBoost: (Float) -> Boolean = {
          val curVol = viewModel.currentVolume.value
          val curMpvVol = MpvEngine.getPropertyInt("volume") ?: 100
          volumeBoostingCap > 0 && curVol == viewModel.maxVolume &&
            curMpvVol - 100 in 1..volumeBoostingCap && it > 0
        }
        detectVerticalDragGestures(
          onDragEnd = { startingY = 0f },
          onDragStart = {
            startingY = 0f
            mpvVolumeStartingY = 0f
            originalVolume = viewModel.currentVolume.value
            originalMPVVolume = MpvEngine.getPropertyInt("volume")
            originalBrightness = viewModel.currentBrightness.value
          },
        ) { change, amount ->
          val swapVolumeAndBrightness = playerPreferences.swapVolumeAndBrightness.get()
          val changeVolume: () -> Unit = {
            if (isIncreasingVolumeBoost(amount) || isDecreasingVolumeBoost(amount)) {
              if (mpvVolumeStartingY == 0f) {
                startingY = 0f
                originalVolume = viewModel.currentVolume.value
                mpvVolumeStartingY = change.position.y
              }
              viewModel.changeMPVVolumeTo(
                calculateNewVerticalGestureValue(
                  originalMPVVolume ?: 100,
                  mpvVolumeStartingY,
                  change.position.y,
                  mpvVolumeGestureSens,
                )
                  .coerceIn(100..volumeBoostingCap + 100),
              )
            } else {
              if (startingY == 0f) {
                mpvVolumeStartingY = 0f
                originalMPVVolume = MpvEngine.getPropertyInt("volume")
                startingY = change.position.y
              }
              viewModel.changeVolumeTo(
                calculateNewVerticalGestureValue(originalVolume, startingY, change.position.y, volumeGestureSens),
              )
            }
            viewModel.displayVolumeSlider()
          }
          val changeBrightness: () -> Unit = {
            if (startingY == 0f) startingY = change.position.y
            viewModel.changeBrightnessTo(
              calculateNewVerticalGestureValue(originalBrightness, startingY, change.position.y, brightnessGestureSens),
            )
            viewModel.displayBrightnessSlider()
          }
          when {
            volumeGesture && brightnessGesture -> {
              if (swapVolumeAndBrightness) {
                if (change.position.x > size.width / 2) changeBrightness() else changeVolume()
              } else {
                if (change.position.x < size.width / 2) changeBrightness() else changeVolume()
              }
            }

            brightnessGesture -> changeBrightness()
            volumeGesture -> changeVolume()
            else -> {}
          }
        }
      },
  )
}

@Composable
private fun DoubleTapSeekResetEffect(
  seekAmountFlow: StateFlow<Int>,
  onReset: () -> Unit,
  onHideSeekBar: () -> Unit,
) {
  val seekAmount by seekAmountFlow.collectAsState()
  val latestOnReset by rememberUpdatedState(onReset)
  val latestOnHideSeekBar by rememberUpdatedState(onHideSeekBar)
  LaunchedEffect(seekAmount) {
    if (seekAmount == 0) return@LaunchedEffect
    delay(800)
    latestOnReset()
    delay(100)
    latestOnHideSeekBar()
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DoubleTapToSeekOvals(
  amount: Int,
  text: String?,
  showOvals: Boolean,
  showSeekIcon: Boolean,
  showSeekTime: Boolean,
  interactionSource: MutableInteractionSource,
  modifier: Modifier = Modifier,
) {
  val alphaState = animateFloatAsState(if (amount == 0) 0f else 0.2f, label = "double_tap_animation_alpha")
  Box(
    modifier = modifier.fillMaxSize(),
    contentAlignment = if (amount > 0) Alignment.CenterEnd else Alignment.CenterStart,
  ) {
    CompositionLocalProvider(
      LocalRippleConfiguration provides playerRippleConfiguration,
    ) {
      if (amount != 0) {
        Box(
          modifier = Modifier
            .fillMaxHeight()
            .fillMaxWidth(0.4f), // 2 fifths
          contentAlignment = Alignment.Center,
        ) {
          if (showOvals) {
            Box(
              modifier = Modifier
                .fillMaxSize()
                .clip(if (amount > 0) RightSideOvalShape else LeftSideOvalShape)
                .drawBehind { drawRect(Color.White, alpha = alphaState.value) }
                .indication(interactionSource, ripple()),
            )
          }
          if (showSeekIcon || showSeekTime) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
              DoubleTapSeekTriangles(isForward = amount > 0)
              Text(
                text = text ?: pluralStringResource(R.plurals.seconds, amount, amount),
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                color = Color.White,
              )
            }
          }
        }
      }
    }
  }
}

fun calculateNewVerticalGestureValue(originalValue: Int, startingY: Float, newY: Float, sensitivity: Float): Int {
  return originalValue + ((startingY - newY) * sensitivity).toInt()
}

fun calculateNewVerticalGestureValue(originalValue: Float, startingY: Float, newY: Float, sensitivity: Float): Float {
  return originalValue + ((startingY - newY) * sensitivity)
}

fun calculateNewHorizontalGestureValue(originalValue: Int, startingX: Float, newX: Float, sensitivity: Float): Int {
  return originalValue + ((newX - startingX) * sensitivity).toInt()
}

fun calculateNewHorizontalGestureValue(originalValue: Float, startingX: Float, newX: Float, sensitivity: Float): Float {
  return originalValue + ((newX - startingX) * sensitivity)
}
