package com.example.cinema

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/**
 * Fullscreen Liquid Cinema Glass HUD:
 * - Translucent top bar (Back, Title, Background Audio, PiP, Codec Stats, Rotate)
 * - Live Codec/Decoder Stats Telemetry card ("Stats for Nerds")
 * - Scalable custom subtitle display
 * - Center transport cluster (Prev Frame, -10s, Luminous Play/Pause Orb, +10s, Next Frame)
 * - Scrubber with buffered range & A-B loop pins + horizontal Pro Tool Pill strip
 * - Screen-Lock shield with floating Unlock button
 */
@Composable
fun CinemaPlayerOverlay(
    state: CinemaUiState,
    hudVisible: Boolean,
    onInteraction: () -> Unit,
    onBackToHub: () -> Unit,
    onPlayPause: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
    onStepFrame: (Boolean) -> Unit,
    onToggleLock: () -> Unit,
    onCycleAspect: () -> Unit,
    onOpenSheet: (CinemaSheet) -> Unit,
    onScreenshot: () -> Unit,
    onEnterPip: () -> Unit,
    onEnterBackgroundAudio: () -> Unit,
    onToggleCodecStats: () -> Unit,
    onRotateScreen: () -> Unit,
    onOpenArmacoEq: () -> Unit,
    onRetryError: () -> Unit,
    onOpenWebTheater: (() -> Unit)? = null,
    enhanceState: VideoEnhanceState = VideoEnhanceState(),
    onToggleEnhance: () -> Unit = {},
    onSelectEnhanceMode: (VideoEnhanceMode) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = LocalCinemaColors.current

    Box(modifier = modifier.fillMaxSize()) {
        // 1. Subtitles rendered cleanly above bottom area (visible even when HUD is hidden, hidden in tiny PiP)
        if (!state.isInPip && state.activeSubtitleText.isNotBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        start = 24.dp,
                        end = 24.dp,
                        bottom = if (hudVisible && !state.isLocked) 142.dp else 32.dp
                    )
                    .navigationBarsPadding()
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Black.copy(alpha = state.subtitleBgOpacity.coerceIn(0f, 0.95f))
                ) {
                    Text(
                        text = state.activeSubtitleText,
                        color = Color.White,
                        fontSize = (16f * state.subtitleScale).sp,
                        lineHeight = (22f * state.subtitleScale).sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // 1B. Live Original vs Enhanced Comparison Indicator (shows while holding Compare)
        if (!state.isInPip && enhanceState.isComparing && enhanceState.compareSplitX != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures { change, _ ->
                            change.consume()
                            val frac = (change.position.x / size.width.toFloat()).coerceIn(0.05f, 0.95f)
                            VideoEnhancerEngine.updateCompareSplit(frac)
                        }
                    }
            ) {
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = Color.Black.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.3f)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(start = 20.dp, top = 76.dp)
                ) {
                    Text(
                        text = "ORIGINAL",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Black),
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = colors.accent.copy(alpha = 0.85f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(end = 20.dp, top = 76.dp)
                ) {
                    Text(
                        text = "ENHANCED · ${enhanceState.mode.label.uppercase(Locale.US)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Black),
                        color = colors.onAccent,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // 2. Live Codec / Decoder Telemetry Card ("Stats for Nerds")
        if (!state.isInPip && state.showCodecStats) {
            CodecStatsCard(
                state = state,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(start = 16.dp, top = 74.dp)
            )
        }

        // 3. Screen-Lock Shield
        if (state.isLocked && !state.isInPip) {
            AnimatedVisibility(
                visible = hudVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .displayCutoutPadding()
                    .padding(start = 20.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = colors.glassElevated,
                    border = BorderStroke(1.5.dp, colors.accent.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .clickable {
                            onInteraction()
                            onToggleLock()
                        }
                        .testTag("cinema_unlock_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LockOpen,
                            contentDescription = "Unlock screen",
                            tint = colors.accent,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = "Tap to Unlock",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.title
                        )
                    }
                }
            }
        }

        // 4. Main Unlocked Fullscreen HUD
        AnimatedVisibility(
            visible = hudVisible && !state.isLocked && !state.isInPip,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top scrim gradient
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(116.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.80f), Color.Transparent)
                            )
                        )
                )
                // Bottom scrim gradient
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.88f))
                            )
                        )
                )

                // Top Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .displayCutoutPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HudCircleIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back to Cinema Hub",
                        testTag = "cinema_player_back_button",
                        onClick = { onInteraction(); onBackToHub() }
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.currentVideo?.title ?: "Liquid Cinema",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val meta = buildList {
                            state.currentVideo?.resolutionLabel?.takeIf { it.isNotBlank() }?.let { add(it) }
                            state.currentVideo?.sourceTag?.takeIf { it.isNotBlank() }?.let { add(it) }
                            if (state.volumeBoostPercent > 100) add("BOOST ${state.volumeBoostPercent}%")
                            if (state.sleepTimerRemainingMs > 0L) add("SLEEP ${CinemaMath.formatTimecode(state.sleepTimerRemainingMs)}")
                            else if (state.sleepEndOfVideo) add("SLEEP END")
                        }.joinToString(" · ")
                        if (meta.isNotEmpty()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HudCircleIconButton(
                            icon = Icons.Rounded.AutoAwesome,
                            contentDescription = if (enhanceState.enabled) "Disable Video Enhance" else "Enable Video Enhance",
                            highlighted = enhanceState.enabled,
                            testTag = "cinema_top_enhance_button",
                            onClick = { onInteraction(); onToggleEnhance() }
                        )
                        HudCircleIconButton(
                            icon = Icons.Rounded.Headphones,
                            contentDescription = "Background Audio Mode",
                            highlighted = state.isBackgroundAudio,
                            testTag = "cinema_bg_audio_button",
                            onClick = { onInteraction(); onEnterBackgroundAudio() }
                        )
                        HudCircleIconButton(
                            icon = Icons.Rounded.PictureInPictureAlt,
                            contentDescription = "Picture in Picture",
                            testTag = "cinema_pip_button",
                            onClick = { onInteraction(); onEnterPip() }
                        )
                        HudCircleIconButton(
                            icon = Icons.Rounded.Info,
                            contentDescription = "Toggle Codec Stats",
                            highlighted = state.showCodecStats,
                            testTag = "cinema_stats_button",
                            onClick = { onInteraction(); onToggleCodecStats() }
                        )
                        HudCircleIconButton(
                            icon = Icons.Rounded.ScreenRotation,
                            contentDescription = "Rotate screen",
                            testTag = "cinema_rotate_button",
                            onClick = { onInteraction(); onRotateScreen() }
                        )
                    }
                }

                // Center Transport Cluster
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    HudCircleIconButton(
                        icon = Icons.Rounded.SkipPrevious,
                        contentDescription = "Previous frame",
                        testTag = "cinema_prev_frame_button",
                        onClick = { onInteraction(); onStepFrame(false) }
                    )
                    HudCircleIconButton(
                        icon = Icons.Rounded.Replay10,
                        contentDescription = "Rewind 10 seconds",
                        testTag = "cinema_rewind_10_button",
                        onClick = { onInteraction(); onSeekBy(-10_000L) }
                    )

                    // Luminous Primary Play/Pause Orb
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    listOf(colors.accent.copy(alpha = 0.92f), colors.secondaryAccent.copy(alpha = 0.85f))
                                )
                            )
                            .border(2.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                            .clickable {
                                onInteraction()
                                onPlayPause()
                            }
                            .testTag("cinema_play_pause_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) "Pause" else "Play",
                            tint = colors.onAccent,
                            modifier = Modifier.size(38.dp)
                        )
                    }

                    HudCircleIconButton(
                        icon = Icons.Rounded.Forward10,
                        contentDescription = "Forward 10 seconds",
                        testTag = "cinema_forward_10_button",
                        onClick = { onInteraction(); onSeekBy(10_000L) }
                    )
                    HudCircleIconButton(
                        icon = Icons.Rounded.SkipNext,
                        contentDescription = "Next frame",
                        testTag = "cinema_next_frame_button",
                        onClick = { onInteraction(); onStepFrame(true) }
                    )
                }

                // Bottom Timeline & Pro Tool Strip
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .displayCutoutPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    if (enhanceState.enabled) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            VideoEnhanceMode.entries.forEach { mode ->
                                val selected = enhanceState.mode == mode
                                Surface(
                                    shape = RoundedCornerShape(99.dp),
                                    color = if (selected) colors.accent else colors.glassElevated,
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) colors.accent else colors.glassBorder
                                    ),
                                    modifier = Modifier
                                        .height(48.dp)
                                        .clip(RoundedCornerShape(99.dp))
                                        .clickable {
                                            onInteraction()
                                            onSelectEnhanceMode(mode)
                                        }
                                        .testTag("cinema_enhance_mode_${mode.id}")
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 14.dp)
                                    ) {
                                        Text(
                                            text = mode.label,
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                            color = if (selected) colors.onAccent else colors.title
                                        )
                                    }
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(99.dp),
                                color = if (enhanceState.isComparing) colors.secondaryAccent else colors.glassElevated,
                                border = BorderStroke(1.dp, colors.secondaryAccent.copy(alpha = 0.7f)),
                                modifier = Modifier
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .pointerInput(Unit) {
                                        detectTapGestures(
                                            onPress = {
                                                onInteraction()
                                                VideoEnhancerEngine.setComparing(true, 0.5f)
                                                tryAwaitRelease()
                                                VideoEnhancerEngine.setComparing(false)
                                            }
                                        )
                                    }
                                    .testTag("cinema_enhance_compare_button")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Compare,
                                        contentDescription = "Hold to compare Original vs Enhanced",
                                        tint = if (enhanceState.isComparing) colors.onAccent else colors.secondaryAccent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Hold to Compare",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = if (enhanceState.isComparing) colors.onAccent else colors.secondaryAccent
                                    )
                                }
                            }
                        }
                    }

                    CinemaScrubberBar(
                        positionMs = state.positionMs,
                        durationMs = state.durationMs,
                        bufferedMs = state.bufferedMs,
                        abStartMs = state.abLoopStartMs,
                        abEndMs = state.abLoopEndMs,
                        onSeekCommit = {
                            onInteraction()
                            onSeekTo(it)
                        }
                    )

                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = CinemaMath.formatTimecode(state.positionMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.title
                        )
                        if (state.abLoopStartMs != null) {
                            val aStr = CinemaMath.formatTimecode(state.abLoopStartMs)
                            val bStr = state.abLoopEndMs?.let { CinemaMath.formatTimecode(it) } ?: "…"
                            Text(
                                text = "A-B LOOP $aStr → $bStr",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.secondaryAccent
                            )
                        }
                        Text(
                            text = CinemaMath.formatTimecode(state.durationMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.subtitle
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ProToolPill(
                            icon = Icons.Rounded.AutoAwesome,
                            label = if (enhanceState.enabled) "Enhance · ${enhanceState.mode.label}" else "Enhance",
                            highlighted = enhanceState.enabled,
                            testTag = "cinema_tool_enhance",
                            onClick = { onInteraction(); onToggleEnhance() }
                        )
                        ProToolPill(
                            icon = Icons.Rounded.Lock,
                            label = "Lock",
                            testTag = "cinema_tool_lock",
                            onClick = { onInteraction(); onToggleLock() }
                        )
                        ProToolPill(
                            icon = Icons.Rounded.AspectRatio,
                            label = state.aspectMode.shortLabel,
                            highlighted = state.aspectMode != CinemaAspectMode.FIT,
                            testTag = "cinema_tool_aspect",
                            onClick = { onInteraction(); onCycleAspect() }
                        )
                        ProToolPill(
                            icon = Icons.Rounded.Speed,
                            label = if (state.abLoopStartMs != null) {
                                "${String.format(Locale.US, "%.2gx", state.playbackSpeed)} · A-B"
                            } else {
                                String.format(Locale.US, "%.2gx", state.playbackSpeed)
                            },
                            highlighted = state.playbackSpeed != 1.0f || state.abLoopStartMs != null,
                            testTag = "cinema_tool_speed_ab",
                            onClick = { onInteraction(); onOpenSheet(CinemaSheet.SPEED_AND_LOOP) }
                        )
                        ProToolPill(
                            icon = Icons.Rounded.Subtitles,
                            label = "Tracks",
                            highlighted = state.externalSubtitleName != null,
                            testTag = "cinema_tool_tracks",
                            onClick = { onInteraction(); onOpenSheet(CinemaSheet.TRACKS_AND_SUBS) }
                        )
                        ProToolPill(
                            icon = Icons.AutoMirrored.Rounded.VolumeUp,
                            label = if (state.volumeBoostPercent > 100) "${state.volumeBoostPercent}%" else "Boost",
                            highlighted = state.volumeBoostPercent > 100 || state.sleepTimerRemainingMs > 0L || state.sleepEndOfVideo,
                            testTag = "cinema_tool_boost_sleep",
                            onClick = { onInteraction(); onOpenSheet(CinemaSheet.AUDIO_AND_TIMER) }
                        )
                        ProToolPill(
                            icon = Icons.Rounded.CameraAlt,
                            label = "Snap",
                            testTag = "cinema_tool_screenshot",
                            onClick = { onInteraction(); onScreenshot() }
                        )
                        ProToolPill(
                            icon = Icons.Rounded.Equalizer,
                            label = "MGarmac-o EQ",
                            testTag = "cinema_tool_armaco_eq",
                            onClick = { onInteraction(); onOpenArmacoEq() }
                        )
                    }
                }
            }
        }

        // 5. Buffering / Resolving indicator
        if (state.isBuffering || state.isResolvingStream) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = colors.glassElevated,
                border = BorderStroke(1.dp, colors.glassBorder),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(
                        color = colors.accent,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = if (state.isResolvingStream) "Resolving stream…" else "Buffering…",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.title
                    )
                }
            }
        }

        // 6. Error Recovery Card
        if (!state.errorMessage.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = colors.glassElevated,
                border = BorderStroke(1.dp, colors.boostOverdrive.copy(alpha = 0.6f)),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
                    .widthIn(max = 400.dp)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = colors.boostOverdrive,
                        modifier = Modifier.size(34.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Playback Interrupted",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.title
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = state.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.subtitle,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onRetryError,
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text("Retry", fontWeight = FontWeight.Bold)
                        }
                        if (onOpenWebTheater != null) {
                            Button(
                                onClick = onOpenWebTheater,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0EA5E9), contentColor = Color.White),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("cinema_error_web_theater_button")
                            ) {
                                Text("Web Theater", fontWeight = FontWeight.Bold)
                            }
                        }
                        Button(
                            onClick = onBackToHub,
                            colors = ButtonDefaults.buttonColors(containerColor = colors.glassSurface, contentColor = colors.title),
                            border = BorderStroke(1.dp, colors.glassBorder),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text("Hub")
                        }
                    }
                }
            }
        }

        // 7. Floating Glass Toast Pill
        AnimatedVisibility(
            visible = !state.toastMessage.isNullOrBlank() && !state.isInPip,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 68.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = colors.glassElevated,
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.55f))
            ) {
                Text(
                    text = state.toastMessage.orEmpty(),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.title,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun HudCircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    highlighted: Boolean = false,
    testTag: String,
    onClick: () -> Unit
) {
    val colors = LocalCinemaColors.current
    Surface(
        shape = CircleShape,
        color = if (highlighted) colors.accent.copy(alpha = 0.24f) else colors.glassSurface,
        border = BorderStroke(1.dp, if (highlighted) colors.accent else colors.glassBorder)
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(48.dp)
                .testTag(testTag)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (highlighted) colors.accent else colors.title,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun ProToolPill(
    icon: ImageVector,
    label: String,
    highlighted: Boolean = false,
    testTag: String,
    onClick: () -> Unit
) {
    val colors = LocalCinemaColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (highlighted) colors.accent.copy(alpha = 0.22f) else colors.glassSurface,
        border = BorderStroke(1.dp, if (highlighted) colors.accent else colors.glassBorder),
        modifier = Modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (highlighted) colors.accent else colors.title,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (highlighted) colors.accent else colors.title
            )
        }
    }
}

