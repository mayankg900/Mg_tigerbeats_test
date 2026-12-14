package com.example.cinema

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class DragMode { NONE, BRIGHTNESS, VOLUME, SEEK, PINCH }

/**
 * Full MX Player / VLC style gesture interaction surface:
 * - Single tap: toggle HUD
 * - Double tap left / right: -10s / +10s seek with cumulative counter
 * - Long press & hold: temporary 2.0x speed until finger lifts
 * - Left vertical drag: window brightness (0.01..1.0)
 * - Right vertical drag: unified volume + LoudnessEnhancer boost (0..200%)
 * - Horizontal drag: frame-smooth timeline scrub seek
 * - Two-finger pinch & pan: zoom 1.0x..3.0x
 */
@Composable
fun CinemaGestureLayer(
    state: CinemaUiState,
    onSingleTap: () -> Unit,
    onReadBrightness: () -> Float,
    onSetBrightness: (Float) -> Unit,
    onReadUnifiedVolume: () -> Int,
    onSetUnifiedVolume: (Int) -> Int,
    onSeekCommit: (Long) -> Unit,
    onDoubleTapSeek: (Boolean) -> Unit,
    onLongPressSpeed: (Boolean) -> Unit,
    onZoomPanChange: (Float, Float, Float) -> Unit,
    onOverlayChange: (CinemaGestureOverlay) -> Unit,
    modifier: Modifier = Modifier
) {
    val latestState by rememberUpdatedState(state)
    val scope = rememberCoroutineScope()

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("cinema_gesture_surface")
            .pointerInput(state.isLocked, state.isInPip) {
                var lastTapTime = 0L
                var lastTapX = 0f
                var singleTapJob: Job? = null
                var overlayHideJob: Job? = null
                var doubleTapAccumSec = 0
                var doubleTapLastForward = true

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val downPos = down.position
                    val downTime = System.currentTimeMillis()
                    val viewW = size.width.toFloat().coerceAtLeast(1f)
                    val viewH = size.height.toFloat().coerceAtLeast(1f)

                    if (latestState.isLocked || latestState.isInPip) {
                        // In locked mode only allow simple tap to reveal unlock button
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            if (event.changes.all { !it.pressed }) {
                                onSingleTap()
                                break
                            }
                        }
                        return@awaitEachGesture
                    }

                    var mode = DragMode.NONE
                    var moved = false
                    var isLongPressing = false
                    var startBrightness = onReadBrightness()
                    var startVolume = onReadUnifiedVolume()
                    val startSeekPos = latestState.positionMs
                    val durationMs = latestState.durationMs.coerceAtLeast(1L)
                    var targetSeekPos = startSeekPos
                    var accumDy = 0f
                    var accumDx = 0f
                    var zoomScale = latestState.zoomScale
                    var panX = latestState.panX
                    var panY = latestState.panY

                    val longPressJob = scope.launch {
                        delay(420L)
                        if (!moved && mode == DragMode.NONE) {
                            isLongPressing = true
                            onLongPressSpeed(true)
                            onOverlayChange(CinemaGestureOverlay.FastForward(2.0f))
                        }
                    }

                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val activePointers = event.changes.count { it.pressed }

                        if (activePointers >= 2) {
                            longPressJob.cancel()
                            singleTapJob?.cancel()
                            mode = DragMode.PINCH
                            moved = true
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val centroidSize = event.calculateCentroidSize(useCurrent = false)
                            if (centroidSize > 0f && (abs(zoomChange - 1f) > 0.005f || panChange != Offset.Zero)) {
                                zoomScale = (zoomScale * zoomChange).coerceIn(1.0f, 3.0f)
                                val maxPanX = (viewW * (zoomScale - 1f) * 0.5f).coerceAtLeast(0f)
                                val maxPanY = (viewH * (zoomScale - 1f) * 0.5f).coerceAtLeast(0f)
                                panX = (panX + panChange.x).coerceIn(-maxPanX, maxPanX)
                                panY = (panY + panChange.y).coerceIn(-maxPanY, maxPanY)
                                onZoomPanChange(zoomScale, panX, panY)
                                onOverlayChange(CinemaGestureOverlay.Zoom(zoomScale))
                            }
                            event.changes.forEach { it.consume() }
                            continue
                        }

                        if (activePointers == 0) {
                            longPressJob.cancel()
                            if (isLongPressing) {
                                onLongPressSpeed(false)
                                onOverlayChange(CinemaGestureOverlay.None)
                            } else if (mode == DragMode.SEEK) {
                                onSeekCommit(targetSeekPos)
                                onOverlayChange(CinemaGestureOverlay.None)
                            } else if (mode != DragMode.NONE) {
                                overlayHideJob?.cancel()
                                overlayHideJob = scope.launch {
                                    delay(550L)
                                    onOverlayChange(CinemaGestureOverlay.None)
                                }
                            } else if (!moved && (System.currentTimeMillis() - downTime) < 350L) {
                                val now = System.currentTimeMillis()
                                val isDoubleTap = (now - lastTapTime) < 300L && abs(downPos.x - lastTapX) < viewW * 0.35f
                                if (isDoubleTap) {
                                    singleTapJob?.cancel()
                                    val isRight = downPos.x >= viewW * 0.5f
                                    if (doubleTapLastForward == isRight && (now - lastTapTime) < 700L) {
                                        doubleTapAccumSec += 10
                                    } else {
                                        doubleTapAccumSec = 10
                                    }
                                    doubleTapLastForward = isRight
                                    lastTapTime = now
                                    onDoubleTapSeek(isRight)
                                    onOverlayChange(CinemaGestureOverlay.DoubleTapSeek(isRight, doubleTapAccumSec))
                                    overlayHideJob?.cancel()
                                    overlayHideJob = scope.launch {
                                        delay(750L)
                                        doubleTapAccumSec = 0
                                        onOverlayChange(CinemaGestureOverlay.None)
                                    }
                                } else {
                                    lastTapTime = now
                                    lastTapX = downPos.x
                                    doubleTapAccumSec = 0
                                    singleTapJob?.cancel()
                                    singleTapJob = scope.launch {
                                        delay(260L)
                                        onSingleTap()
                                    }
                                }
                            }
                            break
                        }

                        val change = event.changes.firstOrNull { it.pressed } ?: continue
                        val delta = change.position - change.previousPosition
                        if (delta == Offset.Zero) continue

                        accumDx += delta.x
                        accumDy += delta.y

                        if (mode == DragMode.NONE && !isLongPressing) {
                            val touchSlop = 22f
                            if (abs(accumDx) > touchSlop || abs(accumDy) > touchSlop) {
                                longPressJob.cancel()
                                singleTapJob?.cancel()
                                moved = true
                                mode = if (abs(accumDx) > abs(accumDy) * 1.15f) {
                                    DragMode.SEEK
                                } else if (downPos.x < viewW * 0.5f) {
                                    startBrightness = onReadBrightness()
                                    DragMode.BRIGHTNESS
                                } else {
                                    startVolume = onReadUnifiedVolume()
                                    DragMode.VOLUME
                                }
                            }
                        }

                        when (mode) {
                            DragMode.BRIGHTNESS -> {
                                val swipeUpFraction = (-accumDy) / (viewH * 0.65f)
                                val nextB = CinemaMath.applyBrightnessDelta(startBrightness, swipeUpFraction)
                                onSetBrightness(nextB)
                                onOverlayChange(CinemaGestureOverlay.Brightness(nextB))
                                change.consume()
                            }
                            DragMode.VOLUME -> {
                                val swipeUpFraction = (-accumDy) / (viewH * 0.72f)
                                val targetPct = CinemaMath.applyUnifiedVolumeDelta(startVolume, swipeUpFraction)
                                val applied = onSetUnifiedVolume(targetPct)
                                onOverlayChange(CinemaGestureOverlay.Volume(applied))
                                change.consume()
                            }
                            DragMode.SEEK -> {
                                // Smooth scrub: full width swipe maps up to 90s (or video duration if shorter)
                                val scrubSpanMs = minOf(90_000L, durationMs.coerceAtLeast(15_000L))
                                val deltaMs = ((accumDx / viewW) * scrubSpanMs).toLong()
                                targetSeekPos = (startSeekPos + deltaMs).coerceIn(0L, durationMs)
                                onOverlayChange(
                                    CinemaGestureOverlay.Seek(
                                        targetMs = targetSeekPos,
                                        deltaMs = targetSeekPos - startSeekPos,
                                        durationMs = durationMs
                                    )
                                )
                                change.consume()
                            }
                            else -> Unit
                        }
                    }
                }
            }
    ) {
        GestureFeedbackOverlay(
            overlay = state.gestureOverlay,
            modifier = Modifier.align(Alignment.Center)
        )
    }
}

