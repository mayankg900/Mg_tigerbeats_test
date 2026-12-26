package com.example.cinema

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

private data class BokehFlake(
    val xFrac: Float,
    val yOffset: Float,
    val radiusDp: Float,
    val speedMult: Float,
    val swayAmp: Float,
    val phase: Float,
    val alpha: Float,
    val isForegroundBokeh: Boolean
)

/**
 * Super-Modern Liquid Glass Cinema Hub:
 * - Upper Stage: Full-bleed edge-to-edge Night Cybercity skyline + bokeh snowfall + floating top bar + Liquid Glass Action Dock
 * - Lower Stage: Deep Gemini Black + Luminous Sapphire/Royal Blue Aurora Floor with a 2x2 Sculptural Studio Control Grid,
 *   Continue Watching glass shelf, and sculpted TigerBeats Video Vault.
 */
@Composable
fun CinemaHubScreen(
    state: CinemaUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onPickVideo: () -> Unit,
    onBrowseFiles: () -> Unit,
    onOpenUrlStream: () -> Unit,
    onOpenArmacoEq: () -> Unit,
    onCycleAspect: () -> Unit,
    onPlayItem: (CinemaVideoItem) -> Unit,
    onRemoveRecent: (CinemaVideoItem) -> Unit,
    onOpenWebTheater: (() -> Unit)? = null
) {
    val colors = LocalCinemaColors.current
    val geminiBlackBlueBackdrop = Brush.verticalGradient(
        0.0f to Color(0xFF040711),
        0.44f to Color(0xFF050B1A),
        0.72f to Color(0xFF081633),
        0.90f to Color(0xFF0C224F),
        1.0f to Color(0xFF061129)
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(geminiBlackBlueBackdrop)
    ) {
        // 1. UPPER STAGE (PRESERVED): FULL-BLEED NIGHT CYBERCITY + BOKEH SNOWFALL
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(430.dp)
                .align(Alignment.TopCenter)
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_cinema_cybercity_snow_1797274718993),
                contentDescription = "Photorealistic futuristic cybercity at night with snowfall",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0xB803060E),
                            0.55f to Color(0x5203060E),
                            1.0f to Color.Transparent
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.42f to Color(0x36050A18),
                            0.74f to Color(0xCC050C1D),
                            0.94f to Color(0xF5060E21),
                            1.0f to Color(0xFF060E21)
                        )
                    )
            )
            AtmosphericBokehSnowfall(
                particleCount = 34,
                accentColor = colors.accent,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 2. LOWER STAGE AMBIENT CANVAS: GEMINI BLACK + LUMINOUS SAPPHIRE / ELECTRIC BLUE AURORA MESH
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Primary Gemini sapphire-royal blue rise from bottom center
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF2563EB).copy(alpha = 0.36f),
                        Color(0xFF1D4ED8).copy(alpha = 0.18f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.50f, size.height * 0.90f),
                    radius = size.width * 0.96f
                ),
                radius = size.width * 0.96f,
                center = Offset(size.width * 0.50f, size.height * 0.90f)
            )
            // Ice-cyan electric bloom on lower-left
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF38BDF8).copy(alpha = 0.24f),
                        Color(0xFF0284C7).copy(alpha = 0.10f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.10f, size.height * 0.72f),
                    radius = size.width * 0.72f
                ),
                radius = size.width * 0.72f,
                center = Offset(size.width * 0.10f, size.height * 0.72f)
            )
            // Deep cobalt-violet Gemini shimmer on mid-right
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF4F46E5).copy(alpha = 0.22f),
                        Color(0xFF1E3A8A).copy(alpha = 0.11f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.92f, size.height * 0.64f),
                    radius = size.width * 0.70f
                ),
                radius = size.width * 0.70f,
                center = Offset(size.width * 0.92f, size.height * 0.64f)
            )
        }

        // 3. FOREGROUND LIQUID GLASS SCROLL CONTENT
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .widthIn(max = 840.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Floating Top Liquid Nav Bar
            item(key = "header") {
                FloatingLiquidTopBar(
                    onBack = onBack,
                    onOpenArmacoEq = onOpenArmacoEq,
                    onRefresh = onRefresh
                )
            }

            // Upper Open-Air Skyline + Liquid Action Dock
            item(key = "hero_stage") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 86.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LiquidGlassContainer(
                            shape = RoundedCornerShape(999.dp),
                            fillBrush = Brush.horizontalGradient(
                                listOf(Color(0x9E081020), Color(0x7A0C182D))
                            ),
                            modifier = Modifier.testTag("cinema_cybercity_badge")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(colors.accent)
                                )
                                Text(
                                    text = "CYBERCITY NIGHT · LIQUID 3D",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFEAF6FF)
                                )
                            }
                        }

                        Text(
                            text = "Liquid Cinema",
                            style = MaterialTheme.typography.displaySmall,
                            color = Color.White
                        )
                        Text(
                            text = "4K Hardware Decoder · MX Gestures · MGarmac-o 3D",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFC8DAEE),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    LiquidGlassActionDock(
                        onPickVideo = onPickVideo,
                        onBrowseFiles = onBrowseFiles,
                        onOpenUrlStream = onOpenUrlStream
                    )
                }
            }

            // Luminous Sapphire Specular Horizon Hairline separating Upper Skyline from Lower Command Floor
            item(key = "horizon_divider") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp)
                        .height(1.dp)
                        .background(
                            Brush.horizontalGradient(
                                0.0f to Color.Transparent,
                                0.25f to Color(0x5538BDF8),
                                0.50f to Color(0x9993C5FD),
                                0.75f to Color(0x553B82F6),
                                1.0f to Color.Transparent
                            )
                        )
                )
            }

            // Continue Watching Carousel (promoted to top of lower floor when videos exist!)
            if (state.recentVideos.isNotEmpty()) {
                item(key = "continue_header") {
                    LiquidSectionHeader(
                        title = "Continue Watching",
                        pillText = "${state.recentVideos.size} RESUME"
                    )
                }
                item(key = "continue_row") {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(end = 4.dp)
                    ) {
                        items(state.recentVideos, key = { "recent_${it.uri}" }) { item ->
                            LiquidContinueCard(
                                item = item,
                                onClick = { onPlayItem(item) },
                                onRemove = { onRemoveRecent(item) }
                            )
                        }
                    }
                }
            }

            // TOP-TIER BOTTOM DESIGN: Sculptural 2x2 Gemini Black+Blue Studio Control Grid
            item(key = "studio_controls_header") {
                LiquidSectionHeader(
                    title = "Cinema Control Deck",
                    pillText = "PRO ENGINE"
                )
            }
            item(key = "studio_controls_grid") {
                CinemaStudioControlGrid(
                    state = state,
                    onOpenArmacoEq = onOpenArmacoEq,
                    onOpenUrlStream = onOpenUrlStream,
                    onCycleAspect = onCycleAspect,
                    onPickVideo = onPickVideo
                )
            }

            if (onOpenWebTheater != null) {
                item(key = "web_theater_banner") {
                    LiquidGlassContainer(
                        shape = RoundedCornerShape(22.dp),
                        fillBrush = Brush.horizontalGradient(
                            listOf(Color(0xC20D2448), Color(0xC4161E3A), Color(0xC2091A38))
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(22.dp))
                            .clickable(onClick = onOpenWebTheater)
                            .testTag("cinema_hub_web_theater_banner")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF0EA5E9).copy(alpha = 0.22f))
                                    .border(1.dp, Color(0xFF38BDF8).copy(alpha = 0.55f), RoundedCornerShape(14.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Movie,
                                    contentDescription = "YouTube Transparent Web Theater",
                                    tint = Color(0xFF7DD3FC),
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Universal Web Theater & Sniffer",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Text(
                                    text = "Auto-fetch video from any site, HLS (.m3u8), MP4 & YouTube",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFA8CCF0),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xFF38BDF8).copy(alpha = 0.20f))
                                    .border(0.8.dp, Color(0xFF7DD3FC).copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                            ) {
                                Text(
                                    text = "OPEN",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFE0F2FE),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Live Network Turbo & Anti-Buffer Pill
            item(key = "network_boost_banner") {
                val ctx = LocalContext.current
                val netSnap by CinemaNetworkBooster.snapshot.collectAsState()
                val nextMode = remember(netSnap.mode) {
                    val all = NetworkBoostMode.entries
                    all[(netSnap.mode.ordinal + 1) % all.size]
                }
                LiquidGlassContainer(
                    shape = RoundedCornerShape(20.dp),
                    fillBrush = Brush.horizontalGradient(
                        listOf(Color(0xB806201D), Color(0xB80A182D))
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .clickable { CinemaPlayerController.applyNetworkBoostMode(ctx, nextMode) }
                        .testTag("cinema_hub_network_boost_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF10B981).copy(alpha = 0.2f))
                                .border(1.dp, Color(0xFF34D399).copy(alpha = 0.5f), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Speed,
                                contentDescription = "Streaming Network Boost",
                                tint = Color(0xFF34D399),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Stream Boost: ${netSnap.mode.label}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = buildString {
                                    append(netSnap.linkLabel)
                                    netSnap.lastLatencyMs?.let { append(" · ${it} ms") }
                                    append(" · HTTP/2 & DNS Cache · tap to cycle")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFA7F3D0),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0xFF10B981).copy(alpha = 0.22f))
                                .border(0.8.dp, Color(0xFF34D399).copy(alpha = 0.5f), RoundedCornerShape(999.dp))
                        ) {
                            Text(
                                text = netSnap.mode.shortBadge,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Black,
                                color = Color(0xFFD1FAE5),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            // TigerBeats Video Vault (Downloaded MP4s or Refined Liquid Glass Vault Stage)
            item(key = "downloads_header") {
                LiquidSectionHeader(
                    title = "TigerBeats Video Vault",
                    pillText = if (state.downloadedVideos.isEmpty()) "AUTO-SYNC" else "${state.downloadedVideos.size} VIDEOS"
                )
            }

            if (state.downloadedVideos.isEmpty()) {
                item(key = "vault_empty_stage") {
                    GeminiLiquidVaultCard(onBrowseFiles = onBrowseFiles)
                }
            } else {
                items(state.downloadedVideos, key = { "dl_${it.uri}" }) { item ->
                    LiquidDownloadRow(
                        item = item,
                        onClick = { onPlayItem(item) }
                    )
                }
            }

            // Minimal Ambient Footer Pill over the Glowing Sapphire Horizon
            item(key = "footer_specs") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 14.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    LiquidGlassContainer(
                        shape = RoundedCornerShape(999.dp),
                        fillBrush = Brush.horizontalGradient(
                            listOf(Color(0x660B1730), Color(0x8810244A), Color(0x660B1730))
                        )
                    ) {
                        Text(
                            text = "MEDIA3 HW · MX GESTURES · +200% BOOST · PIP",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF93C5FD),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * VisionOS-inspired Liquid Glass Surface with translucent sapphire-obsidian fill and pearlescent top rim.
 */
@Composable
private fun LiquidGlassContainer(
    shape: Shape,
    modifier: Modifier = Modifier,
    fillBrush: Brush? = null,
    elevation: Dp = 0.dp,
    content: @Composable () -> Unit
) {
    val colors = LocalCinemaColors.current
    val resolvedFill = fillBrush ?: Brush.verticalGradient(
        listOf(Color(0x9E12203E), Color(0xBF091225))
    )
    val specularRim = Brush.verticalGradient(
        0.0f to colors.glassTopHighlight,
        0.35f to colors.glassBorder,
        1.0f to colors.glassBottomEdge
    )

    Box(
        modifier = modifier
            .then(if (elevation > 0.dp) Modifier.shadow(elevation, shape, clip = false) else Modifier)
            .clip(shape)
            .background(resolvedFill)
            .border(width = 1.dp, brush = specularRim, shape = shape)
    ) {
        content()
    }
}

@Composable
private fun CinemaStudioControlGrid(
    state: CinemaUiState,
    onOpenArmacoEq: () -> Unit,
    onOpenUrlStream: () -> Unit,
    onCycleAspect: () -> Unit,
    onPickVideo: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            GeminiControlTile(
                icon = Icons.Rounded.Equalizer,
                title = "MGarmac-o 3D",
                subtitle = "Spatial EQ",
                badge = "LIVE",
                glowColor = Color(0xFF38BDF8),
                testTag = "cinema_grid_armaco_tile",
                modifier = Modifier.weight(1f),
                onClick = onOpenArmacoEq
            )
            GeminiControlTile(
                icon = Icons.Rounded.Link,
                title = "4K Stream",
                subtitle = "HLS · YouTube",
                badge = "URL",
                glowColor = Color(0xFF60A5FA),
                testTag = "cinema_grid_stream_tile",
                modifier = Modifier.weight(1f),
                onClick = onOpenUrlStream
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            GeminiControlTile(
                icon = Icons.Rounded.AspectRatio,
                title = "Aspect Ratio",
                subtitle = state.aspectMode.label,
                badge = state.aspectMode.shortLabel,
                glowColor = Color(0xFF818CF8),
                testTag = "cinema_grid_aspect_tile",
                modifier = Modifier.weight(1f),
                onClick = onCycleAspect
            )
            GeminiControlTile(
                icon = Icons.Rounded.Subtitles,
                title = "Subtitles & Boost",
                subtitle = "SRT ${(state.subtitleScale * 100).toInt()}% · ${String.format(Locale.US, "%.2gx", state.playbackSpeed)}",
                badge = "PRO",
                glowColor = Color(0xFF22D3EE),
                testTag = "cinema_grid_subtitles_tile",
                modifier = Modifier.weight(1f),
                onClick = onPickVideo
            )
        }
    }
}

@Composable
private fun GeminiControlTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badge: String,
    glowColor: Color,
    testTag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalCinemaColors.current
    LiquidGlassContainer(
        shape = RoundedCornerShape(22.dp),
        fillBrush = Brush.linearGradient(
            colors = listOf(
                Color(0xA811203E),
                Color(0xC4081226)
            )
        ),
        modifier = modifier
            .height(106.dp)
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Subtle luminous Gemini corner aura inside each glass tile
            Box(
                modifier = Modifier
                    .size(92.dp)
                    .align(Alignment.TopEnd)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(glowColor.copy(alpha = 0.24f), Color.Transparent)
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(glowColor.copy(alpha = 0.18f))
                            .border(0.8.dp, glowColor.copy(alpha = 0.45f), RoundedCornerShape(11.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = title,
                            tint = Color(0xFFF2F9FF),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(glowColor.copy(alpha = 0.16f))
                            .border(0.75.dp, glowColor.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFDFF4FF),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.5.dp)
                        )
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF9EC2EB),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun GeminiLiquidVaultCard(
    onBrowseFiles: () -> Unit
) {
    val colors = LocalCinemaColors.current
    LiquidGlassContainer(
        shape = RoundedCornerShape(24.dp),
        fillBrush = Brush.verticalGradient(
            listOf(Color(0x9E122244), Color(0xC9081228))
        ),
        elevation = 10.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onBrowseFiles)
            .testTag("cinema_empty_browse_card")
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // Soft Gemini sapphire glow halo inside the vault card
            Box(
                modifier = Modifier
                    .size(180.dp)
                    .align(Alignment.CenterStart)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(Color(0xFF3B82F6).copy(alpha = 0.22f), Color.Transparent)
                        )
                    )
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF2563EB).copy(alpha = 0.48f), Color(0xFF38BDF8).copy(alpha = 0.26f))
                            )
                        )
                        .border(1.dp, Color(0x70BAE6FD), RoundedCornerShape(17.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VideoLibrary,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(25.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Your Cinema Vault Is Ready",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.title
                    )
                    Text(
                        text = "MP4s saved from YouTube & Converter sync here automatically. Tap to browse folders.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFA9C4E4)
                    )
                }
            }
        }
    }
}

