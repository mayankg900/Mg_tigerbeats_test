package com.tigerbeats.armaco

import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// Cybercity Night DJ Palette (scoped privately to DJ Mode console)
private object DjPalette {
    val NightBg = Color(0xFF09060B)
    val DeckSurface = Color(0xFF130D16)
    val DeckElevated = Color(0xFF1D1322)
    val CardBorder = Color(0xFF33203A)
    val NeonRed = Color(0xFFFF2E4C)
    val NeonOrange = Color(0xFFFF8A00)
    val NeonAmber = Color(0xFFFFC247)
    val SafeGreen = Color(0xFF22E58B)
    val TextPrimary = Color(0xFFF9F4FA)
    val TextMuted = Color(0xFFB39EB9)
    val DangerBanner = Color(0xFF4A0E1B)
    val KnobBody = Color(0xFF1B1520)
    val KnobTrack = Color(0xFF35263C)
}

/**
 * Cybercity Night Pro DJ Speaker Equaliser Console (2-Deck Pioneer DJM-style).
 * Strictly preserves EarGuard safety (>85% warning even in DJ Mode), Hold-to-Compare,
 * local audio file loading, and zero-distortion brick-wall limiting.
 */
@Composable
fun DjMixerScreen(
    onPickDeckAFile: () -> Unit,
    onPickDeckBFile: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val mixerState by DJMixer2Deck.uiState.collectAsStateWithLifecycle()
    val deviceState by AudioDeviceManager.state.collectAsStateWithLifecycle()
    val unifiedStatus by MGarmacSoundEngine.status.collectAsStateWithLifecycle()

    val earGuardTriggered = mixerState.earGuardWarningActive || unifiedStatus.earGuardWarning
    val scrollState = rememberScrollState()
    val uiScope = rememberCoroutineScope()
    var deckADemoJob by remember { mutableStateOf<Job?>(null) }
    var deckBDemoJob by remember { mutableStateOf<Job?>(null) }

    val loadDeckADemo: () -> Unit = {
        deckADemoJob?.cancel()
        deckADemoJob = uiScope.launch(Dispatchers.Default) {
            DJMixer2Deck.loadSynthDemoBeatAsync(context, DeckId.A)
        }
    }
    val loadDeckBDemo: () -> Unit = {
        deckBDemoJob?.cancel()
        deckBDemoJob = uiScope.launch(Dispatchers.Default) {
            DJMixer2Deck.loadSynthDemoBeatAsync(context, DeckId.B)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF120710), DjPalette.NightBg, Color(0xFF07050A))
                )
            )
            .verticalScroll(scrollState)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Top DJ Mode Header Bar
        DjModeHeaderCard(
            deviceState = deviceState,
            mixerState = mixerState,
            onToggleManualDj = {
                AudioDeviceManager.setManualDjModeOverride(context, !deviceState.isDjModeManualOverride)
            },
            onRefreshDevice = {
                MGarmacSoundEngine.refreshUnifiedStatus(context)
                Toast.makeText(
                    context,
                    "MGarmac-o Detected: ${AudioDeviceManager.state.value.deviceName} - ${AudioDeviceManager.state.value.category.modeLabel}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )

        // 2. EarGuard Safety Banner (stays active even inside DJ Mode!)
        AnimatedVisibility(visible = earGuardTriggered) {
            EarGuardWarningBanner(
                volumePercent = maxOf((mixerState.masterVolume * 100f).roundToInt(), unifiedStatus.earGuardVolumePercent)
            )
        }

        // 2b. Recoverable DJ Engine / Decode Error Banner
        val djError = mixerState.errorMessage
        AnimatedVisibility(visible = !djError.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = DjPalette.DangerBanner,
                border = BorderStroke(1.dp, DjPalette.NeonOrange),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("dj_error_banner")
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = "DJ mixer error",
                        tint = DjPalette.NeonOrange,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = djError.orEmpty(),
                        color = Color(0xFFFFE7D6),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { DJMixer2Deck.clearError() }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss DJ mixer error",
                            tint = Color(0xFFFFE7D6),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // 3. Responsive Dual-Deck Area
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val wideLayout = maxWidth >= 740.dp
            if (wideLayout) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    DjDeckCard(
                        deck = mixerState.deckA,
                        accent = DjPalette.NeonRed,
                        onPickFile = onPickDeckAFile,
                        onLoadDemo = loadDeckADemo,
                        onTogglePlay = { DJMixer2Deck.togglePlay(context, DeckId.A) },
                        onTapCue = { DJMixer2Deck.tapCue(DeckId.A) },
                        onSync = { DJMixer2Deck.syncDeckToOther(DeckId.A) },
                        onSeek = { DJMixer2Deck.seekToFraction(DeckId.A, it) },
                        onLoopBeats = { DJMixer2Deck.setLoopBeats(DeckId.A, it) },
                        onHotCue = { DJMixer2Deck.triggerHotCue(DeckId.A, it) },
                        onClearHotCue = { DJMixer2Deck.clearHotCue(DeckId.A, it) },
                        onEqChange = { b, db -> DJMixer2Deck.setEqBandGain(DeckId.A, b, db) },
                        onEqKill = { DJMixer2Deck.toggleEqKill(DeckId.A, it) },
                        onFilterChange = { DJMixer2Deck.setColorFilter(DeckId.A, it) },
                        onGainChange = { DJMixer2Deck.setDeckGainDb(DeckId.A, it) },
                        onToggleBassBoost = { DJMixer2Deck.toggleBassBoostPro(DeckId.A) },
                        onFaderChange = { DJMixer2Deck.setChannelFader(DeckId.A, it) },
                        modifier = Modifier.weight(1f)
                    )
                    DjDeckCard(
                        deck = mixerState.deckB,
                        accent = DjPalette.NeonOrange,
                        onPickFile = onPickDeckBFile,
                        onLoadDemo = loadDeckBDemo,
                        onTogglePlay = { DJMixer2Deck.togglePlay(context, DeckId.B) },
                        onTapCue = { DJMixer2Deck.tapCue(DeckId.B) },
                        onSync = { DJMixer2Deck.syncDeckToOther(DeckId.B) },
                        onSeek = { DJMixer2Deck.seekToFraction(DeckId.B, it) },
                        onLoopBeats = { DJMixer2Deck.setLoopBeats(DeckId.B, it) },
                        onHotCue = { DJMixer2Deck.triggerHotCue(DeckId.B, it) },
                        onClearHotCue = { DJMixer2Deck.clearHotCue(DeckId.B, it) },
                        onEqChange = { b, db -> DJMixer2Deck.setEqBandGain(DeckId.B, b, db) },
                        onEqKill = { DJMixer2Deck.toggleEqKill(DeckId.B, it) },
                        onFilterChange = { DJMixer2Deck.setColorFilter(DeckId.B, it) },
                        onGainChange = { DJMixer2Deck.setDeckGainDb(DeckId.B, it) },
                        onToggleBassBoost = { DJMixer2Deck.toggleBassBoostPro(DeckId.B) },
                        onFaderChange = { DJMixer2Deck.setChannelFader(DeckId.B, it) },
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DjDeckCard(
                        deck = mixerState.deckA,
                        accent = DjPalette.NeonRed,
                        onPickFile = onPickDeckAFile,
                        onLoadDemo = loadDeckADemo,
                        onTogglePlay = { DJMixer2Deck.togglePlay(context, DeckId.A) },
                        onTapCue = { DJMixer2Deck.tapCue(DeckId.A) },
                        onSync = { DJMixer2Deck.syncDeckToOther(DeckId.A) },
                        onSeek = { DJMixer2Deck.seekToFraction(DeckId.A, it) },
                        onLoopBeats = { DJMixer2Deck.setLoopBeats(DeckId.A, it) },
                        onHotCue = { DJMixer2Deck.triggerHotCue(DeckId.A, it) },
                        onClearHotCue = { DJMixer2Deck.clearHotCue(DeckId.A, it) },
                        onEqChange = { b, db -> DJMixer2Deck.setEqBandGain(DeckId.A, b, db) },
                        onEqKill = { DJMixer2Deck.toggleEqKill(DeckId.A, it) },
                        onFilterChange = { DJMixer2Deck.setColorFilter(DeckId.A, it) },
                        onGainChange = { DJMixer2Deck.setDeckGainDb(DeckId.A, it) },
                        onToggleBassBoost = { DJMixer2Deck.toggleBassBoostPro(DeckId.A) },
                        onFaderChange = { DJMixer2Deck.setChannelFader(DeckId.A, it) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    DjCrossfaderCenterStrip(
                        state = mixerState,
                        onCrossfaderChange = { DJMixer2Deck.setCrossfader(it) }
                    )
                    DjDeckCard(
                        deck = mixerState.deckB,
                        accent = DjPalette.NeonOrange,
                        onPickFile = onPickDeckBFile,
                        onLoadDemo = loadDeckBDemo,
                        onTogglePlay = { DJMixer2Deck.togglePlay(context, DeckId.B) },
                        onTapCue = { DJMixer2Deck.tapCue(DeckId.B) },
                        onSync = { DJMixer2Deck.syncDeckToOther(DeckId.B) },
                        onSeek = { DJMixer2Deck.seekToFraction(DeckId.B, it) },
                        onLoopBeats = { DJMixer2Deck.setLoopBeats(DeckId.B, it) },
                        onHotCue = { DJMixer2Deck.triggerHotCue(DeckId.B, it) },
                        onClearHotCue = { DJMixer2Deck.clearHotCue(DeckId.B, it) },
                        onEqChange = { b, db -> DJMixer2Deck.setEqBandGain(DeckId.B, b, db) },
                        onEqKill = { DJMixer2Deck.toggleEqKill(DeckId.B, it) },
                        onFilterChange = { DJMixer2Deck.setColorFilter(DeckId.B, it) },
                        onGainChange = { DJMixer2Deck.setDeckGainDb(DeckId.B, it) },
                        onToggleBassBoost = { DJMixer2Deck.toggleBassBoostPro(DeckId.B) },
                        onFaderChange = { DJMixer2Deck.setChannelFader(DeckId.B, it) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Show crossfader strip underneath side-by-side decks on wide screens
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (maxWidth >= 740.dp) {
                DjCrossfaderCenterStrip(
                    state = mixerState,
                    onCrossfaderChange = { DJMixer2Deck.setCrossfader(it) }
                )
            }
        }

        // 4. Bottom Master Bus Section (Master Volume + Limiter + Mono/Stereo + Adaptive Loudness + Hold-to-Compare)
        DjMasterBusCard(
            state = mixerState,
            onMasterVolumeChange = {
                DJMixer2Deck.setMasterVolume(it)
                MGarmacSoundEngine.refreshUnifiedStatus(context)
            },
            onMonoToggle = { DJMixer2Deck.setMonoOutput(it) },
            onAdaptiveToggle = { DJMixer2Deck.setAdaptiveLoudness(it) },
            onCompareChange = { DJMixer2Deck.setCompareBypass(it) }
        )

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun DjModeHeaderCard(
    deviceState: ConnectedAudioDeviceState,
    mixerState: DjMixerUiState,
    onToggleManualDj: () -> Unit,
    onRefreshDevice: () -> Unit
) {
    val active = deviceState.isDjModeActive
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = DjPalette.DeckSurface,
        border = BorderStroke(
            width = 1.2.dp,
            brush = Brush.horizontalGradient(
                if (active) listOf(DjPalette.NeonRed, DjPalette.NeonOrange)
                else listOf(DjPalette.CardBorder, DjPalette.CardBorder)
            )
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (active) "DJ MODE - Connected: ${deviceState.deviceName}"
                        else "DJ Console Ready • ${deviceState.deviceName}",
                        color = if (active) DjPalette.NeonAmber else DjPalette.TextPrimary,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 15.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (deviceState.isDjModeAutoActive) {
                            "Auto-Activated • Flat Pro Output • Voice Booster Auto-OFF"
                        } else if (deviceState.isDjModeManualOverride) {
                            "Manual DJ Preview Active • Voice Booster Auto-OFF"
                        } else {
                            "Earphones keep DJ Mode OFF automatically (${deviceState.category.modeLabel})"
                        },
                        color = DjPalette.TextMuted,
                        fontSize = 11.sp,
                        lineHeight = 14.sp
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = DjPalette.DeckElevated,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onRefreshDevice)
                        .testTag("dj_refresh_device_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh connected audio device",
                            tint = DjPalette.NeonOrange,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val srKhz = (mixerState.sampleRateHz / 1000f)
                val bitsLabel = if (mixerState.usingPcm16) "16-bit" else "32-bit"
                StatusPill(
                    label = String.format("%.1f kHz • %s", srKhz, bitsLabel),
                    accent = DjPalette.NeonRed
                )
                StatusPill(
                    label = String.format("~%.0f ms Latency", mixerState.estimatedLatencyMs),
                    accent = DjPalette.SafeGreen
                )
                Spacer(modifier = Modifier.weight(1f))
                if (!deviceState.isDjModeAutoActive) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (deviceState.isDjModeManualOverride) DjPalette.NeonRed.copy(alpha = 0.25f)
                        else DjPalette.DeckElevated,
                        border = BorderStroke(
                            1.dp,
                            if (deviceState.isDjModeManualOverride) DjPalette.NeonRed else DjPalette.CardBorder
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(50))
                            .clickable(onClick = onToggleManualDj)
                            .testTag("dj_manual_preview_toggle")
                    ) {
                        Text(
                            text = if (deviceState.isDjModeManualOverride) "DJ ON" else "Preview DJ",
                            color = if (deviceState.isDjModeManualOverride) DjPalette.NeonRed else DjPalette.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EarGuardWarningBanner(volumePercent: Int) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = DjPalette.DangerBanner,
        border = BorderStroke(1.2.dp, DjPalette.NeonRed),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("dj_earguard_warning_banner")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = "EarGuard high volume warning",
                tint = DjPalette.NeonAmber,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "MGarmac-o EarGuard Alert ($volumePercent%)",
                    color = DjPalette.NeonAmber,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
                Text(
                    text = "Output exceeds 85%. Lower Master Volume to protect hearing and speaker cones.",
                    color = Color(0xFFFFD8DE),
                    fontSize = 11.sp
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DjDeckCard(
    deck: DjDeckUiState,
    accent: Color,
    onPickFile: () -> Unit,
    onLoadDemo: () -> Unit,
    onTogglePlay: () -> Unit,
    onTapCue: () -> Unit,
    onSync: () -> Unit,
    onSeek: (Float) -> Unit,
    onLoopBeats: (Int) -> Unit,
    onHotCue: (Int) -> Unit,
    onClearHotCue: (Int) -> Unit,
    onEqChange: (DjEqBand, Float) -> Unit,
    onEqKill: (DjEqBand) -> Unit,
    onFilterChange: (Float) -> Unit,
    onGainChange: (Float) -> Unit,
    onToggleBassBoost: () -> Unit,
    onFaderChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val label = if (deck.id == DeckId.A) "DECK A" else "DECK B"

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = DjPalette.DeckSurface,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
        modifier = modifier.testTag("dj_deck_${deck.id.name.lowercase()}_card")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Deck Title + Load Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = accent.copy(alpha = 0.2f),
                    border = BorderStroke(1.dp, accent)
                ) {
                    Text(
                        text = label,
                        color = accent,
                        fontWeight = FontWeight.Black,
                        fontSize = 11.sp,
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Text(
                    text = deck.title,
                    color = DjPalette.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = String.format("%.1f BPM", deck.effectiveBpm),
                    color = accent,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }

            // Load local file + Demo beat actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onPickFile,
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.65f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("dj_load_file_${deck.id.name.lowercase()}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = "Load local audio file to $label",
                        tint = accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Load Audio", color = DjPalette.TextPrimary, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onLoadDemo,
                    border = BorderStroke(1.dp, DjPalette.CardBorder),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("dj_load_demo_${deck.id.name.lowercase()}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = "Load demo club beat to $label",
                        tint = DjPalette.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("Demo Beat", color = DjPalette.TextMuted, fontSize = 12.sp)
                }
            }

            // Interactive Waveform with playhead & hot-cue markers
            DjWaveformView(
                deck = deck,
                accent = accent,
                onSeek = onSeek,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
            )

            // Transport Row: Play/Pause | Cue | Sync | Bass Boost Pro
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onTogglePlay,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (deck.isPlaying) accent else DjPalette.DeckElevated,
                        contentColor = if (deck.isPlaying) Color.Black else accent
                    ),
                    border = BorderStroke(1.2.dp, accent),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier
                        .weight(1.2f)
                        .heightIn(min = 48.dp)
                        .testTag("dj_play_${deck.id.name.lowercase()}")
                ) {
                    Icon(
                        imageVector = if (deck.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (deck.isPlaying) "Pause $label" else "Play $label",
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (deck.isPlaying) "PAUSE" else "PLAY", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = DjPalette.DeckElevated,
                    border = BorderStroke(1.dp, DjPalette.NeonAmber.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .weight(0.85f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onTapCue)
                        .testTag("dj_cue_${deck.id.name.lowercase()}")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("CUE", color = DjPalette.NeonAmber, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = DjPalette.DeckElevated,
                    border = BorderStroke(1.dp, DjPalette.SafeGreen.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .weight(0.95f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onSync)
                        .testTag("dj_sync_${deck.id.name.lowercase()}")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Sync,
                            contentDescription = "Beat Sync $label",
                            tint = DjPalette.SafeGreen,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("SYNC", color = DjPalette.SafeGreen, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                    }
                }
            }

            // Loop 1/2/4/8 & 4 Hot Cues
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(1, 2, 4, 8).forEach { beats ->
                    val activeLoop = deck.loopBeats == beats
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (activeLoop) accent.copy(alpha = 0.3f) else DjPalette.DeckElevated,
                        border = BorderStroke(1.dp, if (activeLoop) accent else DjPalette.CardBorder),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onLoopBeats(beats) }
                            .testTag("dj_loop_${beats}_${deck.id.name.lowercase()}")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "${beats}B",
                                color = if (activeLoop) accent else DjPalette.TextMuted,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for (slot in 0 until 4) {
                    val cueSec = deck.hotCuesSec.getOrNull(slot)
                    val isSet = cueSec != null
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSet) DjPalette.NeonAmber.copy(alpha = 0.25f) else DjPalette.DeckElevated,
                        border = BorderStroke(1.dp, if (isSet) DjPalette.NeonAmber else DjPalette.CardBorder),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .combinedClickable(
                                onClick = { onHotCue(slot) },
                                onLongClick = { onClearHotCue(slot) }
                            )
                            .testTag("dj_hotcue_${slot + 1}_${deck.id.name.lowercase()}")
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(2.dp)
                        ) {
                            Text(
                                text = "HC${slot + 1}",
                                color = if (isSet) DjPalette.NeonAmber else DjPalette.TextMuted,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            )
                            Text(
                                text = cueSec?.let { String.format("%.1fs", it) } ?: "SET",
                                color = if (isSet) DjPalette.TextPrimary else DjPalette.TextMuted.copy(alpha = 0.65f),
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }

            // 4-Band Big Round DJ EQ Knobs + Instant KILL Buttons (-26dB .. +12dB)
            Text(
                text = "4-BAND ISOLATOR EQ  •  DRAG UP/DOWN • DOUBLE-TAP RESET",
                color = DjPalette.TextMuted,
                fontSize = 9.sp,
                letterSpacing = 0.6.sp,
                fontWeight = FontWeight.SemiBold
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                DjEqBand.entries.forEach { band ->
                    val bandState = deck.eq.band(band)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        DjRotaryKnob(
                            label = band.shortLabel,
                            valueNormalized = (bandState.gainDb - DjEqBand.MIN_DB) / (DjEqBand.MAX_DB - DjEqBand.MIN_DB),
                            centerNormalized = (0f - DjEqBand.MIN_DB) / (DjEqBand.MAX_DB - DjEqBand.MIN_DB),
                            displayValue = if (bandState.killed) "KILL"
                            else String.format("%+.0f dB", bandState.gainDb),
                            accent = if (bandState.killed) DjPalette.NeonRed else accent,
                            onValueChange = { norm ->
                                val db = DjEqBand.MIN_DB + norm * (DjEqBand.MAX_DB - DjEqBand.MIN_DB)
                                onEqChange(band, db)
                            },
                            onDoubleTapReset = { onEqChange(band, 0f) },
                            knobSize = 62.dp,
                            testTag = "dj_knob_${band.name.lowercase()}_${deck.id.name.lowercase()}"
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (bandState.killed) DjPalette.NeonRed else DjPalette.DeckElevated,
                            border = BorderStroke(
                                1.dp,
                                if (bandState.killed) DjPalette.NeonRed else DjPalette.CardBorder
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 3.dp)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onEqKill(band) }
                                .testTag("dj_kill_${band.name.lowercase()}_${deck.id.name.lowercase()}")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (bandState.killed) "ON" else "KILL",
                                    color = if (bandState.killed) Color.Black else DjPalette.NeonRed,
                                    fontWeight = FontWeight.Black,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                }
            }

            // Color Filter Knob (LPF <-> HPF) + Gain Knob + Bass Boost Pro
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val filterLabel = when {
                    deck.eq.colorFilter < -0.05f -> "LPF"
                    deck.eq.colorFilter > 0.05f -> "HPF"
                    else -> "FLAT"
                }
                DjRotaryKnob(
                    label = "FILTER",
                    valueNormalized = (deck.eq.colorFilter + 1f) / 2f,
                    centerNormalized = 0.5f,
                    displayValue = filterLabel,
                    accent = DjPalette.NeonAmber,
                    onValueChange = { onFilterChange(it * 2f - 1f) },
                    onDoubleTapReset = { onFilterChange(0f) },
                    knobSize = 62.dp,
                    testTag = "dj_filter_knob_${deck.id.name.lowercase()}"
                )
                DjRotaryKnob(
                    label = "TRIM",
                    valueNormalized = (deck.eq.gainDb + 18f) / 30f,
                    centerNormalized = 18f / 30f,
                    displayValue = String.format("%+.0f dB", deck.eq.gainDb),
                    accent = accent,
                    onValueChange = { onGainChange(-18f + it * 30f) },
                    onDoubleTapReset = { onGainChange(0f) },
                    knobSize = 62.dp,
                    testTag = "dj_gain_knob_${deck.id.name.lowercase()}"
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (deck.eq.bassBoostPro) accent.copy(alpha = 0.25f) else DjPalette.DeckElevated,
                    border = BorderStroke(1.2.dp, if (deck.eq.bassBoostPro) accent else DjPalette.CardBorder),
                    modifier = Modifier
                        .heightIn(min = 56.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onToggleBassBoost)
                        .testTag("dj_bass_boost_pro_${deck.id.name.lowercase()}")
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "BASS PRO",
                            color = if (deck.eq.bassBoostPro) accent else DjPalette.TextPrimary,
                            fontWeight = FontWeight.Black,
                            fontSize = 11.sp
                        )
                        Text(
                            text = if (deck.eq.bassBoostPro) "ACTIVE" else "OFF",
                            color = if (deck.eq.bassBoostPro) DjPalette.SafeGreen else DjPalette.TextMuted,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Channel Fader
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "VOL",
                    color = DjPalette.TextMuted,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    modifier = Modifier.width(34.dp)
                )
                Slider(
                    value = deck.channelFader,
                    onValueChange = onFaderChange,
                    colors = SliderDefaults.colors(
                        thumbColor = accent,
                        activeTrackColor = accent,
                        inactiveTrackColor = DjPalette.KnobTrack
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("dj_fader_${deck.id.name.lowercase()}")
                )
                Text(
                    text = "${(deck.channelFader * 100f).roundToInt()}%",
                    color = DjPalette.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    modifier = Modifier.width(42.dp),
                    textAlign = TextAlign.End
                )
            }
        }
    }
}

@Composable
private fun DjRotaryKnob(
    label: String,
    valueNormalized: Float,
    centerNormalized: Float,
    displayValue: String,
    accent: Color,
    onValueChange: (Float) -> Unit,
    onDoubleTapReset: () -> Unit,
    knobSize: Dp = 64.dp,
    testTag: String
) {
    var currentVal by remember(valueNormalized) { mutableFloatStateOf(valueNormalized.coerceIn(0f, 1f)) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.semantics {
            contentDescription = "$label rotary knob, value $displayValue. Drag vertically to adjust, double tap to reset."
        }
    ) {
        Text(
            text = label,
            color = DjPalette.TextMuted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(knobSize)
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { onDoubleTapReset() })
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        val delta = -dragAmount.y / 145f
                        currentVal = (currentVal + delta).coerceIn(0f, 1f)
                        onValueChange(currentVal)
                    }
                }
                .testTag(testTag)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val pad = 6.dp.toPx()
                val arcSize = Size(size.width - pad * 2, size.height - pad * 2)
                val topLeft = Offset(pad, pad)
                val startAngle = 135f
                val totalSweep = 270f

                // Outer track arc
                drawArc(
                    color = DjPalette.KnobTrack,
                    startAngle = startAngle,
                    sweepAngle = totalSweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
                )

                // Active neon arc from center detent to current value
                val centerAngle = startAngle + centerNormalized * totalSweep
                val valueAngle = startAngle + currentVal * totalSweep
                val arcStart = minOf(centerAngle, valueAngle)
                val arcSweep = abs(valueAngle - centerAngle).coerceAtLeast(1.5f)
                drawArc(
                    color = accent,
                    startAngle = arcStart,
                    sweepAngle = arcSweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
                )

                // Physical DJ knob body
                val radius = (size.minDimension / 2f) - 12.dp.toPx()
                drawCircle(
                    color = DjPalette.KnobBody,
                    radius = radius,
                    center = center
                )
                drawCircle(
                    color = accent.copy(alpha = 0.45f),
                    radius = radius,
                    center = center,
                    style = Stroke(width = 1.5.dp.toPx())
                )

                // Indicator needle dot
                val rad = Math.toRadians(valueAngle.toDouble())
                val needleStart = radius * 0.25f
                val needleEnd = radius * 0.85f
                drawLine(
                    color = accent,
                    start = Offset(
                        center.x + (cos(rad) * needleStart).toFloat(),
                        center.y + (sin(rad) * needleStart).toFloat()
                    ),
                    end = Offset(
                        center.x + (cos(rad) * needleEnd).toFloat(),
                        center.y + (sin(rad) * needleEnd).toFloat()
                    ),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
        Text(
            text = displayValue,
            color = DjPalette.TextPrimary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun DjWaveformView(
    deck: DjDeckUiState,
    accent: Color,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val peaks = deck.waveformPeaks
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0A060D))
            .border(1.dp, DjPalette.CardBorder, RoundedCornerShape(10.dp))
            .pointerInput(deck.isLoaded) {
                if (deck.isLoaded) {
                    detectTapGestures { offset ->
                        onSeek((offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                    }
                }
            }
            .testTag("dj_waveform_${deck.id.name.lowercase()}")
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 6.dp)) {
            val midY = size.height / 2f
            // Subtle beat-grid lines
            val gridSteps = 8
            for (g in 1 until gridSteps) {
                val x = (size.width / gridSteps) * g
                drawLine(
                    color = Color.White.copy(alpha = 0.08f),
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = 1.dp.toPx()
                )
            }

            if (peaks.isEmpty()) {
                drawLine(
                    color = accent.copy(alpha = 0.35f),
                    start = Offset(0f, midY),
                    end = Offset(size.width, midY),
                    strokeWidth = 2.dp.toPx()
                )
            } else {
                val barW = (size.width / peaks.size).coerceAtLeast(2f)
                peaks.forEachIndexed { idx, peak ->
                    val frac = idx.toFloat() / peaks.size
                    val barH = (peak * size.height * 0.88f).coerceAtLeast(3f)
                    val x = frac * size.width
                    val played = frac <= deck.progress
                    drawRoundRect(
                        color = if (played) accent else accent.copy(alpha = 0.3f),
                        topLeft = Offset(x, midY - barH / 2f),
                        size = Size((barW * 0.65f).coerceAtLeast(2f), barH),
                        cornerRadius = CornerRadius(2f, 2f)
                    )
                }
            }

            // Hot cue markers
            if (deck.durationSec > 0f) {
                deck.hotCuesSec.forEach { sec ->
                    if (sec != null) {
                        val x = ((sec / deck.durationSec).coerceIn(0f, 1f)) * size.width
                        drawLine(
                            color = DjPalette.NeonAmber,
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = 2.dp.toPx()
                        )
                    }
                }
            }

            // Playhead cursor
            val playX = deck.progress.coerceIn(0f, 1f) * size.width
            drawLine(
                color = Color.White,
                start = Offset(playX, 0f),
                end = Offset(playX, size.height),
                strokeWidth = 2.5.dp.toPx()
            )
        }
    }
}

@Composable
private fun DjCrossfaderCenterStrip(
    state: DjMixerUiState,
    onCrossfaderChange: (Float) -> Unit
) {
    val (gA, gB) = DJEqualiser.equalPowerCrossfadeGains(state.crossfader)
    val phaseOffset = state.deckB.phaseOffset

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = DjPalette.DeckElevated,
        border = BorderStroke(
            1.2.dp,
            Brush.horizontalGradient(listOf(DjPalette.NeonRed, DjPalette.NeonOrange))
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = String.format("A  %.1f BPM", state.deckA.effectiveBpm),
                    color = DjPalette.NeonRed,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
                Text(
                    text = "EQUAL-POWER CROSSFADER",
                    color = DjPalette.TextPrimary,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 10.sp,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = String.format("%.1f BPM  B", state.deckB.effectiveBpm),
                    color = DjPalette.NeonOrange,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }

            // Phase Alignment Meter
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color(0xFF0A060D))
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val midX = size.width / 2f
                    drawLine(
                        color = DjPalette.SafeGreen.copy(alpha = 0.85f),
                        start = Offset(midX, 0f),
                        end = Offset(midX, size.height),
                        strokeWidth = 2.dp.toPx()
                    )
                    val dotX = midX + (phaseOffset.coerceIn(-0.5f, 0.5f) * size.width)
                    drawCircle(
                        color = if (abs(phaseOffset) < 0.08f) DjPalette.SafeGreen else DjPalette.NeonAmber,
                        radius = 4.5.dp.toPx(),
                        center = Offset(dotX, size.height / 2f)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("A", color = DjPalette.NeonRed, fontWeight = FontWeight.Black, fontSize = 15.sp)
                Slider(
                    value = state.crossfader,
                    onValueChange = onCrossfaderChange,
                    colors = SliderDefaults.colors(
                        thumbColor = DjPalette.NeonAmber,
                        activeTrackColor = DjPalette.NeonRed,
                        inactiveTrackColor = DjPalette.NeonOrange
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("dj_crossfader_slider")
                )
                Text("B", color = DjPalette.NeonOrange, fontWeight = FontWeight.Black, fontSize = 15.sp)
            }

            val powerSum = gA * gA + gB * gB
            Text(
                text = String.format(
                    "Mix Power: %.2f (Zero Dip)  •  A: %d%%  |  B: %d%%  •  Phase: %+.2f",
                    powerSum,
                    (gA * 100f).roundToInt(),
                    (gB * 100f).roundToInt(),
                    phaseOffset
                ),
                color = DjPalette.TextMuted,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun DjMasterBusCard(
    state: DjMixerUiState,
    onMasterVolumeChange: (Float) -> Unit,
    onMonoToggle: (Boolean) -> Unit,
    onAdaptiveToggle: (Boolean) -> Unit,
    onCompareChange: (Boolean) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = DjPalette.DeckSurface,
        border = BorderStroke(1.2.dp, DjPalette.CardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = "Master output bus",
                        tint = DjPalette.NeonOrange,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "MASTER OUTPUT & LIMITER",
                        color = DjPalette.TextPrimary,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 12.sp,
                        letterSpacing = 0.6.sp
                    )
                }
                if (state.autoProtectTrimDb < -0.1f) {
                    StatusPill(
                        label = String.format("Auto %.0f dB Protect", state.autoProtectTrimDb),
                        accent = DjPalette.NeonRed
                    )
                } else {
                    StatusPill(
                        label = "Brick-Wall Safe",
                        accent = DjPalette.SafeGreen
                    )
                }
            }

            // Master Volume Slider
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Slider(
                    value = state.masterVolume,
                    onValueChange = onMasterVolumeChange,
                    colors = SliderDefaults.colors(
                        thumbColor = if (state.earGuardWarningActive) DjPalette.NeonRed else DjPalette.NeonOrange,
                        activeTrackColor = if (state.earGuardWarningActive) DjPalette.NeonRed else DjPalette.NeonOrange,
                        inactiveTrackColor = DjPalette.KnobTrack
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("dj_master_volume_slider")
                )
                Text(
                    text = "${(state.masterVolume * 100f).roundToInt()}%",
                    color = if (state.earGuardWarningActive) DjPalette.NeonRed else DjPalette.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    modifier = Modifier.width(46.dp),
                    textAlign = TextAlign.End
                )
            }

            // Live Peak + Limiter Gain Reduction Meter
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("PEAK METER", color = DjPalette.TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = String.format("LIMITER GR: -%.1f dB", state.limiterReductionDb),
                        color = if (state.limiterReductionDb > 0.5f) DjPalette.NeonAmber else DjPalette.SafeGreen,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(12.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF0A060D))
                ) {
                    val peakFrac = state.peakLevel.coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(peakFrac)
                            .height(12.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(DjPalette.SafeGreen, DjPalette.NeonAmber, DjPalette.NeonRed)
                                )
                            )
                    )
                }
            }

            // Mono/Stereo + Adaptive Loudness + Hold-to-Compare Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (state.monoOutput) DjPalette.NeonOrange.copy(alpha = 0.25f) else DjPalette.DeckElevated,
                    border = BorderStroke(1.dp, if (state.monoOutput) DjPalette.NeonOrange else DjPalette.CardBorder),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onMonoToggle(!state.monoOutput) }
                        .testTag("dj_mono_stereo_toggle")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = if (state.monoOutput) "MONO HALL" else "STEREO",
                            color = if (state.monoOutput) DjPalette.NeonOrange else DjPalette.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (state.adaptiveLoudness) DjPalette.SafeGreen.copy(alpha = 0.2f) else DjPalette.DeckElevated,
                    border = BorderStroke(1.dp, if (state.adaptiveLoudness) DjPalette.SafeGreen else DjPalette.CardBorder),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onAdaptiveToggle(!state.adaptiveLoudness) }
                        .testTag("dj_adaptive_loudness_toggle")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = if (state.adaptiveLoudness) "LOUDNESS ON" else "LOUDNESS OFF",
                            color = if (state.adaptiveLoudness) DjPalette.SafeGreen else DjPalette.TextMuted,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp
                        )
                    }
                }
            }

            // Hold to Compare: Original vs MGarmac-o Sound
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (state.compareOriginalBypass) DjPalette.NeonAmber.copy(alpha = 0.3f) else DjPalette.DeckElevated,
                border = BorderStroke(
                    1.2.dp,
                    if (state.compareOriginalBypass) DjPalette.NeonAmber else DjPalette.NeonRed.copy(alpha = 0.7f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onPress = {
                                onCompareChange(true)
                                tryAwaitRelease()
                                onCompareChange(false)
                            }
                        )
                    }
                    .testTag("dj_hold_to_compare_button")
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp)) {
                    Text(
                        text = if (state.compareOriginalBypass) "HEARING: ORIGINAL RAW SOUND (Release to restore)"
                        else "HOLD TO COMPARE: Original vs MGarmac-o DJ DSP",
                        color = if (state.compareOriginalBypass) DjPalette.NeonAmber else DjPalette.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusPill(label: String, accent: Color) {
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.6f))
    ) {
        Text(
            text = label,
            color = accent,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

/**
 * Smart Device Detection + Saved Per-Device Profile + Voice Booster (NON-DJ Modes Only).
 */
@Composable
fun MGarmacDeviceAndVoicePanel(
    onOpenDjConsole: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val deviceState by AudioDeviceManager.state.collectAsStateWithLifecycle()
    val voiceState by VoiceBooster.state.collectAsStateWithLifecycle()
    val unifiedStatus by MGarmacSoundEngine.status.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (unifiedStatus.earGuardWarning) {
            EarGuardWarningBanner(volumePercent = unifiedStatus.earGuardVolumePercent)
        }

        // Active Detected Audio Device Card
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFF141B2D),
            border = BorderStroke(1.dp, Color(0xFF38BDF8).copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .align(Alignment.CenterHorizontally)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF38BDF8).copy(alpha = 0.16f),
                        modifier = Modifier.size(48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = categoryIcon(deviceState.category),
                                contentDescription = deviceState.category.modeLabel,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = deviceState.deviceName,
                            color = Color(0xFFF1F5F9),
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                        Text(
                            text = deviceState.category.modeLabel,
                            color = Color(0xFF38BDF8),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp
                        )
                        Text(
                            text = deviceState.category.tuningSummary,
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp
                        )
                    }
                }

                // Mark as DJ Speaker switch for custom AUX/PA boxes
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Save as DJ / PartyBox Speaker",
                            color = Color(0xFFF1F5F9),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        )
                        Text(
                            text = "Auto-launch Flat Pro DJ Mode whenever this device connects",
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = deviceState.isDjModeAutoActive,
                        onCheckedChange = { AudioDeviceManager.markCurrentDeviceAsDjSpeaker(context, it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = DjPalette.NeonRed),
                        modifier = Modifier.testTag("device_mark_dj_switch")
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            val profile = SavedDeviceProfile(
                                deviceKey = deviceState.deviceKey,
                                displayName = deviceState.deviceName,
                                category = deviceState.category,
                                voiceBoostPercent = voiceState.boostPercent,
                                savedMonoMode = DJMixer2Deck.uiState.value.monoOutput
                            )
                            AudioDeviceManager.saveProfile(context, profile)
                            Toast.makeText(context, "Saved tuning profile for ${deviceState.deviceName}", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("device_save_profile_button")
                    ) {
                        Icon(Icons.Rounded.Shield, contentDescription = "Save profile", modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Save Profile", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onOpenDjConsole,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("device_open_dj_console_button")
                    ) {
                        Icon(Icons.Rounded.Equalizer, contentDescription = "Open DJ Console", modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Open DJ Console", fontSize = 12.sp)
                    }
                }
            }
        }

        // Voice Booster Card (Auto-OFF in DJ Mode)
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFF141B2D),
            border = BorderStroke(
                1.dp,
                if (voiceState.bypassedByDjMode) DjPalette.NeonRed.copy(alpha = 0.5f)
                else Color(0xFF22E58B).copy(alpha = 0.45f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .align(Alignment.CenterHorizontally)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.RecordVoiceOver,
                            contentDescription = "Voice Booster",
                            tint = if (voiceState.bypassedByDjMode) Color(0xFF94A3B8) else Color(0xFF22E58B),
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = "Voice Booster (Precious Clear)",
                            color = Color(0xFFF1F5F9),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    }
                    StatusPill(
                        label = if (voiceState.bypassedByDjMode) "AUTO OFF (DJ)" else "${voiceState.boostPercent}%",
                        accent = if (voiceState.bypassedByDjMode) DjPalette.NeonRed else Color(0xFF22E58B)
                    )
                }

                Text(
                    text = if (voiceState.bypassedByDjMode) {
                        "Automatically disabled during DJ Mode so PartyBox/PA speakers receive raw uncolored output."
                    } else {
                        "Real-time on-device vocal isolation (Mid/Side center extraction + 165Hz–4.2kHz band path + soft noise gate). Boosts dialogue without hiss or scattering."
                    },
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )

                Slider(
                    value = if (voiceState.bypassedByDjMode) 0f else voiceState.boostPercent / 100f,
                    onValueChange = { frac ->
                        VoiceBooster.setBoostPercent((frac * 100f).roundToInt(), context)
                        MGarmacSoundEngine.refreshUnifiedStatus(context)
                    },
                    enabled = !voiceState.bypassedByDjMode,
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFF22E58B),
                        activeTrackColor = Color(0xFF22E58B)
                    ),
                    modifier = Modifier.testTag("voice_booster_slider")
                )
            }
        }

        // Smart Device Profiles Reference Matrix
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFF141B2D),
            border = BorderStroke(1.dp, Color(0xFF334155)),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .align(Alignment.CenterHorizontally)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Smart Auto-Tuning Device Profiles",
                    color = Color(0xFFF1F5F9),
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                MGarmacDeviceCategory.entries.filter { it != MGarmacDeviceCategory.PHONE_SPEAKER }.forEach { cat ->
                    val isCurrent = deviceState.category == cat
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isCurrent) Color(0xFF38BDF8).copy(alpha = 0.14f) else Color.Transparent)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = categoryIcon(cat),
                            contentDescription = cat.modeLabel,
                            tint = if (cat.isDjCapable) DjPalette.NeonOrange else if (isCurrent) Color(0xFF38BDF8) else Color(0xFF64748B),
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = cat.modeLabel,
                                color = if (isCurrent) Color(0xFFF1F5F9) else Color(0xFFCBD5E1),
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 12.sp
                            )
                            Text(
                                text = cat.tuningSummary,
                                color = Color(0xFF94A3B8),
                                fontSize = 10.sp
                            )
                        }
                        if (isCurrent) {
                            StatusPill("ACTIVE", if (cat.isDjCapable) DjPalette.NeonRed else Color(0xFF38BDF8))
                        }
                    }
                }
            }
        }
    }
}

private fun categoryIcon(cat: MGarmacDeviceCategory) = when (cat) {
    MGarmacDeviceCategory.EARPHONE_WIRED,
    MGarmacDeviceCategory.HEADPHONE,
    MGarmacDeviceCategory.TWS_EARBUDS -> Icons.Rounded.Headphones
    MGarmacDeviceCategory.BLUETOOTH_SPEAKER -> Icons.Rounded.BluetoothAudio
    MGarmacDeviceCategory.DJ_SPEAKER -> Icons.Rounded.Speaker
    MGarmacDeviceCategory.TV_CINEMA -> Icons.Rounded.Tv
    MGarmacDeviceCategory.CAR_AUDIO -> Icons.Rounded.DirectionsCar
    MGarmacDeviceCategory.PHONE_SPEAKER -> Icons.AutoMirrored.Rounded.VolumeUp
}
