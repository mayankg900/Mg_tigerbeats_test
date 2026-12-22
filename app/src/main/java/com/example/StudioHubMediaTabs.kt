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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = HubColors.surface,
                border = BorderStroke(1.dp, HubColors.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Music Library & Album Covers", fontWeight = FontWeight.Black, fontSize = 16.sp, color = HubColors.onSurface)
                            Text("${filtered.size} tracks shown · Smart playlists & instant search", fontSize = 12.sp, color = HubColors.onSurfaceVariant)
                        }
                        if (hasPermission) {
                            IconButton(onClick = { scanNow() }, modifier = Modifier.testTag("library_rescan_button")) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Rescan library", tint = HubColors.primary)
                            }
                        }
                    }

                    if (!hasPermission) {
                        Button(
                            onClick = { permLauncher.launch(audioPermission) },
                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("library_grant_perm_button")
                        ) {
                            Text("Allow Audio Access to Scan Library & Album Covers", fontWeight = FontWeight.Bold)
                        }
                    } else {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                            placeholder = { Text("Search title, artist, album, format…", fontSize = 12.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("library_search_input")
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(SmartPlaylistFilter.entries) { filter ->
                                FilterChip(
                                    selected = activeFilter == filter,
                                    onClick = { activeFilter = filter },
                                    label = { Text(filter.label, fontSize = 12.sp) }
                                )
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
private fun TrackRowWithCover(track: IndexedTrack, onPlay: () -> Unit) {
    val ctx = LocalContext.current
    var coverBitmap by remember(track.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(track.id) {
        coverBitmap = withContext(Dispatchers.IO) {
            LibraryIndexManager.loadAlbumArt(ctx, track, maxSizePx = 144)
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = HubColors.surface,
        border = BorderStroke(1.dp, HubColors.outline),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
            .testTag("library_track_${track.id}")
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(12.dp))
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
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    track.title,
                    fontWeight = FontWeight.Bold,
                    color = HubColors.onSurface,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${track.artist} · ${track.album}",
                    color = HubColors.onSurfaceVariant,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(track.formattedDuration, color = HubColors.primary, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                    if (track.isLossless) {
                        Text("LOSSLESS", color = HubColors.secondary, fontSize = 10.sp, fontWeight = FontWeight.Black)
                    }
                    if (track.isTigerBeatsDownload) {
                        Text("TIGERBEATS", color = HubColors.tertiary, fontSize = 10.sp, fontWeight = FontWeight.Black)
                    }
                }
            }
            IconButton(onClick = onPlay) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Open track in Studio", tint = HubColors.primary)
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
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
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
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = HubColors.surface,
                border = BorderStroke(1.dp, HubColors.primary.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Live Audio Output & MG ARMAC-O", fontWeight = FontWeight.Black, fontSize = 16.sp, color = HubColors.onSurface)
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
                            Text(if (state.isEnabled) "Turn OFF" else "Enable MG ARMAC-O", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(onClick = onOpenArmaco, modifier = Modifier.height(48.dp)) {
                            Text("Full DSP")
                        }
                    }
                    HorizontalDivider(color = HubColors.outline)
                    Text(
                        "Signature Sound Profiles (Dolby, boAt, JBL, Sony & more)",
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
                                    Toast.makeText(ctx, "MG ARMAC-O → ${sig.displayName}", Toast.LENGTH_SHORT).show()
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