@Composable
private fun FloatingLiquidTopBar(
    onBack: () -> Unit,
    onOpenArmacoEq: () -> Unit,
    onRefresh: () -> Unit
) {
    val colors = LocalCinemaColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        LiquidGlassCircleButton(
            icon = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back",
            iconTint = Color.White,
            testTag = "cinema_hub_back_button",
            onClick = onBack
        )

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LiquidGlassContainer(
                shape = RoundedCornerShape(999.dp),
                fillBrush = Brush.horizontalGradient(
                    listOf(Color(0xA60E182C), Color(0x8A08101E))
                ),
                modifier = Modifier
                    .height(48.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onOpenArmacoEq)
                    .testTag("cinema_hub_armaco_button")
            ) {
                Row(
                    modifier = Modifier
                        .height(48.dp)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Equalizer,
                        contentDescription = "Open MGarmac-o System Equalizer",
                        tint = colors.secondaryAccent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "MGarmac-o EQ",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color(0xFFF2F7FF)
                    )
                }
            }

            LiquidGlassCircleButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "Refresh video library",
                iconTint = Color(0xFFEAF2FF),
                testTag = "cinema_hub_refresh_button",
                onClick = onRefresh
            )
        }
    }
}

@Composable
private fun LiquidGlassCircleButton(
    icon: ImageVector,
    contentDescription: String,
    iconTint: Color,
    testTag: String,
    onClick: () -> Unit
) {
    LiquidGlassContainer(
        shape = CircleShape,
        fillBrush = Brush.verticalGradient(
            listOf(Color(0xA8162238), Color(0x9E080E1C))
        )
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
                tint = iconTint,
                modifier = Modifier.size(21.dp)
            )
        }
    }
}

