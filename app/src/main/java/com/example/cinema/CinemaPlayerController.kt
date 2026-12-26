package com.example.cinema

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.example.MediaLink
import com.example.SealYtDlpEngine
import com.example.YouTubeGatewayClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Shared Media3 ExoPlayer controller powering foreground Cinema playback, PiP, and seamless
 * Background Audio-Only handoff without re-buffering or losing frame position.
 */
@SuppressLint("StaticFieldLeak")
@OptIn(UnstableApi::class)
object CinemaPlayerController {
    private const val TAG = "CinemaPlayerController"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _uiState = MutableStateFlow(CinemaUiState())
    val uiState: StateFlow<CinemaUiState> = _uiState.asStateFlow()

    private var appContext: Context? = null
    private var exoPlayer: ExoPlayer? = null
    private var trackSelector: DefaultTrackSelector? = null
    private var okHttpFactoryRef: OkHttpDataSource.Factory? = null
    private var mediaSourceFactoryRef: DefaultMediaSourceFactory? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var pollJob: Job? = null
    private var sleepJob: Job? = null
    private var toastJob: Job? = null
    private var lastSavedProgressMs: Long = 0L
    private var lastAttemptedYouTubeUrl: String? = null

    private var activeMediaUri: Uri? = null
    private var activeExternalSubUri: Uri? = null
    private var activeExternalSubMime: String? = null
    private var externalTimedCues: List<TimedSubtitleCue> = emptyList()
    private var lastExoCueText: String = ""

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _uiState.update { it.copy(isPlaying = isPlaying) }
            if (!isPlaying) persistCurrentProgress()
            refreshBackgroundNotificationIfActive()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val buffering = playbackState == Player.STATE_BUFFERING
            _uiState.update { it.copy(isBuffering = buffering) }
            if (playbackState == Player.STATE_READY) {
                refreshCodecStats()
                refreshTracks()
            } else if (playbackState == Player.STATE_ENDED) {
                persistCurrentProgress()
                if (_uiState.value.sleepEndOfVideo) {
                    _uiState.update { it.copy(sleepEndOfVideo = false, sleepTimerRemainingMs = 0L) }
                    pause()
                    showToast("Sleep timer paused playback at end of video")
                }
            }
            refreshBackgroundNotificationIfActive()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                _uiState.update {
                    val resLabel = "${videoSize.height}p"
                    it.copy(
                        videoWidth = videoSize.width,
                        videoHeight = videoSize.height,
                        currentVideo = it.currentVideo?.copy(resolutionLabel = resLabel)
                    )
                }
                refreshCodecStats()
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            refreshTracks()
            refreshCodecStats()
        }

        override fun onCues(cueGroup: CueGroup) {
            lastExoCueText = cueGroup.cues
                .mapNotNull { it.text?.toString()?.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            if (externalTimedCues.isEmpty()) {
                _uiState.update { it.copy(activeSubtitleText = lastExoCueText) }
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            attachLoudnessEnhancer(audioSessionId)
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "ExoPlayer error: ${error.errorCodeName} ${error.message}")
            val fallbackUrl = lastAttemptedYouTubeUrl
                ?: activeMediaUri?.toString()?.takeIf { it.startsWith("https://", true) }
            _uiState.update {
                it.copy(
                    isBuffering = false,
                    isPlaying = false,
                    lastFailedStreamUrl = fallbackUrl,
                    errorMessage = error.localizedMessage ?: "Unable to decode this video (${error.errorCodeName})."
                )
            }
        }
    }

    fun ensurePlayer(context: Context): ExoPlayer {
        val app = context.applicationContext
        appContext = app
        exoPlayer?.let { return it }

        val selector = DefaultTrackSelector(app)
        trackSelector = selector
        applyAdaptiveTrackCap(app, selector)
        val okHttpFactory = OkHttpDataSource.Factory(CinemaNetworkBooster.streamingClient)
            .setUserAgent(CinemaStreamExtractor.MOBILE_CHROME_UA)
        okHttpFactoryRef = okHttpFactory
        val dataSourceFactory = DefaultDataSource.Factory(app, okHttpFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        mediaSourceFactoryRef = mediaSourceFactory

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val loadControl = CinemaNetworkBooster.buildLoadControl(app)
        val player = ExoPlayer.Builder(app)
            .setTrackSelector(selector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.addListener(playerListener)
        exoPlayer = player
        attachLoudnessEnhancer(player.audioSessionId)

        // Restore persisted user preferences
        val savedAspect = CinemaLibraryStore.loadPreferredAspect(app)
        val savedSpeed = CinemaLibraryStore.loadPreferredSpeed(app)
        val savedSubScale = CinemaLibraryStore.loadSubtitleScale(app)
        val savedSubBg = CinemaLibraryStore.loadSubtitleBgOpacity(app)
        player.playbackParameters = PlaybackParameters(savedSpeed)
        _uiState.update {
            it.copy(
                aspectMode = savedAspect,
                playbackSpeed = savedSpeed,
                subtitleScale = savedSubScale,
                subtitleBgOpacity = savedSubBg
            )
        }
        startPollingLoop()
        return player
    }

    fun getActivePlayer(): ExoPlayer? = exoPlayer

    fun attachSurfaceView(surfaceView: SurfaceView?) {
        exoPlayer?.setVideoSurfaceView(surfaceView)
    }

    fun detachSurfaceView(surfaceView: SurfaceView?) {
        val player = exoPlayer ?: return
        if (surfaceView != null) {
            player.clearVideoSurfaceView(surfaceView)
        } else {
            player.clearVideoSurface()
        }
    }

    fun attachVideoSurface(surface: Surface?) {
        exoPlayer?.setVideoSurface(surface)
    }

    fun detachVideoSurface(surface: Surface?) {
        val player = exoPlayer ?: return
        if (surface != null) {
            player.clearVideoSurface(surface)
        } else {
            player.clearVideoSurface()
        }
    }

    fun refreshLibrary(context: Context) {
        val app = context.applicationContext
        appContext = app
        scope.launch {
            val history = withContext(Dispatchers.IO) { CinemaLibraryStore.loadHistory(app) }
            val downloads = withContext(Dispatchers.IO) { CinemaLibraryStore.scanAppDownloadedVideos(app) }
            _uiState.update {
                it.copy(recentVideos = history, downloadedVideos = downloads)
            }
        }
    }

    fun removeHistoryItem(context: Context, uri: String) {
        val app = context.applicationContext
        scope.launch {
            val updated = withContext(Dispatchers.IO) { CinemaLibraryStore.removeFromHistory(app, uri) }
            _uiState.update { it.copy(recentVideos = updated) }
        }
    }

    fun openVideo(
        context: Context,
        uri: Uri,
        title: String? = null,
        sourceTag: String = "Local",
        resumeFromSaved: Boolean = true,
        pairedAudioUrl: String? = null,
        streamUserAgent: String? = null,
        refererUrl: String? = null,
        originUrl: String? = null,
        cookieHeader: String? = null
    ) {
        val app = context.applicationContext
        appContext = app
        val rawStr = uri.toString()

        // 1. YouTube link → resolve playable stream automatically
        val ytVideoId = MediaLink.extractVideoId(rawStr)
        if (ytVideoId != null && (rawStr.contains("youtube.com", true) || rawStr.contains("youtu.be", true))) {
            lastAttemptedYouTubeUrl = rawStr
            resolveAndPlayYouTubeUrl(app, rawStr, ytVideoId, title)
            return
        }

        // 2. Non-direct HTTP(S) web page (e.g., animetoonhindi.com/streambeta/?v=...) → auto-extract video stream
        val isHttp = rawStr.startsWith("https://", true) || rawStr.startsWith("http://", true)
        if (isHttp && refererUrl == null && !CinemaStreamExtractor.isDirectMediaUrl(rawStr) &&
            !rawStr.contains("googlevideo.com", ignoreCase = true)
        ) {
            extractAndPlayWebPage(app, rawStr, title)
            return
        }

        val player = ensurePlayer(app)
        trackSelector?.let { applyAdaptiveTrackCap(app, it) }
        applyStreamHeaders(streamUserAgent, rawStr, refererUrl, originUrl, cookieHeader)
        val displayTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            ?: CinemaLibraryStore.resolveDisplayName(app, uri)
        val startPos = if (resumeFromSaved) CinemaLibraryStore.getSavedPosition(app, rawStr) else 0L

        activeMediaUri = uri
        activeExternalSubUri = null
        activeExternalSubMime = null
        externalTimedCues = emptyList()
        lastExoCueText = ""

        val item = CinemaVideoItem(
            uri = rawStr,
            title = displayTitle,
            positionMs = startPos,
            sourceTag = sourceTag
        )
        _uiState.update {
            it.copy(
                currentVideo = item,
                isResolvingStream = false,
                isWebTheaterMode = false,
                webTheaterUrl = null,
                lastFailedStreamUrl = null,
                errorMessage = null,
                abLoopStartMs = null,
                abLoopEndMs = null,
                zoomScale = 1.0f,
                panX = 0f,
                panY = 0f,
                externalSubtitleName = null,
                activeSubtitleText = "",
                subtitleDelayMs = 0L,
                activeSheet = CinemaSheet.NONE
            )
        }

        val mediaItem = buildMediaItem(uri, displayTitle, null, null)
        val factory = mediaSourceFactoryRef
        if (!pairedAudioUrl.isNullOrBlank() && factory != null) {
            val videoSource = factory.createMediaSource(mediaItem)
            val audioSource = factory.createMediaSource(MediaItem.fromUri(Uri.parse(pairedAudioUrl)))
            player.setMediaSource(MergingMediaSource(videoSource, audioSource), startPos)
        } else {
            player.setMediaItem(mediaItem, startPos)
        }
        player.prepare()
        player.playWhenReady = true
        persistCurrentProgress(force = true)
    }

    private fun applyStreamHeaders(
        userAgent: String?,
        url: String,
        refererUrl: String? = null,
        originUrl: String? = null,
        cookieHeader: String? = null
    ) {
        val factory = okHttpFactoryRef ?: return
        val resolvedUa = userAgent?.trim()?.takeIf { it.length >= 12 }
            ?: CinemaStreamExtractor.MOBILE_CHROME_UA
        factory.setUserAgent(resolvedUa)
        val headers = HashMap<String, String>(5)
        headers["User-Agent"] = resolvedUa
        if (!refererUrl.isNullOrBlank()) {
            headers["Referer"] = refererUrl
        } else if (url.contains("googlevideo.com", ignoreCase = true)) {
            headers["Referer"] = "https://www.youtube.com/"
        }
        if (!originUrl.isNullOrBlank()) {
            headers["Origin"] = originUrl
        } else if (url.contains("googlevideo.com", ignoreCase = true)) {
            headers["Origin"] = "https://www.youtube.com"
        }
        if (!cookieHeader.isNullOrBlank()) {
            headers["Cookie"] = cookieHeader
        }
        factory.setDefaultRequestProperties(headers)
    }

    private fun applyAdaptiveTrackCap(app: Context, selector: DefaultTrackSelector) {
        val params = selector.buildUponParameters()
        if (CinemaNetworkBooster.shouldCapMobileResolution(app)) {
            params.setMaxVideoSize(1280, 720)
        } else {
            params.clearVideoSizeConstraints()
        }
        selector.setParameters(params)
    }

    fun applyNetworkBoostMode(context: Context, mode: NetworkBoostMode) {
        CinemaNetworkBooster.setMode(context, mode)
        trackSelector?.let { applyAdaptiveTrackCap(context.applicationContext, it) }
        showToast("Network mode: ${mode.label}")
    }

    fun openExtractedStream(context: Context, stream: ExtractedStream) {
        val cookie = try {
            android.webkit.CookieManager.getInstance().getCookie(stream.streamUrl)
                ?: stream.refererUrl?.let { android.webkit.CookieManager.getInstance().getCookie(it) }
        } catch (_: Exception) {
            null
        }
        openVideo(
            context = context,
            uri = Uri.parse(stream.streamUrl),
            title = stream.title,
            sourceTag = stream.sourceHost.ifBlank { "Web Extract" },
            resumeFromSaved = false,
            streamUserAgent = stream.userAgent,
            refererUrl = stream.refererUrl,
            originUrl = stream.originUrl,
            cookieHeader = cookie
        )
    }

    private fun extractAndPlayWebPage(app: Context, pageUrl: String, titleHint: String?) {
        _uiState.update {
            it.copy(
                isResolvingStream = true,
                isWebTheaterMode = false,
                webTheaterUrl = null,
                webTheaterAutoExtract = false,
                lastFailedStreamUrl = null,
                errorMessage = null,
                activeSheet = CinemaSheet.NONE
            )
        }
        scope.launch {
            val extracted = CinemaStreamExtractor.extractFromPage(pageUrl, maxDepth = 2)
            if (extracted != null) {
                val finalExtracted = if (!titleHint.isNullOrBlank()) extracted.copy(title = titleHint) else extracted
                showToast("Stream found — launching Cinema…")
                openExtractedStream(app, finalExtracted)
            } else {
                // JS-rendered player (e.g., streambeta / JWPlayer / Video.js) → open live Web Sniffer with auto-handoff
                showToast("Auto-fetching player from site…")
                openYouTubeWebTheater(url = pageUrl, autoExtract = true)
            }
        }
    }

    fun openYouTubeWebTheater(url: String? = null, autoExtract: Boolean = false) {
        exoPlayer?.pause()
        val safeUrl = url?.trim()?.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
            ?: lastAttemptedYouTubeUrl
            ?: "https://m.youtube.com/"
        _uiState.update {
            it.copy(
                isResolvingStream = false,
                errorMessage = null,
                isWebTheaterMode = true,
                webTheaterUrl = safeUrl,
                webTheaterAutoExtract = autoExtract,
                activeSheet = CinemaSheet.NONE
            )
        }
    }

    fun closeWebTheater() {
        _uiState.update {
            it.copy(
                isWebTheaterMode = false,
                webTheaterUrl = null,
                webTheaterAutoExtract = false
            )
        }
    }

    private fun resolveAndPlayYouTubeUrl(app: Context, url: String, videoId: String, titleHint: String?) {
        lastAttemptedYouTubeUrl = url
        _uiState.update {
            it.copy(
                isResolvingStream = true,
                isWebTheaterMode = false,
                webTheaterUrl = null,
                lastFailedStreamUrl = null,
                errorMessage = null,
                activeSheet = CinemaSheet.NONE
            )
        }
        scope.launch {
            data class ResolvedVideoTarget(
                val streamUrl: String,
                val pairedAudioUrl: String?,
                val title: String,
                val userAgent: String
            )
            val resolved = withContext(Dispatchers.IO) {
                YouTubeGatewayClient.bindContext(app)
                val candidates = YouTubeGatewayClient.resolveStreamCandidates(videoId, wantVideo = true, maxHeight = 1080)
                val bestGateway = candidates.firstOrNull { it.pairedAudioUrl.isNullOrBlank() } ?: candidates.firstOrNull()
                if (bestGateway != null && bestGateway.streamUrl.startsWith("http")) {
                    ResolvedVideoTarget(
                        streamUrl = bestGateway.streamUrl,
                        pairedAudioUrl = bestGateway.pairedAudioUrl,
                        title = bestGateway.title,
                        userAgent = bestGateway.userAgent
                    )
                } else {
                    val ytdlpVid = SealYtDlpEngine.resolveVideoStreamFallback(app, url, maxHeight = 1080)
                    if (ytdlpVid != null && ytdlpVid.videoUrl.startsWith("http")) {
                        ResolvedVideoTarget(
                            streamUrl = ytdlpVid.videoUrl,
                            pairedAudioUrl = ytdlpVid.pairedAudioUrl,
                            title = ytdlpVid.title,
                            userAgent = ytdlpVid.userAgent
                        )
                    } else {
                        null
                    }
                }
            }
            if (resolved != null) {
                openVideo(
                    context = app,
                    uri = Uri.parse(resolved.streamUrl),
                    title = titleHint?.ifBlank { null } ?: resolved.title,
                    sourceTag = "YouTube",
                    resumeFromSaved = false,
                    pairedAudioUrl = resolved.pairedAudioUrl,
                    streamUserAgent = resolved.userAgent
                )
            } else {
                _uiState.update {
                    it.copy(
                        isResolvingStream = false,
                        lastFailedStreamUrl = url,
                        errorMessage = "Direct YouTube stream was blocked. Tap Web Theater for 100% transparent video-only playback."
                    )
                }
            }
        }
    }

    private fun buildMediaItem(
        uri: Uri,
        title: String,
        subUri: Uri?,
        subMime: String?
    ): MediaItem {
        val builder = MediaItem.Builder().setUri(uri)
        if (subUri != null && !subMime.isNullOrBlank()) {
            val subConfig = MediaItem.SubtitleConfiguration.Builder(subUri)
                .setMimeType(subMime)
                .setLanguage("und")
                .setLabel("External Subtitle")
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            builder.setSubtitleConfigurations(listOf(subConfig))
        }
        return builder.build()
    }

    fun playPauseToggle() {
        val player = exoPlayer ?: return
        if (player.isPlaying) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) {
                player.seekTo(0L)
            }
            player.play()
        }
    }

    fun play() {
        exoPlayer?.play()
    }

    fun pause() {
        exoPlayer?.pause()
    }

    fun seekTo(positionMs: Long) {
        val player = exoPlayer ?: return
        val dur = player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = positionMs.coerceIn(0L, dur)
        player.seekTo(target)
        _uiState.update { it.copy(positionMs = target) }
    }

    fun seekBy(deltaMs: Long) {
        val player = exoPlayer ?: return
        seekTo(player.currentPosition + deltaMs)
    }

    fun stepFrame(forward: Boolean) {
        val player = exoPlayer ?: return
        if (player.isPlaying) player.pause()
        val step = CinemaMath.frameStepMs(_uiState.value.codecStats.frameRate)
        val delta = if (forward) step else -step
        seekBy(delta)
        showToast(if (forward) "Next frame (+${step}ms)" else "Prev frame (-${step}ms)")
    }

    fun setPlaybackSpeed(speed: Float, persist: Boolean = true) {
        val safe = speed.coerceIn(0.25f, 4.0f)
        exoPlayer?.playbackParameters = PlaybackParameters(safe)
        _uiState.update { it.copy(playbackSpeed = safe) }
        if (persist) {
            appContext?.let { CinemaLibraryStore.savePreferredSpeed(it, safe) }
        }
    }

    fun cycleAspectMode() {
        val next = _uiState.value.aspectMode.next()
        setAspectMode(next)
        showToast("Aspect: ${next.label}")
    }

    fun setAspectMode(mode: CinemaAspectMode) {
        _uiState.update { it.copy(aspectMode = mode, zoomScale = 1.0f, panX = 0f, panY = 0f) }
        appContext?.let { CinemaLibraryStore.savePreferredAspect(it, mode) }
    }

    fun setZoomAndPan(scale: Float, panX: Float, panY: Float) {
        val clampedScale = scale.coerceIn(1.0f, 3.0f)
        val px = if (clampedScale <= 1.02f) 0f else panX
        val py = if (clampedScale <= 1.02f) 0f else panY
        _uiState.update { it.copy(zoomScale = clampedScale, panX = px, panY = py) }
    }

    fun setLocked(locked: Boolean) {
        _uiState.update {
            it.copy(isLocked = locked, activeSheet = if (locked) CinemaSheet.NONE else it.activeSheet)
        }
    }

    fun setInPip(inPip: Boolean) {
        _uiState.update {
            it.copy(isInPip = inPip, activeSheet = if (inPip) CinemaSheet.NONE else it.activeSheet)
        }
    }

    fun setGestureOverlay(overlay: CinemaGestureOverlay) {
        _uiState.update { it.copy(gestureOverlay = overlay) }
    }

    fun setActiveSheet(sheet: CinemaSheet) {
        _uiState.update { it.copy(activeSheet = sheet) }
    }

    fun toggleCodecStats() {
        _uiState.update { it.copy(showCodecStats = !it.showCodecStats) }
        if (_uiState.value.showCodecStats) refreshCodecStats()
    }

    fun setAbLoopPointA() {
        val pos = exoPlayer?.currentPosition ?: _uiState.value.positionMs
        _uiState.update { state ->
            val end = state.abLoopEndMs?.takeIf { it > pos + 300L }
            state.copy(abLoopStartMs = pos, abLoopEndMs = end)
        }
        showToast("Loop A set at ${CinemaMath.formatTimecode(pos)}")
    }

    fun setAbLoopPointB() {
        val pos = exoPlayer?.currentPosition ?: _uiState.value.positionMs
        val currentA = _uiState.value.abLoopStartMs ?: 0L
        if (pos <= currentA + 300L) {
            showToast("Point B must be after Point A")
            return
        }
        _uiState.update { it.copy(abLoopStartMs = currentA, abLoopEndMs = pos) }
        showToast("A-B Loop active: ${CinemaMath.formatTimecode(currentA)} -> ${CinemaMath.formatTimecode(pos)}")
    }

    fun clearAbLoop() {
        _uiState.update { it.copy(abLoopStartMs = null, abLoopEndMs = null) }
        showToast("A-B Loop cleared")
    }

    /** Sets unified volume/boost percent (0..200). 0..100 adjusts system stream volume; 101..200 drives LoudnessEnhancer. */
    fun applyUnifiedVolume(context: Context, percent: Int): Int {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val clamped = percent.coerceIn(0, 200)
        val (sysVol, boostMb) = CinemaMath.splitUnifiedVolume(clamped, maxVol)
        try {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, sysVol, 0)
        } catch (_: SecurityException) {}
        applyLoudnessGainMb(boostMb)
        val boostPct = if (clamped > 100) clamped else 100
        _uiState.update { it.copy(volumeBoostPercent = boostPct) }
        return clamped
    }

    fun readUnifiedVolumePercent(context: Context): Int {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
        val boostPct = _uiState.value.volumeBoostPercent
        return if (curVol >= maxVol && boostPct > 100) {
            boostPct
        } else {
            ((curVol.toFloat() / maxVol.toFloat()) * 100f).toInt().coerceIn(0, 100)
        }
    }

    fun setVolumeBoostPercent(percent: Int) {
        val clamped = percent.coerceIn(100, 200)
        val gainMb = (clamped - 100) * 10
        applyLoudnessGainMb(gainMb)
        _uiState.update { it.copy(volumeBoostPercent = clamped) }
    }

    private fun attachLoudnessEnhancer(audioSessionId: Int) {
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId == 0) return
        try {
            loudnessEnhancer?.release()
        } catch (_: Exception) {}
        loudnessEnhancer = try {
            LoudnessEnhancer(audioSessionId).apply {
                val gainMb = ((_uiState.value.volumeBoostPercent - 100).coerceAtLeast(0)) * 10
                setTargetGain(gainMb)
                enabled = gainMb > 0
            }
        } catch (e: Exception) {
            Log.w(TAG, "LoudnessEnhancer unavailable: ${e.message}")
            null
        }
    }

    private fun applyLoudnessGainMb(gainMb: Int) {
        val safeMb = gainMb.coerceIn(0, 1000)
        val sessionId = exoPlayer?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET
        if (loudnessEnhancer == null && sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId != 0) {
            attachLoudnessEnhancer(sessionId)
        }
        try {
            loudnessEnhancer?.setTargetGain(safeMb)
            loudnessEnhancer?.enabled = safeMb > 0
        } catch (_: Exception) {}
    }

    fun setSleepTimerMinutes(minutes: Int) {
        sleepJob?.cancel()
        if (minutes <= 0) {
            _uiState.update { it.copy(sleepTimerRemainingMs = 0L, sleepEndOfVideo = false) }
            showToast("Sleep timer off")
            return
        }
        val totalMs = minutes * 60_000L
        _uiState.update { it.copy(sleepTimerRemainingMs = totalMs, sleepEndOfVideo = false) }
        showToast("Sleep timer set for ${minutes}m")
        sleepJob = scope.launch {
            var remaining = totalMs
            while (remaining > 0L) {
                delay(1_000L)
                remaining = (remaining - 1_000L).coerceAtLeast(0L)
                _uiState.update { it.copy(sleepTimerRemainingMs = remaining) }
            }
            pause()
            showToast("Sleep timer finished — playback paused")
        }
    }

    fun setSleepEndOfVideo(enabled: Boolean) {
        sleepJob?.cancel()
        _uiState.update { it.copy(sleepTimerRemainingMs = 0L, sleepEndOfVideo = enabled) }
        showToast(if (enabled) "Will pause at end of video" else "Sleep timer off")
    }

    fun selectAudioTrack(option: CinemaTrackOption) {
        val selector = trackSelector ?: return
        val player = exoPlayer ?: return
        val groups = player.currentTracks.groups
        val group = groups.getOrNull(option.groupIndex) ?: return
        val params = selector.buildUponParameters()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, listOf(option.trackIndex)))
            .build()
        selector.setParameters(params)
        refreshTracks()
        showToast("Audio: ${option.label}")
    }

    fun selectSubtitleTrack(option: CinemaTrackOption) {
        val selector = trackSelector ?: return
        val player = exoPlayer ?: return
        if (option.isDisableOption) {
            externalTimedCues = emptyList()
            lastExoCueText = ""
            selector.setParameters(
                selector.buildUponParameters()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
            )
            _uiState.update { it.copy(activeSubtitleText = "", externalSubtitleName = null) }
            refreshTracks()
            showToast("Subtitles off")
            return
        }
        if (option.id == "external_parsed") {
            selector.setParameters(
                selector.buildUponParameters()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
            )
            refreshTracks()
            showToast("Subtitles: ${option.label}")
            return
        }
        externalTimedCues = emptyList()
        val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        selector.setParameters(
            selector.buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .addOverride(TrackSelectionOverride(group.mediaTrackGroup, listOf(option.trackIndex)))
                .build()
        )
        refreshTracks()
        showToast("Subtitles: ${option.label}")
    }

    /** Loads an external `.srt`, `.vtt`, or `.ass` file via SAF without losing current playback timestamp. */
    fun loadExternalSubtitle(context: Context, subUri: Uri) {
        val app = context.applicationContext
        val rawFileName = CinemaLibraryStore.resolveRawFileName(app, subUri, "External Subtitles.srt")
        val name = rawFileName.substringBeforeLast('.').ifBlank { rawFileName }
        val mime = CinemaMath.detectSubtitleMimeType(rawFileName)

        scope.launch {
            // Try fast in-memory SRT/VTT cue parsing first (enables exact millisecond subtitle delay slider!)
            val parsedCues = withContext(Dispatchers.IO) {
                try {
                    val text = app.contentResolver.openInputStream(subUri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (text.isNotBlank()) CinemaMath.parseSrtOrVtt(text) else emptyList()
                } catch (_: Exception) {
                    emptyList()
                }
            }
            if (parsedCues.isNotEmpty()) {
                externalTimedCues = parsedCues
                activeExternalSubUri = subUri
                activeExternalSubMime = mime
                trackSelector?.let { sel ->
                    sel.setParameters(sel.buildUponParameters().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build())
                }
                _uiState.update { it.copy(externalSubtitleName = name) }
                refreshTracks()
                showToast("Loaded $name (${parsedCues.size} cues)")
                return@launch
            }

            // Fallback to Media3 native ASS/SSA/TTML side-loading preserving exact playback position
            val player = exoPlayer ?: return@launch
            val mediaUri = activeMediaUri ?: return@launch
            val pos = player.currentPosition
            val wasPlaying = player.isPlaying
            val title = _uiState.value.currentVideo?.title ?: "Video"
            activeExternalSubUri = subUri
            activeExternalSubMime = mime
            externalTimedCues = emptyList()
            val item = buildMediaItem(mediaUri, title, subUri, mime)
            player.setMediaItem(item, pos)
            player.prepare()
            player.playWhenReady = wasPlaying
            trackSelector?.let { sel ->
                sel.setParameters(sel.buildUponParameters().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build())
            }
            _uiState.update { it.copy(externalSubtitleName = name) }
            showToast("Loaded external subtitle: $name")
        }
    }

    fun setSubtitleScale(scale: Float) {
        val safe = scale.coerceIn(0.75f, 1.75f)
        _uiState.update { it.copy(subtitleScale = safe) }
        appContext?.let { CinemaLibraryStore.saveSubtitleScale(it, safe) }
    }

    fun adjustSubtitleDelay(deltaMs: Long) {
        _uiState.update {
            val next = (it.subtitleDelayMs + deltaMs).coerceIn(-5_000L, 5_000L)
            it.copy(subtitleDelayMs = next)
        }
    }

    fun resetSubtitleDelay() {
        _uiState.update { it.copy(subtitleDelayMs = 0L) }
    }

    fun setSubtitleBgOpacity(opacity: Float) {
        val safe = opacity.coerceIn(0f, 0.95f)
        _uiState.update { it.copy(subtitleBgOpacity = safe) }
        appContext?.let { CinemaLibraryStore.saveSubtitleBgOpacity(it, safe) }
    }

    /** Captures a lossless PNG frame screenshot and saves it to Pictures/TigerBeatsCinema via MediaStore. */
    fun captureScreenshot(context: Context, surfaceView: SurfaceView?) {
        val app = context.applicationContext
        val title = _uiState.value.currentVideo?.title ?: "CinemaFrame"
        val posMs = exoPlayer?.currentPosition ?: _uiState.value.positionMs

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && surfaceView != null && surfaceView.width > 0 && surfaceView.height > 0) {
            val bmp = Bitmap.createBitmap(surfaceView.width, surfaceView.height, Bitmap.Config.ARGB_8888)
            try {
                PixelCopy.request(
                    surfaceView,
                    bmp,
                    { result ->
                        if (result == PixelCopy.SUCCESS) {
                            scope.launch {
                                val saved = withContext(Dispatchers.IO) { saveBitmapToPictures(app, bmp, title) }
                                bmp.recycle()
                                showToast(if (saved) "Screenshot saved to Pictures/TigerBeatsCinema" else "Could not save screenshot")
                            }
                        } else {
                            bmp.recycle()
                            captureFrameWithRetriever(app, posMs, title)
                        }
                    },
                    Handler(Looper.getMainLooper())
                )
                return
            } catch (_: Exception) {
                bmp.recycle()
            }
        }
        captureFrameWithRetriever(app, posMs, title)
    }

    private fun captureFrameWithRetriever(app: Context, posMs: Long, title: String) {
        val uri = activeMediaUri ?: run {
            showToast("Screenshot unavailable for this stream")
            return
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(app, uri)
                    val frame = retriever.getFrameAtTime(posMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    if (frame != null) {
                        val saved = saveBitmapToPictures(app, frame, title)
                        frame.recycle()
                        saved
                    } else {
                        false
                    }
                } catch (_: Exception) {
                    false
                } finally {
                    try { retriever.release() } catch (_: Exception) {}
                }
            }
            showToast(if (ok) "Screenshot saved to Pictures/TigerBeatsCinema" else "Screenshot unavailable on this stream")
        }
    }

    private fun saveBitmapToPictures(context: Context, bitmap: Bitmap, title: String): Boolean {
        val safeName = title.replace(Regex("[^A-Za-z0-9._-]"), "_").take(36).ifBlank { "Cinema" }
        val fileName = "${safeName}_${System.currentTimeMillis()}.png"
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/TigerBeatsCinema")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val inserted = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            resolver.openOutputStream(inserted)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            } ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(inserted, values, null, null)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Screenshot save failed: ${e.message}")
            false
        }
    }

    fun enterBackgroundAudioMode(context: Context) {
        val app = context.applicationContext
        _uiState.update { it.copy(isBackgroundAudio = true, activeSheet = CinemaSheet.NONE) }
        detachVideoSurface(null)
        CinemaBackgroundService.start(app)
        showToast("Background audio mode active")
    }

    fun exitBackgroundAudioMode(context: Context) {
        val app = context.applicationContext
        if (_uiState.value.isBackgroundAudio) {
            _uiState.update { it.copy(isBackgroundAudio = false) }
            CinemaBackgroundService.stop(app)
        }
    }

    fun closeCurrentVideo(context: Context) {
        persistCurrentProgress(force = true)
        exitBackgroundAudioMode(context)
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        activeMediaUri = null
        lastAttemptedYouTubeUrl = null
        externalTimedCues = emptyList()
        _uiState.update {
            it.copy(
                currentVideo = null,
                isPlaying = false,
                isBuffering = false,
                positionMs = 0L,
                durationMs = 0L,
                bufferedMs = 0L,
                abLoopStartMs = null,
                abLoopEndMs = null,
                activeSubtitleText = "",
                externalSubtitleName = null,
                isWebTheaterMode = false,
                webTheaterUrl = null,
                lastFailedStreamUrl = null,
                activeSheet = CinemaSheet.NONE,
                errorMessage = null
            )
        }
        refreshLibrary(context)
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun showToast(message: String) {
        toastJob?.cancel()
        _uiState.update { it.copy(toastMessage = message) }
        toastJob = scope.launch {
            delay(2_200L)
            _uiState.update { it.copy(toastMessage = null) }
        }
    }

    private fun refreshTracks() {
        val player = exoPlayer ?: return
        val groups = player.currentTracks.groups
        val audioList = ArrayList<CinemaTrackOption>()
        val subList = ArrayList<CinemaTrackOption>()
        val usingExternalParsed = externalTimedCues.isNotEmpty()
        var anySubSelected = usingExternalParsed

        for (gIdx in 0 until groups.size) {
            val group = groups[gIdx]
            when (group.type) {
                C.TRACK_TYPE_AUDIO -> {
                    for (tIdx in 0 until group.length) {
                        val fmt = group.getTrackFormat(tIdx)
                        val lang = fmt.language?.let { Locale.forLanguageTag(it).displayLanguage }?.ifBlank { "Track ${audioList.size + 1}" }
                            ?: "Track ${audioList.size + 1}"
                        val label = fmt.label?.takeIf { it.isNotBlank() } ?: lang
                        val ch = when (fmt.channelCount) {
                            1 -> "Mono"
                            2 -> "Stereo"
                            6 -> "5.1"
                            8 -> "7.1"
                            else -> if (fmt.channelCount > 0) "${fmt.channelCount}ch" else ""
                        }
                        val codec = fmt.sampleMimeType?.substringAfter('/')?.uppercase(Locale.ROOT).orEmpty()
                        val sr = if (fmt.sampleRate > 0) "${fmt.sampleRate / 1000}kHz" else ""
                        val detail = listOf(codec, ch, sr).filter { it.isNotEmpty() }.joinToString(" · ")
                        audioList.add(
                            CinemaTrackOption(
                                id = "a_${gIdx}_$tIdx",
                                groupIndex = gIdx,
                                trackIndex = tIdx,
                                label = label,
                                detail = detail,
                                selected = group.isTrackSelected(tIdx)
                            )
                        )
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    for (tIdx in 0 until group.length) {
                        val fmt = group.getTrackFormat(tIdx)
                        val lang = fmt.language?.let { Locale.forLanguageTag(it).displayLanguage }?.ifBlank { "Subtitle ${subList.size + 1}" }
                            ?: "Subtitle ${subList.size + 1}"
                        val label = fmt.label?.takeIf { it.isNotBlank() } ?: lang
                        val sel = !usingExternalParsed && group.isTrackSelected(tIdx)
                        if (sel) anySubSelected = true
                        subList.add(
                            CinemaTrackOption(
                                id = "s_${gIdx}_$tIdx",
                                groupIndex = gIdx,
                                trackIndex = tIdx,
                                label = label,
                                detail = fmt.sampleMimeType?.substringAfter('/')?.uppercase(Locale.ROOT).orEmpty(),
                                selected = sel
                            )
                        )
                    }
                }
            }
        }
        val extName = _uiState.value.externalSubtitleName
        if (usingExternalParsed && !extName.isNullOrBlank()) {
            subList.add(
                0,
                CinemaTrackOption(
                    id = "external_parsed",
                    groupIndex = -1,
                    trackIndex = -1,
                    label = extName,
                    detail = "External (${externalTimedCues.size} cues)",
                    selected = true
                )
            )
        }
        subList.add(
            0,
            CinemaTrackOption(
                id = "sub_off",
                groupIndex = -1,
                trackIndex = -1,
                label = "Off",
                detail = "Disable captions",
                selected = !anySubSelected,
                isDisableOption = true
            )
        )
        _uiState.update { it.copy(audioTracks = audioList, subtitleTracks = subList) }
    }

    private fun refreshCodecStats() {
        val player = exoPlayer ?: return
        val vf = player.videoFormat
        val af = player.audioFormat
        val counters = player.videoDecoderCounters
        val res = if (vf != null && vf.width > 0 && vf.height > 0) "${vf.width}×${vf.height}" else "—"
        val vCodec = vf?.sampleMimeType?.substringAfter('/')?.uppercase(Locale.ROOT) ?: "—"
        val aCodec = af?.sampleMimeType?.substringAfter('/')?.uppercase(Locale.ROOT) ?: "—"
        val fps = vf?.frameRate?.takeIf { it > 0f } ?: 0f
        val vBitrate = if ((vf?.bitrate ?: 0) > 0) vf!!.bitrate / 1000 else 0
        val aBitrate = if ((af?.bitrate ?: 0) > 0) af!!.bitrate / 1000 else 0
        val bufferAhead = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0L)
        val decoderType = if (vf?.codecs?.contains("av01", true) == true && Build.VERSION.SDK_INT < 33) {
            "Media3 Software/Hybrid"
        } else {
            "Media3 Hardware"
        }

        _uiState.update {
            it.copy(
                codecStats = CinemaCodecStats(
                    videoCodec = vCodec,
                    audioCodec = aCodec,
                    resolution = res,
                    frameRate = fps,
                    videoBitrateKbps = vBitrate,
                    audioBitrateKbps = aBitrate,
                    audioSampleRateHz = af?.sampleRate?.takeIf { s -> s > 0 } ?: 0,
                    audioChannels = af?.channelCount?.takeIf { c -> c > 0 } ?: 0,
                    decoderName = decoderType,
                    droppedFrames = counters?.droppedBufferCount ?: 0,
                    bufferAheadMs = bufferAhead
                )
            )
        }
    }

    private fun startPollingLoop() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (true) {
                val player = exoPlayer
                if (player != null && _uiState.value.currentVideo != null) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    val dur = player.duration.takeIf { it > 0L } ?: 0L
                    val buf = player.bufferedPosition.coerceAtLeast(0L)
                    val state = _uiState.value

                    // Enforce A-B loop with crisp precision
                    if (CinemaMath.shouldLoopBackToA(pos, state.abLoopStartMs, state.abLoopEndMs)) {
                        player.seekTo(state.abLoopStartMs!!)
                    }

                    // Sync external SRT/VTT subtitles with exact delay offset
                    val subText = if (externalTimedCues.isNotEmpty()) {
                        CinemaMath.findActiveCueText(externalTimedCues, pos, state.subtitleDelayMs)
                    } else {
                        lastExoCueText
                    }

                    _uiState.update {
                        it.copy(
                            positionMs = pos,
                            durationMs = dur,
                            bufferedMs = buf,
                            activeSubtitleText = subText,
                            currentVideo = it.currentVideo?.copy(durationMs = if (dur > 0L) dur else it.currentVideo.durationMs, positionMs = pos)
                        )
                    }
                    if (state.showCodecStats) {
                        refreshCodecStats()
                    }
                    val now = System.currentTimeMillis()
                    if (player.isPlaying && now - lastSavedProgressMs >= 5_000L) {
                        persistCurrentProgress()
                    }
                }
                delay(200L)
            }
        }
    }

    fun persistCurrentProgress(force: Boolean = false) {
        val app = appContext ?: return
        val current = _uiState.value.currentVideo ?: return
        val player = exoPlayer
        val pos = player?.currentPosition?.coerceAtLeast(0L) ?: current.positionMs
        val dur = player?.duration?.takeIf { it > 0L } ?: current.durationMs
        if (!force && pos < 1_000L && dur <= 0L) return
        lastSavedProgressMs = System.currentTimeMillis()
        val updated = current.copy(positionMs = pos, durationMs = dur)
        scope.launch(Dispatchers.IO) {
            val refreshed = CinemaLibraryStore.saveWatchProgress(app, updated)
            _uiState.update { it.copy(recentVideos = refreshed) }
        }
    }

    private fun refreshBackgroundNotificationIfActive() {
        val app = appContext ?: return
        if (_uiState.value.isBackgroundAudio) {
            CinemaBackgroundService.refreshNotification(app)
        }
    }
}