@Composable
private fun CinemaScrubberBar(
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
    abStartMs: Long?,
    abEndMs: Long?,
    onSeekCommit: (Long) -> Unit
) {
    val colors = LocalCinemaColors.current
    val safeDur = durationMs.coerceAtLeast(1L)
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val playedFraction = if (isDragging) {
        dragFraction
    } else {
        (positionMs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
    }
    val bufferedFraction = (bufferedMs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
    val aFrac = abStartMs?.let { (it.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f) }
    val bFrac = abEndMs?.let { (it.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f) }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .testTag("cinema_scrubber_bar")
            .pointerInput(safeDur) {
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                    onSeekCommit((frac * safeDur).toLong())
                }
            }
            .pointerInput(safeDur) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        dragFraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        dragFraction = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        isDragging = false
                        onSeekCommit((dragFraction * safeDur).toLong())
                    },
                    onDragCancel = {
                        isDragging = false
                    }
                )
            }
    ) {
        val trackHeight = 5.dp.toPx()
        val cy = size.height / 2f
        val top = cy - trackHeight / 2f
        val corner = CornerRadius(trackHeight / 2f, trackHeight / 2f)

        // Base track
        drawRoundRect(
            color = Color.White.copy(alpha = 0.20f),
            topLeft = Offset(0f, top),
            size = Size(size.width, trackHeight),
            cornerRadius = corner
        )
        // Buffered range
        drawRoundRect(
            color = Color.White.copy(alpha = 0.36f),
            topLeft = Offset(0f, top),
            size = Size(size.width * bufferedFraction, trackHeight),
            cornerRadius = corner
        )
        // A-B Loop Highlight Span
        if (aFrac != null && bFrac != null && bFrac > aFrac) {
            drawRoundRect(
                color = colors.secondaryAccent.copy(alpha = 0.65f),
                topLeft = Offset(size.width * aFrac, top - 1.dp.toPx()),
                size = Size(size.width * (bFrac - aFrac), trackHeight + 2.dp.toPx()),
                cornerRadius = corner
            )
        }
        // Played track
        drawRoundRect(
            color = colors.accent,
            topLeft = Offset(0f, top),
            size = Size(size.width * playedFraction, trackHeight),
            cornerRadius = corner
        )
        // A & B Loop Pin markers
        aFrac?.let { f ->
            drawCircle(
                color = colors.secondaryAccent,
                radius = 5.dp.toPx(),
                center = Offset(size.width * f, cy)
            )
        }
        bFrac?.let { f ->
            drawCircle(
                color = colors.secondaryAccent,
                radius = 5.dp.toPx(),
                center = Offset(size.width * f, cy)
            )
        }
        // Luminous Scrubber Thumb
        val thumbX = (size.width * playedFraction).coerceIn(8.dp.toPx(), size.width - 8.dp.toPx())
        drawCircle(
            color = colors.accent.copy(alpha = 0.32f),
            radius = if (isDragging) 14.dp.toPx() else 11.dp.toPx(),
            center = Offset(thumbX, cy)
        )
        drawCircle(
            color = Color.White,
            radius = if (isDragging) 7.5.dp.toPx() else 6.dp.toPx(),
            center = Offset(thumbX, cy)
        )
    }
}