@Composable
private fun LiquidGlassActionDock(
    onPickVideo: () -> Unit,
    onBrowseFiles: () -> Unit,
    onOpenUrlStream: () -> Unit
) {
    val colors = LocalCinemaColors.current
    LiquidGlassContainer(
        shape = RoundedCornerShape(26.dp),
        fillBrush = Brush.verticalGradient(
            listOf(Color(0xB8141E33), Color(0xD9080D1A))
        ),
        elevation = 16.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cinema_liquid_action_dock")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                colors.accent,
                                colors.accent.copy(alpha = 0.86f),
                                colors.secondaryAccent.copy(alpha = 0.90f)
                            )
                        )
                    )
                    .border(
                        width = 1.dp,
                        brush = Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.55f), Color.Transparent)
                        ),
                        shape = RoundedCornerShape(18.dp)
                    )
                    .clickable(onClick = onPickVideo)
                    .testTag("cinema_pick_video_button"),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Text(
                        text = "Open Video from Gallery",
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DockSecondaryTile(
                    icon = Icons.Rounded.FolderOpen,
                    title = "Browse Files",
                    subtitle = "Storage & SD",
                    testTag = "cinema_browse_files_button",
                    modifier = Modifier.weight(1f),
                    onClick = onBrowseFiles
                )
                DockSecondaryTile(
                    icon = Icons.Rounded.Link,
                    title = "Stream URL",
                    subtitle = "HLS · DASH · YT",
                    testTag = "cinema_stream_url_button",
                    modifier = Modifier.weight(1f),
                    onClick = onOpenUrlStream
                )
            }
        }
    }
}

