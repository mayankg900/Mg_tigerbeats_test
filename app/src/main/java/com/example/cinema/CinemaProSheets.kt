package com.example.cinema

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pro Modal Sheets for Liquid Cinema:
 * - Tracks & Subtitles (Audio tracks, Subtitle tracks, External SRT/VTT/ASS loader, Size/Delay/Opacity)
 * - Playback Speed (0.25x..4.0x) & A-B Loop pins
 * - Audio Boost (100%..200% LoudnessEnhancer), ARMAC-O System EQ shortcut, and Sleep Timer
 * - Network / HLS / DASH / YouTube URL Stream Launcher
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CinemaProSheets(
    state: CinemaUiState,
    onDismiss: () -> Unit,
    onSelectAudioTrack: (CinemaTrackOption) -> Unit,
    onSelectSubtitleTrack: (CinemaTrackOption) -> Unit,
    onLoadExternalSubtitle: () -> Unit,
    onSubtitleScaleChange: (Float) -> Unit,
    onSubtitleDelayAdjust: (Long) -> Unit,
    onSubtitleDelayReset: () -> Unit,
    onSubtitleBgOpacityChange: (Float) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onSetLoopA: () -> Unit,
    onSetLoopB: () -> Unit,
    onClearLoop: () -> Unit,
    onVolumeBoostChange: (Int) -> Unit,
    onSleepTimerMinutes: (Int) -> Unit,
    onSleepEndOfVideo: (Boolean) -> Unit,
    onOpenArmacoEq: () -> Unit,
    onSubmitStreamUrl: (String) -> Unit,
    onOpenWebTheater: ((String) -> Unit)? = null
) {
    if (state.activeSheet == CinemaSheet.NONE) return
    val colors = LocalCinemaColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.glassElevated,
        contentColor = colors.title,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            when (state.activeSheet) {
                CinemaSheet.TRACKS_AND_SUBS -> TracksAndSubsContent(
                    state = state,
                    onSelectAudioTrack = onSelectAudioTrack,
                    onSelectSubtitleTrack = onSelectSubtitleTrack,
                    onLoadExternalSubtitle = onLoadExternalSubtitle,
                    onSubtitleScaleChange = onSubtitleScaleChange,
                    onSubtitleDelayAdjust = onSubtitleDelayAdjust,
                    onSubtitleDelayReset = onSubtitleDelayReset,
                    onSubtitleBgOpacityChange = onSubtitleBgOpacityChange
                )
                CinemaSheet.SPEED_AND_LOOP -> SpeedAndLoopContent(
                    state = state,
                    onSpeedChange = onSpeedChange,
                    onSetLoopA = onSetLoopA,
                    onSetLoopB = onSetLoopB,
                    onClearLoop = onClearLoop
                )
                CinemaSheet.AUDIO_AND_TIMER -> AudioAndTimerContent(
                    state = state,
                    onVolumeBoostChange = onVolumeBoostChange,
                    onSleepTimerMinutes = onSleepTimerMinutes,
                    onSleepEndOfVideo = onSleepEndOfVideo,
                    onOpenArmacoEq = onOpenArmacoEq
                )
                CinemaSheet.URL_STREAM -> UrlStreamContent(
                    onSubmitStreamUrl = onSubmitStreamUrl,
                    onOpenWebTheater = { url -> onOpenWebTheater?.invoke(url) }
                )
                CinemaSheet.NONE -> Unit
            }
            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

@Composable
private fun TracksAndSubsContent(
    state: CinemaUiState,
    onSelectAudioTrack: (CinemaTrackOption) -> Unit,
    onSelectSubtitleTrack: (CinemaTrackOption) -> Unit,
    onLoadExternalSubtitle: () -> Unit,
    onSubtitleScaleChange: (Float) -> Unit,
    onSubtitleDelayAdjust: (Long) -> Unit,
    onSubtitleDelayReset: () -> Unit,
    onSubtitleBgOpacityChange: (Float) -> Unit
) {
    val colors = LocalCinemaColors.current

    SheetHeader("Audio & Subtitle Tracks", "Switch streams or side-load external .SRT / .VTT / .ASS")

    // Audio Tracks
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Rounded.Audiotrack, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
        Text("Audio Tracks", style = MaterialTheme.typography.titleSmall, color = colors.title)
    }
    if (state.audioTracks.isEmpty()) {
        Text("Single default audio stream", style = MaterialTheme.typography.bodySmall, color = colors.subtitle)
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            state.audioTracks.forEach { track ->
                TrackOptionRow(
                    option = track,
                    testTag = "cinema_audio_track_${track.id}",
                    onClick = { onSelectAudioTrack(track) }
                )
            }
        }
    }

    HorizontalDivider(color = colors.glassBorder)

    // Subtitle Tracks + External Loader
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.ClosedCaption, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
            Text("Subtitles", style = MaterialTheme.typography.titleSmall, color = colors.title)
        }
        OutlinedButton(
            onClick = onLoadExternalSubtitle,
            border = BorderStroke(1.dp, colors.accent),
            modifier = Modifier
                .height(48.dp)
                .testTag("cinema_load_external_sub_button")
        ) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Load .SRT/.VTT", color = colors.accent)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.subtitleTracks.forEach { track ->
            TrackOptionRow(
                option = track,
                testTag = "cinema_sub_track_${track.id}",
                onClick = { onSelectSubtitleTrack(track) }
            )
        }
    }

    HorizontalDivider(color = colors.glassBorder)

    // Subtitle Styling & Sync Delay
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Caption Size", style = MaterialTheme.typography.labelLarge, color = colors.title)
            Text("${(state.subtitleScale * 100f).roundToInt()}%", style = MaterialTheme.typography.labelMedium, color = colors.accent)
        }
        Slider(
            value = state.subtitleScale,
            onValueChange = onSubtitleScaleChange,
            valueRange = 0.75f..1.75f,
            colors = SliderDefaults.colors(thumbColor = colors.accent, activeTrackColor = colors.accent)
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Background Opacity", style = MaterialTheme.typography.labelLarge, color = colors.title)
            Text("${(state.subtitleBgOpacity * 100f).roundToInt()}%", style = MaterialTheme.typography.labelMedium, color = colors.accent)
        }
        Slider(
            value = state.subtitleBgOpacity,
            onValueChange = onSubtitleBgOpacityChange,
            valueRange = 0f..0.95f,
            colors = SliderDefaults.colors(thumbColor = colors.accent, activeTrackColor = colors.accent)
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Subtitle Sync Delay", style = MaterialTheme.typography.labelLarge, color = colors.title)
            Text(
                text = if (state.subtitleDelayMs >= 0L) "+${state.subtitleDelayMs} ms" else "${state.subtitleDelayMs} ms",
                style = MaterialTheme.typography.labelMedium,
                color = colors.accent
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DelayButton("-500ms", Modifier.weight(1f)) { onSubtitleDelayAdjust(-500L) }
            DelayButton("-100ms", Modifier.weight(1f)) { onSubtitleDelayAdjust(-100L) }
            DelayButton("Reset", Modifier.weight(1f)) { onSubtitleDelayReset() }
            DelayButton("+100ms", Modifier.weight(1f)) { onSubtitleDelayAdjust(100L) }
            DelayButton("+500ms", Modifier.weight(1f)) { onSubtitleDelayAdjust(500L) }
        }
    }
}