@Composable
private fun GestureFeedbackOverlay(
    overlay: CinemaGestureOverlay,
    modifier: Modifier = Modifier
) {
    val colors = LocalCinemaColors.current
    AnimatedVisibility(
        visible = overlay !is CinemaGestureOverlay.None,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        when (overlay) {
            is CinemaGestureOverlay.Brightness -> {
                val pct = (overlay.fraction * 100f).roundToInt().coerceIn(1, 100)
                GlassGesturePill {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.BrightnessHigh,
                            contentDescription = "Brightness",
                            tint = colors.accent,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.width(136.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Brightness", style = MaterialTheme.typography.labelSmall, color = colors.subtitle)
                                Text("$pct%", style = MaterialTheme.typography.labelMedium, color = colors.title)
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { overlay.fraction.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                                color = colors.accent,
                                trackColor = Color.White.copy(alpha = 0.16f)
                            )
                        }
                    }
                }
            }
            is CinemaGestureOverlay.Volume -> {
                val barColor = when {
                    overlay.percent > 150 -> colors.boostOverdrive
                    overlay.percent > 100 -> colors.boostWarning
                    else -> colors.accent
                }
                GlassGesturePill {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(
                            imageVector = if (overlay.percent == 0) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = "Volume",
                            tint = barColor,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.width(148.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (overlay.percent > 100) "BOOST" else "Volume",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (overlay.percent > 100) barColor else colors.subtitle
                                )
                                Text(
                                    text = "${overlay.percent}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (overlay.percent > 100) barColor else colors.title
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { (overlay.percent / 200f).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                                color = barColor,
                                trackColor = Color.White.copy(alpha = 0.16f)
                            )
                        }
                    }
                }
            }
            is CinemaGestureOverlay.Seek -> {
                GlassGesturePill {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "${CinemaMath.formatTimecode(overlay.targetMs)} / ${CinemaMath.formatTimecode(overlay.durationMs)}",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.title
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = CinemaMath.formatSignedDelta(overlay.deltaMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.accent
                        )
                    }
                }
            }
            is CinemaGestureOverlay.DoubleTapSeek -> {
                GlassGesturePill {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = if (overlay.forward) Icons.Rounded.Forward10 else Icons.Rounded.Replay10,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(26.dp)
                        )
                        Text(
                            text = if (overlay.forward) "+${overlay.totalDeltaSec}s" else "-${overlay.totalDeltaSec}s",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.title,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            is CinemaGestureOverlay.FastForward -> {
                GlassGesturePill {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.FastForward,
                            contentDescription = "2x speed",
                            tint = colors.accent,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = "2.0× Speed",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.title
                        )
                    }
                }
            }
            is CinemaGestureOverlay.Zoom -> {
                GlassGesturePill {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.ZoomIn,
                            contentDescription = "Zoom",
                            tint = colors.accent,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = "${(overlay.scale * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.title
                        )
                    }
                }
            }
            CinemaGestureOverlay.None -> Unit
        }
    }
}

@Composable
private fun GlassGesturePill(content: @Composable () -> Unit) {
    val colors = LocalCinemaColors.current
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.glassElevated,
        border = BorderStroke(1.dp, colors.glassBorder)
    ) {
        Box(modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            content()
        }
    }
}