@Composable
private fun DockSecondaryTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    testTag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalCinemaColors.current
    LiquidGlassContainer(
        shape = RoundedCornerShape(18.dp),
        fillBrush = Brush.verticalGradient(
            listOf(Color(0x52212E48), Color(0x780D1424))
        ),
        modifier = modifier
            .height(62.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(Color.White.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = Color(0xFFF0F6FF),
                    modifier = Modifier.size(19.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.subtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun LiquidSectionHeader(title: String, pillText: String) {
    val colors = LocalCinemaColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = colors.title
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xFF2563EB).copy(alpha = 0.22f))
                .border(0.75.dp, Color(0xFF60A5FA).copy(alpha = 0.40f), RoundedCornerShape(999.dp))
        ) {
            Text(
                text = pillText,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFBFDBFE),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.5.dp)
            )
        }
    }
}

@Composable
private fun LiquidContinueCard(
    item: CinemaVideoItem,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    val colors = LocalCinemaColors.current
    LiquidGlassContainer(
        shape = RoundedCornerShape(22.dp),
        fillBrush = Brush.verticalGradient(
            listOf(Color(0xAA132447), Color(0xD4081228))
        ),
        modifier = Modifier
            .width(244.dp)
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .testTag("cinema_recent_card_${item.title.take(16)}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF2563EB), Color(0xFF38BDF8))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Resume ${item.title}",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    GlassMetaBadge(
                        text = item.resolutionLabel.ifBlank { item.sourceTag }
                    )
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Remove from history",
                            tint = colors.subtitle,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.height(38.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))

            val posText = CinemaMath.formatTimecode(item.positionMs)
            val durText = if (item.durationMs > 0L) CinemaMath.formatTimecode(item.durationMs) else "--:--"
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Resume $posText",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF60A5FA)
                )
                Text(
                    text = durText,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.subtitle
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { item.progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = Color(0xFF38BDF8),
                trackColor = Color.White.copy(alpha = 0.14f)
            )
        }
    }
}