@Composable
private fun DelayButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = LocalCinemaColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.glassSurface,
        border = BorderStroke(1.dp, colors.glassBorder),
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = colors.title)
        }
    }
}

@Composable
private fun TrackOptionRow(
    option: CinemaTrackOption,
    testTag: String,
    onClick: () -> Unit
) {
    val colors = LocalCinemaColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (option.selected) colors.accent.copy(alpha = 0.18f) else colors.glassSurface,
        border = BorderStroke(1.dp, if (option.selected) colors.accent else colors.glassBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (option.selected) colors.accent else colors.title
                )
                if (option.detail.isNotBlank()) {
                    Text(
                        text = option.detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.subtitle
                    )
                }
            }
            if (option.selected) {
                Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = colors.accent, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeedAndLoopContent(
    state: CinemaUiState,
    onSpeedChange: (Float) -> Unit,
    onSetLoopA: () -> Unit,
    onSetLoopB: () -> Unit,
    onClearLoop: () -> Unit
) {
    val colors = LocalCinemaColors.current
    val presets = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f, 4.0f)

    SheetHeader("Playback Speed & A-B Loop", "Fine-tune tempo or repeat a music/dialogue section")

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Playback Speed", style = MaterialTheme.typography.titleSmall, color = colors.title)
        Text(String.format(Locale.US, "%.2fx", state.playbackSpeed), style = MaterialTheme.typography.titleSmall, color = colors.accent)
    }

    Slider(
        value = state.playbackSpeed,
        onValueChange = { onSpeedChange((it * 20f).roundToInt() / 20f) },
        valueRange = 0.25f..4.0f,
        colors = SliderDefaults.colors(thumbColor = colors.accent, activeTrackColor = colors.accent)
    )

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        presets.forEach { spd ->
            val active = kotlin.math.abs(state.playbackSpeed - spd) < 0.03f
            SelectableChip(
                label = "${String.format(Locale.US, "%.2g", spd)}×",
                selected = active,
                testTag = "cinema_speed_chip_$spd",
                onClick = { onSpeedChange(spd) }
            )
        }
    }

    HorizontalDivider(color = colors.glassBorder)

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Rounded.Repeat, contentDescription = null, tint = colors.secondaryAccent, modifier = Modifier.size(20.dp))
        Text("A-B Section Loop", style = MaterialTheme.typography.titleSmall, color = colors.title)
    }

    val loopStatus = when {
        state.abLoopStartMs != null && state.abLoopEndMs != null ->
            "Looping ${CinemaMath.formatTimecode(state.abLoopStartMs)} → ${CinemaMath.formatTimecode(state.abLoopEndMs)}"
        state.abLoopStartMs != null ->
            "Point A pinned at ${CinemaMath.formatTimecode(state.abLoopStartMs)} — tap Set B next"
        else -> "Pin A and B points to repeat any segment seamlessly"
    }
    Text(loopStatus, style = MaterialTheme.typography.bodySmall, color = colors.subtitle)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Button(
            onClick = onSetLoopA,
            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .testTag("cinema_set_loop_a_button")
        ) {
            Text("Set A", fontWeight = FontWeight.Bold)
        }
        Button(
            onClick = onSetLoopB,
            colors = ButtonDefaults.buttonColors(containerColor = colors.secondaryAccent, contentColor = Color(0xFF041118)),
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .testTag("cinema_set_loop_b_button")
        ) {
            Text("Set B", fontWeight = FontWeight.Bold)
        }
        OutlinedButton(
            onClick = onClearLoop,
            border = BorderStroke(1.dp, colors.glassBorder),
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .testTag("cinema_clear_loop_button")
        ) {
            Text("Clear", color = colors.title)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioAndTimerContent(
    state: CinemaUiState,
    onVolumeBoostChange: (Int) -> Unit,
    onSleepTimerMinutes: (Int) -> Unit,
    onSleepEndOfVideo: (Boolean) -> Unit,
    onOpenArmacoEq: () -> Unit
) {
    val colors = LocalCinemaColors.current
    val boostColor = when {
        state.volumeBoostPercent > 150 -> colors.boostOverdrive
        state.volumeBoostPercent > 100 -> colors.boostWarning
        else -> colors.accent
    }

    SheetHeader("Audio Boost, MGarmac-o EQ & Sleep", "Hardware LoudnessEnhancer overdrive + MGarmac-o 3D audio link")

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Volume Boost", style = MaterialTheme.typography.titleSmall, color = colors.title)
        Text("${state.volumeBoostPercent}%", style = MaterialTheme.typography.titleSmall, color = boostColor)
    }

    Slider(
        value = state.volumeBoostPercent.toFloat(),
        onValueChange = { onVolumeBoostChange(it.roundToInt()) },
        valueRange = 100f..200f,
        colors = SliderDefaults.colors(thumbColor = boostColor, activeTrackColor = boostColor),
        modifier = Modifier.testTag("cinema_volume_boost_slider")
    )

    Text(
        text = if (state.volumeBoostPercent > 145) {
            "EarGuard Advisory: High gain above 145% may clip quiet recordings on headphones."
        } else {
            "EarGuard Safe Zone: Clean loudness lift up to 140% with zero distortion."
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (state.volumeBoostPercent > 145) colors.boostWarning else colors.subtitle
    )

    Button(
        onClick = onOpenArmacoEq,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.secondaryAccent.copy(alpha = 0.22f),
            contentColor = colors.secondaryAccent
        ),
        border = BorderStroke(1.dp, colors.secondaryAccent.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .testTag("cinema_sheet_armaco_eq_button")
    ) {
        Icon(Icons.Rounded.Equalizer, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text("Open MGarmac-o System 3D & Equalizer", fontWeight = FontWeight.Bold)
    }

    HorizontalDivider(color = colors.glassBorder)

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Rounded.Timer, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
        Text("Sleep Timer", style = MaterialTheme.typography.titleSmall, color = colors.title)
    }

    val timerLabel = when {
        state.sleepTimerRemainingMs > 0L -> "Pausing in ${CinemaMath.formatTimecode(state.sleepTimerRemainingMs)}"
        state.sleepEndOfVideo -> "Will pause automatically when this video ends"
        else -> "Timer inactive"
    }
    Text(timerLabel, style = MaterialTheme.typography.bodySmall, color = colors.subtitle)

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SelectableChip(
            label = "Off",
            selected = state.sleepTimerRemainingMs == 0L && !state.sleepEndOfVideo,
            testTag = "cinema_sleep_off",
            onClick = { onSleepTimerMinutes(0) }
        )
        listOf(15, 30, 45, 60).forEach { mins ->
            SelectableChip(
                label = "${mins}m",
                selected = false,
                testTag = "cinema_sleep_${mins}m",
                onClick = { onSleepTimerMinutes(mins) }
            )
        }
        SelectableChip(
            label = "End of Video",
            selected = state.sleepEndOfVideo,
            testTag = "cinema_sleep_end_video",
            onClick = { onSleepEndOfVideo(!state.sleepEndOfVideo) }
        )
    }
}

