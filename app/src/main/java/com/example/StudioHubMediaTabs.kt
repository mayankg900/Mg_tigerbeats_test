package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.tigerbeats.armaco.ArmacoPreset
import com.tigerbeats.armaco.SystemArmacoEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LibraryIndexTab() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val audioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(ctx, audioPermission) == PackageManager.PERMISSION_GRANTED
        )
    }
    var tracks by remember { mutableStateOf<List<IndexedTrack>>(emptyList()) }
    var isScanning by remember { mutableStateOf(false) }
    var activeFilter by remember { mutableStateOf(SmartPlaylistFilter.ALL) }
    var searchQuery by remember { mutableStateOf("") }

    fun scanNow() {
        isScanning = true
        scope.launch {
            tracks = withContext(Dispatchers.IO) { LibraryIndexManager.scanDeviceTracks(ctx) }
            isScanning = false
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        if (granted) scanNow()
    }

    LaunchedEffect(hasPermission) {
        if (hasPermission && tracks.isEmpty()) scanNow()
    }

    val filtered = remember(tracks, activeFilter, searchQuery) {
        LibraryIndexManager.filterTracks(tracks, activeFilter, searchQuery)
    }

    val albumCount = remember(tracks) { tracks.map { it.album.lowercase() }.toSet().size }
    val artistCount = remember(tracks) { tracks.map { it.artist.lowercase() }.toSet().size }
    val losslessCount = remember(tracks) { tracks.count { it.isLossless } }

    fun openTrackInStudio(track: IndexedTrack) {
        val intent = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("open_in_studio_daw", true)
            .setData(track.contentUri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(intent)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = HubColors.surface,
                border = BorderStroke(1.dp, HubColors.primary.copy(alpha = 0.28f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    HubColors.primary.copy(alpha = 0.16f),
                                    Color.Transparent,
                                    HubColors.secondary.copy(alpha = 0.10f)
                                )
                            )
                        )
                        .padding(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(
                                        Brush.linearGradient(listOf(HubColors.primary, HubColors.secondary))
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Album,
                                    contentDescription = "Music Library",
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "TigerBeats Library",
                                    fontWeight = FontWeight.Black,
                                    fontSize = 18.sp,
                                    color = HubColors.onSurface
                                )
                                Text(
                                    if (hasPermission) "${filtered.size} shown · Hi-Res & instant search"
                                    else "Grant audio access to index device music",
                                    fontSize = 12.sp,
                                    color = HubColors.onSurfaceVariant
                                )
                            }
                            if (hasPermission) {
                                IconButton(onClick = { scanNow() }, modifier = Modifier.testTag("library_rescan_button")) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "Rescan library", tint = HubColors.primary)
                                }
                            }
                        }

                        if (hasPermission && tracks.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                LibraryStatPill("Tracks", "${tracks.size}", HubColors.primary, Modifier.weight(1f))
                                LibraryStatPill("Albums", "$albumCount", HubColors.secondary, Modifier.weight(1f))
                                LibraryStatPill("Artists", "$artistCount", HubColors.tertiary, Modifier.weight(1f))
                                LibraryStatPill("Lossless", "$losslessCount", Color(0xFF10B981), Modifier.weight(1f))
                            }
                        }

                        if (!hasPermission) {
                            Button(
                                onClick = { permLauncher.launch(audioPermission) },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("library_grant_perm_button")
                            ) {
                                Text("Allow Audio Access to Scan Library", fontWeight = FontWeight.Bold)
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                                    placeholder = { Text("Search song, artist, album…", fontSize = 12.sp) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier.weight(1f).testTag("library_search_input")
                                )
                                if (filtered.isNotEmpty()) {
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = HubColors.primary,
                                        modifier = Modifier
                                            .size(50.dp)
                                            .clickable { openTrackInStudio(filtered.random()) }
                                            .testTag("library_shuffle_play_button")
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Rounded.Shuffle,
                                                contentDescription = "Shuffle play",
                                                tint = Color.White,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(SmartPlaylistFilter.entries) { filter ->
                                    FilterChip(
                                        selected = activeFilter == filter,
                                        onClick = { activeFilter = filter },
                                        label = { Text(filter.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (isScanning) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = HubColors.primary)
                }
            }
        }

        items(filtered, key = { it.id }) { track ->
            TrackRowWithCover(track = track) {
                val intent = Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("open_in_studio_daw", true)
                    .setData(track.contentUri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                ctx.startActivity(intent)
            }
        }
    }
}

@Composable
private fun LibraryStatPill(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.25f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(value, fontWeight = FontWeight.Black, fontSize = 14.sp, color = accent, maxLines = 1)
            Text(label, fontSize = 10.sp, color = HubColors.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun TrackRowWithCover(track: IndexedTrack, onPlay: () -> Unit) {
    val ctx = LocalContext.current
    var coverBitmap by remember(track.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(track.id) {
        coverBitmap = withContext(Dispatchers.IO) {
            LibraryIndexManager.loadAlbumArt(ctx, track, maxSizePx = 160)
        }
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = HubColors.surface,
        border = BorderStroke(1.dp, HubColors.outline.copy(alpha = 0.85f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
            .testTag("library_track_${track.id}")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                color = Color.Transparent,
                modifier = Modifier.size(60.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF1E3A8A), Color(0xFF0F172A), Color(0xFF78350F))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = coverBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "${track.album} cover art",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = if (track.isLossless) Icons.Rounded.Album else Icons.Rounded.MusicNote,
                            contentDescription = "Default album art",
                            tint = HubColors.secondary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    track.title,
                    fontWeight = FontWeight.Bold,
                    color = HubColors.onSurface,
                    fontSize = 14.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${track.artist} · ${track.album}",
                    color = HubColors.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        track.formattedDuration,
                        color = HubColors.primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (track.isLossless) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0xFF10B981).copy(alpha = 0.16f)
                        ) {
                            Text(
                                "HI-RES LOSSLESS",
                                color = Color(0xFF10B981),
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Black,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (track.isTigerBeatsDownload) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = HubColors.tertiary.copy(alpha = 0.16f)
                        ) {
                            Text(
                                "STUDIO",
                                color = HubColors.tertiary,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Black,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
            Surface(
                shape = CircleShape,
                color = HubColors.primary.copy(alpha = 0.14f),
                modifier = Modifier.size(48.dp)
            ) {
                IconButton(onClick = onPlay) {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        contentDescription = "Open track in Studio",
                        tint = HubColors.primary
                    )
                }
            }
        }
    }
}

@Composable
internal fun OfflineLyricsTab() {
    val ctx = LocalContext.current
    var entries by remember { mutableStateOf<List<CachedLyricsEntry>>(emptyList()) }
    var editingKey by remember { mutableStateOf<String?>(null) }
    var title by remember { mutableStateOf("") }
    var artist by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var cumulativeOffsetMs by remember { mutableLongStateOf(0L) }

    fun reload() {
        entries = OfflineLyricsCache.listAll(ctx)
    }

    LaunchedEffect(Unit) { reload() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = HubColors.surface,
                border = BorderStroke(1.dp, HubColors.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Offline Lyrics Studio & .LRC Sync", fontWeight = FontWeight.Black, fontSize = 16.sp, color = HubColors.onSurface)
                    Text(
                        "Cache lyrics offline, nudge LRC timing by ±0.5s, edit any line, and export .lrc files to Downloads/TigerBeatsStudio.",
                        fontSize = 12.sp,
                        color = HubColors.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Track Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = artist,
                        onValueChange = { artist = it },
                        label = { Text("Artist") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = content,
                        onValueChange = { content = it },
                        label = { Text("Lyrics / [mm:ss.xx] LRC lines") },
                        minLines = 4,
                        maxLines = 9,
                        modifier = Modifier.fillMaxWidth().testTag("lyrics_editor_input")
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = {
                                content = OfflineLyricsCache.applyOffset(content, -500L)
                                cumulativeOffsetMs -= 500L
                            },
                            modifier = Modifier.height(48.dp)
                        ) { Text("-0.5s") }
                        OutlinedButton(
                            onClick = {
                                content = OfflineLyricsCache.applyOffset(content, +500L)
                                cumulativeOffsetMs += 500L
                            },
                            modifier = Modifier.height(48.dp)
                        ) { Text("+0.5s") }
                        Text(
                            "Offset: ${"%.1f".format(cumulativeOffsetMs / 1000f)}s",
                            fontSize = 11.5.sp,
                            color = HubColors.secondary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                if (title.isBlank() && content.isBlank()) return@Button
                                OfflineLyricsCache.save(ctx, title, artist, content, cumulativeOffsetMs, editingKey)
                                reload()
                                Toast.makeText(ctx, "Saved lyrics offline.", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("lyrics_save_button")
                        ) {
                            Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Save Offline")
                        }
                        OutlinedButton(
                            onClick = {
                                val ok = OfflineLyricsCache.exportLrcToDownloads(ctx, title.ifBlank { "lyrics" }, content)
                                Toast.makeText(
                                    ctx,
                                    if (ok) "Exported .lrc to Downloads/TigerBeatsStudio" else "Export failed",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("lyrics_export_button")
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Export .lrc")
                        }
                    }
                }
            }
        }

        items(entries, key = { it.key }) { entry ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = HubColors.surface,
                border = BorderStroke(1.dp, HubColors.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        editingKey = entry.key
                        title = entry.title
                        artist = entry.artist
                        content = entry.content
                        cumulativeOffsetMs = entry.offsetMs
                    }
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(entry.title, fontWeight = FontWeight.Bold, color = HubColors.onSurface)
                        Text(entry.artist, fontSize = 11.5.sp, color = HubColors.onSurfaceVariant)
                    }
                    IconButton(onClick = {
                        OfflineLyricsCache.delete(ctx, entry.key)
                        reload()
                    }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete cached lyrics", tint = HubColors.error)
                    }
                }
            }
        }
    }
}

@Composable
internal fun AudioRoutingTab(onOpenArmaco: () -> Unit) {
    val ctx = LocalContext.current
    val state by SystemArmacoEngine.state.collectAsState()
    val prefs = remember { ctx.getSharedPreferences("tigerbeats_audio_route_presets", Context.MODE_PRIVATE) }

    val activeRoute = remember {
        detectActiveAudioRoute(ctx)
    }

    val routes = listOf(
        Triple("SPEAKER", "Phone Speaker", Icons.Rounded.Speaker),
        Triple("WIRED", "Wired Headphones", Icons.Rounded.Headphones),
        Triple("BLUETOOTH", "Bluetooth Audio", Icons.Rounded.BluetoothAudio),
        Triple("USB_DAC", "USB DAC / Hi-Res", Icons.Rounded.Usb)
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = HubColors.surface,
                border = BorderStroke(1.dp, HubColors.primary.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Live Audio Output & MGarmac-o", fontWeight = FontWeight.Black, fontSize = 16.sp, color = HubColors.onSurface)
                    Text("Active route: $activeRoute", color = HubColors.secondary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text(
                        "Engine: ${if (state.isEnabled) "ACTIVE (${state.config.preset.displayName})" else "Standby"} · ${state.activeEngineSummary}",
                        color = HubColors.onSurfaceVariant,
                        fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                if (state.isEnabled) SystemArmacoEngine.stop(ctx)
                                else SystemArmacoEngine.start(ctx)
                            },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("audio_toggle_armaco_button")
                        ) {
                            Text(if (state.isEnabled) "Turn OFF" else "Enable MGarmac-o", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(onClick = onOpenArmaco, modifier = Modifier.height(48.dp)) {
                            Text("Full DSP")
                        }
                    }
                    HorizontalDivider(color = HubColors.outline)
                    Text(
                        "Signature Sound Profiles (Cinema 3D, boAt, JBL, Sony & more)",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = HubColors.onSurfaceVariant
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(com.tigerbeats.armaco.ArmacoSignatureProfile.entries, key = { it.name }) { sig ->
                            FilterChip(
                                selected = state.config.signatureProfile == sig,
                                onClick = {
                                    SystemArmacoEngine.setSignatureProfile(sig, ctx)
                                    Toast.makeText(ctx, "MGarmac-o → ${sig.displayName}", Toast.LENGTH_SHORT).show()
                                },
                                label = { Text(sig.shortBadge, fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                                modifier = Modifier.height(48.dp).testTag("hub_sig_${sig.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        }

        items(routes, key = { it.first }) { (routeKey, label, icon) ->
            var boundPresetName by remember(routeKey) {
                mutableStateOf(prefs.getString("route_$routeKey", ArmacoPreset.SONG_LOVER.name) ?: ArmacoPreset.SONG_LOVER.name)
            }
            val isCurrent = activeRoute.contains(routeKey.substringBefore("_"), ignoreCase = true)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = HubColors.surface,
                border = BorderStroke(1.dp, if (isCurrent) HubColors.tertiary else HubColors.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(icon, contentDescription = label, tint = if (isCurrent) HubColors.tertiary else HubColors.primary)
                        Text(label, fontWeight = FontWeight.Bold, color = HubColors.onSurface, modifier = Modifier.weight(1f))
                        if (isCurrent) {
                            Text("LIVE", fontSize = 10.sp, fontWeight = FontWeight.Black, color = HubColors.tertiary)
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(ArmacoPreset.entries) { preset ->
                            FilterChip(
                                selected = boundPresetName == preset.name,
                                onClick = {
                                    boundPresetName = preset.name
                                    prefs.edit().putString("route_$routeKey", preset.name).apply()
                                    if (isCurrent) {
                                        SystemArmacoEngine.setPreset(ctx, preset)
                                    }
                                    Toast.makeText(ctx, "$label → ${preset.displayName}", Toast.LENGTH_SHORT).show()
                                },
                                label = { Text(preset.displayName, fontSize = 11.5.sp) }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun detectActiveAudioRoute(context: Context): String {
    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return "Phone Speaker"
    val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    return when {
        outputs.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                    (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        } -> "Bluetooth Audio"
        outputs.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES } -> "Wired Headphones"
        outputs.any { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET } -> "USB DAC / Hi-Res"
        else -> "Phone Speaker"
    }
}