@Composable
private fun LiquidDownloadRow(
    item: CinemaVideoItem,
    onClick: () -> Unit
) {
    val colors = LocalCinemaColors.current
    LiquidGlassContainer(
        shape = RoundedCornerShape(20.dp),
        fillBrush = Brush.horizontalGradient(
            listOf(Color(0xA6122346), Color(0xCC09132A))
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .testTag("cinema_download_row")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF2563EB).copy(alpha = 0.42f), Color(0xFF38BDF8).copy(alpha = 0.22f))
                        )
                    )
                    .border(1.dp, Color(0x55BAE6FD), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Movie,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(23.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val sizeLabel = CinemaMath.formatFileSize(item.sizeBytes)
                    if (item.resolutionLabel.isNotBlank()) {
                        GlassMetaBadge(text = item.resolutionLabel)
                    }
                    if (sizeLabel.isNotBlank()) {
                        Text(
                            text = sizeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.subtitle
                        )
                    }
                    if (item.durationMs > 0L) {
                        Text(
                            text = CinemaMath.formatTimecode(item.durationMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.subtitle
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF2563EB).copy(alpha = 0.28f))
                    .border(1.dp, Color(0x6693C5FD), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "Play ${item.title}",
                    tint = Color.White,
                    modifier = Modifier.size(21.dp)
                )
            }
        }
    }
}

