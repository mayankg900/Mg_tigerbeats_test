package com.example.cinema

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.Surface
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ArmacoPlaybackService
import com.example.LiquidThemePalette
import com.tigerbeats.armaco.SystemArmacoActivity
import kotlinx.coroutines.delay

/**
 * TigerBeats Liquid Cinema — Pro Video Player Activity.
 * Hosts both the Liquid Cinema Hub and the OLED Fullscreen Video Player with MX gestures,
 * Picture-in-Picture RemoteActions, external subtitle picker, and Background Audio handoff.
 */
class CinemaPlayerActivity : ComponentActivity() {

    private var activeSurfaceView: SurfaceView? = null
    private var activeDecoderSurface: Surface? = null
    private val launchedForDirectPlaybackState = mutableStateOf(false)
    private var preLongPressSpeed: Float = 1.0f

    private val pickVideoLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            tryPersistReadPermission(uri)
            CinemaPlayerController.openVideo(this, uri, sourceTag = "Gallery")
        }
    }

    private val browseVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            tryPersistReadPermission(uri)
            CinemaPlayerController.openVideo(this, uri, sourceTag = "Files")
        }
    }

    private val externalSubLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            tryPersistReadPermission(uri)
            CinemaPlayerController.loadExternalSubtitle(this, uri)
        }
    }

    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PIP_PLAY_PAUSE -> {
                    CinemaPlayerController.playPauseToggle()
                    updatePipParamsIfSupported()
                }
                ACTION_PIP_REWIND -> CinemaPlayerController.seekBy(-10_000L)
                ACTION_PIP_FORWARD -> CinemaPlayerController.seekBy(10_000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val filter = IntentFilter().apply {
            addAction(ACTION_PIP_PLAY_PAUSE)
            addAction(ACTION_PIP_REWIND)
            addAction(ACTION_PIP_FORWARD)
        }
        ContextCompat.registerReceiver(this, pipActionReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        CinemaPlayerController.ensurePlayer(this)
        CinemaNetworkBooster.ensureLoaded(this)
        VideoEnhancerEngine.ensureLoaded(this)
        CinemaPlayerController.refreshLibrary(this)
        handleIncomingIntent(intent)

        val paletteSpec = LiquidThemePalette.forContext(this)

        setContent {
            LiquidCinemaTheme(paletteSpec = paletteSpec) {
                CinemaRootScreen(
                    onFinishActivity = { finish() },
                    onPickVideo = {
                        pickVideoLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                        )
                    },
                    onBrowseFiles = {
                        browseVideoLauncher.launch(arrayOf("video/*"))
                    },
                    onLoadExternalSubtitle = {
                        externalSubLauncher.launch(arrayOf("*/*"))
                    },
                    onOpenArmacoEq = {
                        startActivity(Intent(this, SystemArmacoActivity::class.java))
                    },
                    onEnterPip = { enterPipModeCompat() },
                    onEnterBackgroundAudio = {
                        CinemaPlayerController.enterBackgroundAudioMode(this)
                        moveTaskToBack(true)
                    },
                    onRotateScreen = { toggleOrientation() },
                    onScreenshot = {
                        CinemaPlayerController.captureScreenshot(this, activeSurfaceView)
                    },
                    onReadBrightness = { readWindowBrightness() },
                    onSetBrightness = { setWindowBrightness(it) },
                    onReadUnifiedVolume = { CinemaPlayerController.readUnifiedVolumePercent(this) },
                    onSetUnifiedVolume = { CinemaPlayerController.applyUnifiedVolume(this, it) },
                    onSurfaceReady = { sv ->
                        activeSurfaceView = sv
                    },
                    onSurfaceDispose = { sv ->
                        if (activeSurfaceView === sv) activeSurfaceView = null
                    },
                    onDecoderSurfaceReady = { surf ->
                        activeDecoderSurface = surf
                        runOnUiThread {
                            if (!CinemaPlayerController.uiState.value.isBackgroundAudio) {
                                CinemaPlayerController.attachVideoSurface(surf)
                            }
                        }
                    },
                    onDecoderSurfaceReleased = { surf ->
                        if (activeDecoderSurface === surf) activeDecoderSurface = null
                        runOnUiThread {
                            CinemaPlayerController.detachVideoSurface(surf)
                        }
                    },
                    onLongPressSpeed = { active ->
                        if (active) {
                            preLongPressSpeed = CinemaPlayerController.uiState.value.playbackSpeed
                            CinemaPlayerController.setPlaybackSpeed(2.0f, persist = false)
                        } else {
                            CinemaPlayerController.setPlaybackSpeed(preLongPressSpeed, persist = false)
                        }
                    },
                    onUpdateSystemBars = { immersive -> applyImmersiveSystemBars(immersive) },
                    onUpdateKeepScreenOn = { keepOn ->
                        if (keepOn) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    },
                    onPipParamsRefresh = { updatePipParamsIfSupported() },
                    launchedDirectly = launchedForDirectPlaybackState.value
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        val state = CinemaPlayerController.uiState.value
        if (state.isBackgroundAudio) {
            CinemaPlayerController.exitBackgroundAudioMode(this)
            activeDecoderSurface?.let { CinemaPlayerController.attachVideoSurface(it) }
        }
        CinemaPlayerController.refreshLibrary(this)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val state = CinemaPlayerController.uiState.value
        if (state.currentVideo != null && state.isPlaying && !state.isBackgroundAudio && !state.isLocked) {
            enterPipModeCompat()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        CinemaPlayerController.setInPip(isInPictureInPictureMode)
    }

    override fun onStop() {
        super.onStop()
        val state = CinemaPlayerController.uiState.value
        if (!isInPictureInPictureMode && !state.isBackgroundAudio && !isChangingConfigurations) {
            CinemaPlayerController.pause()
            CinemaPlayerController.persistCurrentProgress()
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(pipActionReceiver)
        } catch (_: Exception) {}
        if (!isChangingConfigurations && !CinemaPlayerController.uiState.value.isBackgroundAudio) {
            CinemaPlayerController.persistCurrentProgress()
            CinemaPlayerController.pause()
        }
        super.onDestroy()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val explicitUri = intent.getStringExtra(EXTRA_VIDEO_URI)?.trim()
        val explicitTitle = intent.getStringExtra(EXTRA_VIDEO_TITLE)?.trim()
        val explicitSource = intent.getStringExtra(EXTRA_SOURCE_TAG)?.trim().orEmpty().ifBlank { "Studio" }

        if (!explicitUri.isNullOrEmpty()) {
            launchedForDirectPlaybackState.value = true
            CinemaPlayerController.openVideo(
                context = this,
                uri = Uri.parse(explicitUri),
                title = explicitTitle,
                sourceTag = explicitSource
            )
            return
        }

        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val data = intent.data ?: return
                if (ArmacoPlaybackService.isPrivateAppFileUri(this, data)) return
                launchedForDirectPlaybackState.value = true
                CinemaPlayerController.openVideo(
                    context = this,
                    uri = data,
                    title = explicitTitle,
                    sourceTag = if (data.scheme?.startsWith("http", true) == true) "Stream" else "External"
                )
            }
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val streamUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (streamUri != null) {
                    if (ArmacoPlaybackService.isPrivateAppFileUri(this, streamUri)) return
                    launchedForDirectPlaybackState.value = true
                    CinemaPlayerController.openVideo(this, streamUri, sourceTag = "Shared")
                } else {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
                    if (sharedText.startsWith("http://", true) || sharedText.startsWith("https://", true)) {
                        launchedForDirectPlaybackState.value = true
                        CinemaPlayerController.openVideo(this, Uri.parse(sharedText), sourceTag = "Stream")
                    }
                }
            }
        }
    }

    private fun tryPersistReadPermission(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}
    }

    private fun readWindowBrightness(): Float {
        val current = window.attributes.screenBrightness
        return if (current in 0.01f..1.0f) current else 0.55f
    }

    private fun setWindowBrightness(fraction: Float) {
        val attrs = window.attributes
        attrs.screenBrightness = fraction.coerceIn(0.01f, 1.0f)
        window.attributes = attrs
    }

    private fun toggleOrientation() {
        requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun applyImmersiveSystemBars(immersive: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (immersive) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun buildPipParams(): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val state = CinemaPlayerController.uiState.value
        val w = state.videoWidth.takeIf { it > 0 } ?: 16
        val h = state.videoHeight.takeIf { it > 0 } ?: 9
        val ratioFloat = (w.toFloat() / h.toFloat()).coerceIn(0.45f, 2.35f)
        val aspectRatio = Rational((ratioFloat * 1000).toInt(), 1000)

        val rewPending = PendingIntent.getBroadcast(
            this, 201, Intent(ACTION_PIP_REWIND).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val togglePending = PendingIntent.getBroadcast(
            this, 202, Intent(ACTION_PIP_PLAY_PAUSE).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val fwdPending = PendingIntent.getBroadcast(
            this, 203, Intent(ACTION_PIP_FORWARD).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val actions = listOf(
            RemoteAction(
                Icon.createWithResource(this, android.R.drawable.ic_media_rew),
                "-10s", "Rewind 10 seconds", rewPending
            ),
            RemoteAction(
                Icon.createWithResource(
                    this,
                    if (state.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                ),
                if (state.isPlaying) "Pause" else "Play",
                if (state.isPlaying) "Pause video" else "Play video",
                togglePending
            ),
            RemoteAction(
                Icon.createWithResource(this, android.R.drawable.ic_media_ff),
                "+10s", "Forward 10 seconds", fwdPending
            )
        )

        return PictureInPictureParams.Builder()
            .setAspectRatio(aspectRatio)
            .setActions(actions)
            .build()
    }

    private fun updatePipParamsIfSupported() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                buildPipParams()?.let { setPictureInPictureParams(it) }
            } catch (_: Exception) {}
        }
    }

    private fun enterPipModeCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val params = buildPipParams() ?: return
                enterPictureInPictureMode(params)
            } catch (_: Exception) {
                CinemaPlayerController.showToast("Picture-in-Picture unavailable on this device")
            }
        } else {
            CinemaPlayerController.showToast("Picture-in-Picture requires Android 8+")
        }
    }

    companion object {
        const val EXTRA_VIDEO_URI = "cinema_video_uri"
        const val EXTRA_VIDEO_TITLE = "cinema_video_title"
        const val EXTRA_SOURCE_TAG = "cinema_source_tag"

        private const val ACTION_PIP_PLAY_PAUSE = "com.example.cinema.PIP_PLAY_PAUSE"
        private const val ACTION_PIP_REWIND = "com.example.cinema.PIP_REWIND"
        private const val ACTION_PIP_FORWARD = "com.example.cinema.PIP_FORWARD"

        fun launch(
            context: Context,
            videoUri: String? = null,
            title: String? = null,
            sourceTag: String = "Studio"
        ) {
            val intent = Intent(context, CinemaPlayerActivity::class.java).apply {
                if (!videoUri.isNullOrBlank()) {
                    putExtra(EXTRA_VIDEO_URI, videoUri)
                    if (videoUri.startsWith("content://", true)) {
                        clipData = ClipData.newRawUri("cinema_video", Uri.parse(videoUri))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                if (!title.isNullOrBlank()) putExtra(EXTRA_VIDEO_TITLE, title)
                putExtra(EXTRA_SOURCE_TAG, sourceTag)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            context.startActivity(intent)
        }
    }
}

@Composable
private fun CinemaRootScreen(
    onFinishActivity: () -> Unit,
    onPickVideo: () -> Unit,
    onBrowseFiles: () -> Unit,
    onLoadExternalSubtitle: () -> Unit,
    onOpenArmacoEq: () -> Unit,
    onEnterPip: () -> Unit,
    onEnterBackgroundAudio: () -> Unit,
    onRotateScreen: () -> Unit,
    onScreenshot: () -> Unit,
    onReadBrightness: () -> Float,
    onSetBrightness: (Float) -> Unit,
    onReadUnifiedVolume: () -> Int,
    onSetUnifiedVolume: (Int) -> Int,
    onSurfaceReady: (SurfaceView) -> Unit,
    onSurfaceDispose: (SurfaceView) -> Unit,
    onDecoderSurfaceReady: (Surface) -> Unit,
    onDecoderSurfaceReleased: (Surface) -> Unit,
    onLongPressSpeed: (Boolean) -> Unit,
    onUpdateSystemBars: (Boolean) -> Unit,
    onUpdateKeepScreenOn: (Boolean) -> Unit,
    onPipParamsRefresh: () -> Unit,
    launchedDirectly: Boolean
) {
    val state by CinemaPlayerController.uiState.collectAsStateWithLifecycle()
    val enhanceState by VideoEnhancerEngine.state.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current

    val isWebTheater = state.isWebTheaterMode && !state.webTheaterUrl.isNullOrBlank()
    val isPlayingScreen = !isWebTheater && (state.currentVideo != null || state.isResolvingStream)
    var hudVisible by remember { mutableStateOf(true) }
    var lastInteractionMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(isPlayingScreen, isWebTheater) {
        onUpdateSystemBars(isPlayingScreen || isWebTheater)
        if (isPlayingScreen) {
            hudVisible = true
            lastInteractionMs = System.currentTimeMillis()
        }
    }

    LaunchedEffect(state.isPlaying, isPlayingScreen) {
        onUpdateKeepScreenOn(isPlayingScreen && state.isPlaying)
        if (isPlayingScreen) onPipParamsRefresh()
    }

    // Auto-hide HUD after 3.8s while playing and no bottom sheet is open
    LaunchedEffect(hudVisible, lastInteractionMs, state.isPlaying, state.activeSheet, state.isLocked) {
        if (hudVisible && isPlayingScreen && state.isPlaying && state.activeSheet == CinemaSheet.NONE) {
            delay(3_800L)
            hudVisible = false
        }
    }

    BackHandler(enabled = isWebTheater || isPlayingScreen || state.activeSheet != CinemaSheet.NONE) {
        when {
            state.activeSheet != CinemaSheet.NONE -> CinemaPlayerController.setActiveSheet(CinemaSheet.NONE)
            isWebTheater -> CinemaPlayerController.closeWebTheater()
            state.isLocked -> {
                hudVisible = true
                lastInteractionMs = System.currentTimeMillis()
                CinemaPlayerController.showToast("Screen is locked — tap Unlock")
            }
            launchedDirectly -> {
                CinemaPlayerController.closeCurrentVideo(context)
                onFinishActivity()
            }
            else -> CinemaPlayerController.closeCurrentVideo(context)
        }
    }

    if (isWebTheater) {
        CinemaWebTheater(
            initialUrl = state.webTheaterUrl.orEmpty(),
            autoExtract = state.webTheaterAutoExtract,
            onBack = { CinemaPlayerController.closeWebTheater() },
            onTryNativeStream = { url ->
                CinemaPlayerController.openVideo(
                    context = context,
                    uri = Uri.parse(url),
                    sourceTag = "Web",
                    resumeFromSaved = false
                )
            },
            onOpenExtractedStream = { extracted ->
                CinemaPlayerController.openExtractedStream(context, extracted)
            }
        )
    } else if (!isPlayingScreen) {
        CinemaHubScreen(
            state = state,
            onBack = onFinishActivity,
            onRefresh = { CinemaPlayerController.refreshLibrary(context) },
            onPickVideo = onPickVideo,
            onBrowseFiles = onBrowseFiles,
            onOpenUrlStream = { CinemaPlayerController.setActiveSheet(CinemaSheet.URL_STREAM) },
            onOpenArmacoEq = onOpenArmacoEq,
            onCycleAspect = { CinemaPlayerController.cycleAspectMode() },
            onPlayItem = { item ->
                CinemaPlayerController.openVideo(
                    context = context,
                    uri = Uri.parse(item.uri),
                    title = item.title,
                    sourceTag = item.sourceTag
                )
            },
            onRemoveRecent = { item ->
                CinemaPlayerController.removeHistoryItem(context, item.uri)
            },
            onOpenWebTheater = {
                CinemaPlayerController.openYouTubeWebTheater("https://m.youtube.com/")
            }
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            // 1. Hardware Video Surface sized dynamically via CinemaMath.computeSurfaceBox + Pinch Zoom/Pan
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                val density = LocalDensity.current
                val (targetW, targetH) = CinemaMath.computeSurfaceBox(
                    containerW = constraints.maxWidth.toFloat(),
                    containerH = constraints.maxHeight.toFloat(),
                    videoW = state.videoWidth,
                    videoH = state.videoHeight,
                    mode = state.aspectMode
                )
                val wDp = with(density) { targetW.toDp() }
                val hDp = with(density) { targetH.toDp() }

                val surfaceViewRef = remember { mutableStateOf<VideoEnhancerGLSurfaceView?>(null) }
                DisposableEffect(Unit) {
                    onDispose {
                        surfaceViewRef.value?.let {
                            it.releaseResources()
                            onSurfaceDispose(it)
                        }
                    }
                }

                AndroidView(
                    factory = { ctx ->
                        VideoEnhancerGLSurfaceView(
                            context = ctx,
                            onDecoderSurfaceReady = onDecoderSurfaceReady,
                            onDecoderSurfaceReleased = onDecoderSurfaceReleased
                        ).apply {
                            surfaceViewRef.value = this
                            applyState(enhanceState, state.videoWidth, state.videoHeight)
                            onSurfaceReady(this)
                        }
                    },
                    update = { view ->
                        view.applyState(enhanceState, state.videoWidth, state.videoHeight)
                    },
                    modifier = Modifier
                        .size(wDp, hDp)
                        .graphicsLayer {
                            scaleX = state.zoomScale
                            scaleY = state.zoomScale
                            translationX = state.panX
                            translationY = state.panY
                        }
                )
            }

            // 2. MX Gesture Layer
            CinemaGestureLayer(
                state = state,
                onSingleTap = {
                    hudVisible = !hudVisible
                    lastInteractionMs = System.currentTimeMillis()
                },
                onReadBrightness = onReadBrightness,
                onSetBrightness = onSetBrightness,
                onReadUnifiedVolume = onReadUnifiedVolume,
                onSetUnifiedVolume = onSetUnifiedVolume,
                onSeekCommit = { targetMs -> CinemaPlayerController.seekTo(targetMs) },
                onDoubleTapSeek = { forward -> CinemaPlayerController.seekBy(if (forward) 10_000L else -10_000L) },
                onLongPressSpeed = onLongPressSpeed,
                onZoomPanChange = { scale, px, py -> CinemaPlayerController.setZoomAndPan(scale, px, py) },
                onOverlayChange = { ov -> CinemaPlayerController.setGestureOverlay(ov) }
            )

            // 3. Liquid Cinema Glass Overlay HUD
            CinemaPlayerOverlay(
                state = state,
                hudVisible = hudVisible,
                onInteraction = {
                    hudVisible = true
                    lastInteractionMs = System.currentTimeMillis()
                },
                onBackToHub = {
                    if (launchedDirectly) {
                        CinemaPlayerController.closeCurrentVideo(context)
                        onFinishActivity()
                    } else {
                        CinemaPlayerController.closeCurrentVideo(context)
                    }
                },
                onPlayPause = { CinemaPlayerController.playPauseToggle() },
                onSeekBy = { CinemaPlayerController.seekBy(it) },
                onSeekTo = { CinemaPlayerController.seekTo(it) },
                onStepFrame = { CinemaPlayerController.stepFrame(it) },
                onToggleLock = {
                    CinemaPlayerController.setLocked(!state.isLocked)
                    hudVisible = true
                    lastInteractionMs = System.currentTimeMillis()
                },
                onCycleAspect = { CinemaPlayerController.cycleAspectMode() },
                onOpenSheet = { CinemaPlayerController.setActiveSheet(it) },
                onScreenshot = onScreenshot,
                onEnterPip = onEnterPip,
                onEnterBackgroundAudio = onEnterBackgroundAudio,
                onToggleCodecStats = { CinemaPlayerController.toggleCodecStats() },
                onRotateScreen = onRotateScreen,
                onOpenArmacoEq = onOpenArmacoEq,
                onRetryError = {
                    val v = state.currentVideo
                    if (v != null) {
                        CinemaPlayerController.openVideo(context, Uri.parse(v.uri), v.title, v.sourceTag, resumeFromSaved = true)
                    } else {
                        CinemaPlayerController.dismissError()
                    }
                },
                onOpenWebTheater = {
                    CinemaPlayerController.openYouTubeWebTheater(state.lastFailedStreamUrl)
                },
                enhanceState = enhanceState,
                onToggleEnhance = {
                    val toast = VideoEnhancerEngine.toggle(context)
                    CinemaPlayerController.showToast(toast)
                },
                onSelectEnhanceMode = { mode ->
                    val toast = VideoEnhancerEngine.setMode(context, mode)
                    CinemaPlayerController.showToast(toast)
                }
            )
        }
    }

    // 4. Shared Pro Modal Bottom Sheets (available from both Hub URL Streamer & Fullscreen Player)
    CinemaProSheets(
        state = state,
        onDismiss = { CinemaPlayerController.setActiveSheet(CinemaSheet.NONE) },
        onSelectAudioTrack = { CinemaPlayerController.selectAudioTrack(it) },
        onSelectSubtitleTrack = { CinemaPlayerController.selectSubtitleTrack(it) },
        onLoadExternalSubtitle = onLoadExternalSubtitle,
        onSubtitleScaleChange = { CinemaPlayerController.setSubtitleScale(it) },
        onSubtitleDelayAdjust = { CinemaPlayerController.adjustSubtitleDelay(it) },
        onSubtitleDelayReset = { CinemaPlayerController.resetSubtitleDelay() },
        onSubtitleBgOpacityChange = { CinemaPlayerController.setSubtitleBgOpacity(it) },
        onSpeedChange = { CinemaPlayerController.setPlaybackSpeed(it) },
        onSetLoopA = { CinemaPlayerController.setAbLoopPointA() },
        onSetLoopB = { CinemaPlayerController.setAbLoopPointB() },
        onClearLoop = { CinemaPlayerController.clearAbLoop() },
        onVolumeBoostChange = { CinemaPlayerController.setVolumeBoostPercent(it) },
        onSleepTimerMinutes = { CinemaPlayerController.setSleepTimerMinutes(it) },
        onSleepEndOfVideo = { CinemaPlayerController.setSleepEndOfVideo(it) },
        onOpenArmacoEq = {
            CinemaPlayerController.setActiveSheet(CinemaSheet.NONE)
            onOpenArmacoEq()
        },
        onSubmitStreamUrl = { url ->
            CinemaPlayerController.openVideo(
                context = context,
                uri = Uri.parse(url),
                sourceTag = "Stream",
                resumeFromSaved = false
            )
        },
        onOpenWebTheater = { url ->
            CinemaPlayerController.openYouTubeWebTheater(url)
        }
    )
}