@Composable
private fun CodecStatsCard(
    state: CinemaUiState,
    modifier: Modifier = Modifier
) {
    val colors = LocalCinemaColors.current
    val s = state.codecStats
    val fpsStr = if (s.frameRate > 0f) String.format(Locale.US, "%.2f fps", s.frameRate) else "—"
    val vRate = if (s.videoBitrateKbps > 0) "${s.videoBitrateKbps} kbps" else "—"
    val aRate = if (s.audioBitrateKbps > 0) "${s.audioBitrateKbps} kbps" else "—"
    val audioDetail = buildString {
        append(s.audioCodec)
        if (s.audioSampleRateHz > 0) append(" · ${s.audioSampleRateHz / 1000}kHz")
        if (s.audioChannels > 0) append(" · ${s.audioChannels}ch")
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xD9050812),
        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
        modifier = modifier
            .widthIn(max = 290.dp)
            .testTag("cinema_codec_stats_card")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = "LIQUID CINEMA TELEMETRY",
                style = MaterialTheme.typography.labelSmall,
                color = colors.accent,
                fontWeight = FontWeight.Bold
            )
            StatLine("Video", "${s.videoCodec} · ${s.resolution} · $fpsStr")
            StatLine("V-Bitrate", "$vRate  |  A-Bitrate: $aRate")
            StatLine("Audio", audioDetail)
            StatLine("Decoder", s.decoderName)
            StatLine("Dropped", "${s.droppedFrames} frames  |  Buf: ${s.bufferAheadMs / 1000}s")
            StatLine("Speed/Boost", "${String.format(Locale.US, "%.2gx", state.playbackSpeed)} · ${state.volumeBoostPercent}% · Zoom ${(state.zoomScale * 100).toInt()}%")
        }
    }
}

@Composable
private fun StatLine(key: String, value: String) {
    val colors = LocalCinemaColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "$key:",
            style = MaterialTheme.typography.labelSmall,
            color = colors.subtitle
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            color = colors.title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