@Composable
private fun GlassMetaBadge(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF38BDF8).copy(alpha = 0.16f))
            .border(0.75.dp, Color(0xFF7DD3FC).copy(alpha = 0.34f), RoundedCornerShape(8.dp))
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFFE6F6FF),
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun AtmosphericBokehSnowfall(
    particleCount: Int,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val flakes = remember(particleCount) {
        List(particleCount) { idx ->
            val fg = idx % 5 == 0
            BokehFlake(
                xFrac = ((idx * 37 + 13) % 100) / 100f,
                yOffset = ((idx * 67 + 29) % 100) / 100f,
                radiusDp = if (fg) 3.4f + (idx % 3) * 1.1f else 0.9f + (idx % 3) * 0.45f,
                speedMult = if (fg) 1.25f else 0.55f + (idx % 3) * 0.22f,
                swayAmp = if (fg) 16f else 7f + (idx % 4) * 2.5f,
                phase = idx * 0.92f,
                alpha = if (fg) 0.24f else 0.45f + (idx % 4) * 0.10f,
                isForegroundBokeh = fg
            )
        }
    }

    val transition = rememberInfiniteTransition(label = "liquid_cybercity_snow")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "bokeh_snow_progress"
    )

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        flakes.forEachIndexed { idx, f ->
            val yFrac = (f.yOffset + progress * f.speedMult) % 1f
            val edgeFade = (1f - ((yFrac - 0.72f).coerceAtLeast(0f) / 0.28f)).coerceIn(0f, 1f)
            if (edgeFade <= 0.02f) return@forEachIndexed
            val sway = sin(progress * 2.0 * PI + f.phase).toFloat() * f.swayAmp
            val x = ((f.xFrac * w) + sway + w) % w
            val y = yFrac * h
            val rPx = f.radiusDp.dp.toPx()
            val a = (f.alpha * edgeFade).coerceIn(0f, 0.85f)

            if (f.isForegroundBokeh) {
                val glowColor = if (idx % 2 == 0) Color(0xFFEAF7FF) else accentColor
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glowColor.copy(alpha = a), glowColor.copy(alpha = a * 0.3f), Color.Transparent),
                        center = Offset(x, y),
                        radius = rPx * 2.1f
                    ),
                    radius = rPx * 2.1f,
                    center = Offset(x, y)
                )
            } else {
                drawCircle(
                    color = Color(0xFFF2FAFF).copy(alpha = a),
                    radius = rPx,
                    center = Offset(x, y)
                )
            }
        }
    }
}