@Composable
private fun UrlStreamContent(
    onSubmitStreamUrl: (String) -> Unit,
    onOpenWebTheater: (String) -> Unit = {}
) {
    val colors = LocalCinemaColors.current
    var urlInput by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf<String?>(null) }

    SheetHeader(
        "Universal Stream & Site Auto-Fetch",
        "Paste any streaming page (anime/movie site), MP4, HLS (.m3u8), DASH (.mpd), or YouTube link"
    )

    OutlinedTextField(
        value = urlInput,
        onValueChange = {
            urlInput = it
            validationError = null
        },
        label = { Text("Video or Website URL") },
        placeholder = { Text("https://site.com/player/?v=... or video.m3u8") },
        leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null, tint = colors.accent) },
        singleLine = true,
        isError = validationError != null,
        supportingText = validationError?.let { err -> { Text(err, color = colors.boostOverdrive) } },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.accent,
            unfocusedBorderColor = colors.glassBorder,
            focusedTextColor = colors.title,
            unfocusedTextColor = colors.title
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cinema_url_stream_input")
    )

    Button(
        onClick = {
            val raw = urlInput.trim()
            val normalized = when {
                raw.startsWith("https://", true) -> raw
                raw.startsWith("http://", true) -> "https://" + raw.removePrefix("http://").removePrefix("HTTP://")
                raw.contains(".") && !raw.contains(" ") -> "https://$raw"
                else -> ""
            }
            if (normalized.isNotEmpty()) {
                onSubmitStreamUrl(normalized)
            } else {
                validationError = "Enter a valid website, MP4, HLS (.m3u8), or YouTube link"
            }
        },
        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .testTag("cinema_url_stream_play_button")
    ) {
        Text("Auto-Fetch & Play in Cinema", fontWeight = FontWeight.Bold)
    }

    Spacer(modifier = Modifier.height(8.dp))

    Button(
        onClick = {
            val raw = urlInput.trim()
            val normalized = when {
                raw.startsWith("https://", true) -> raw
                raw.startsWith("http://", true) -> "https://" + raw.removePrefix("http://").removePrefix("HTTP://")
                raw.contains(".") && !raw.contains(" ") -> "https://$raw"
                else -> "https://m.youtube.com/"
            }
            onOpenWebTheater(normalized)
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.glassSurface,
            contentColor = colors.title
        ),
        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag("cinema_url_open_web_theater_button")
    ) {
        Text("Open Live Web Sniffer & Theater", fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SheetHeader(title: String, subtitle: String) {
    val colors = LocalCinemaColors.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text = title, style = MaterialTheme.typography.headlineSmall, color = colors.title)
        Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = colors.subtitle)
    }
}

@Composable
private fun SelectableChip(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val colors = LocalCinemaColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.accent.copy(alpha = 0.22f) else colors.glassSurface,
        border = BorderStroke(1.dp, if (selected) colors.accent else colors.glassBorder),
        modifier = Modifier
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) colors.accent else colors.title
            )
        }
    }
}
