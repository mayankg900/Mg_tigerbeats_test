package com.example.cinema

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Real-time GPU Video Enhance Modes for MGarmac-o Video Engine.
 *
 * Uses a single-pass OpenGL ES 2.0 OES external-texture fragment shader so ExoPlayer
 * decodes directly into GPU memory (zero CPU copy, zero pause, works on local + streaming).
 *
 * Note on hardware realism:
 * - Truly runs: adaptive CAS-style edge sharpening (anti-ringing), edge-preserving bilateral
 *   denoise/de-blocking, ACES-inspired filmic HDR tone mapping, skin-tone protected vibrance,
 *   S-curve contrast, subtle white-balance normalization, and live split-screen compare.
 * - Does not claim fake neural 4K upscaling, optical-flow 30->60fps frame synthesis, or gyro
 *   stabilization without dedicated NPU models / multi-frame lookahead buffers.
 */
enum class VideoEnhanceMode(
    val id: String,
    val label: String,
    val toastLabel: String,
    val sharpness: Float,
    val denoise: Float,
    val hdrStrength: Float,
    val vibrance: Float,
    val contrast: Float,
    val warmth: Float,
    val summary: String
) {
    BALANCED(
        id = "balanced",
        label = "Balanced",
        toastLabel = "Balanced Mode",
        sharpness = 0.34f,
        denoise = 0.24f,
        hdrStrength = 0.30f,
        vibrance = 0.08f,
        contrast = 1.045f,
        warmth = 0.010f,
        summary = "Battery-saving crisp edges, light denoise & subtle HDR lift"
    ),
    CINEMATIC(
        id = "cinematic",
        label = "Cinematic",
        toastLabel = "Cinematic Mode",
        sharpness = 0.58f,
        denoise = 0.46f,
        hdrStrength = 0.62f,
        vibrance = 0.15f,
        contrast = 1.09f,
        warmth = 0.022f,
        summary = "Best quality · ACES HDR tone mapping, +15% skin-safe vibrance & deblock"
    ),
    ULTRA(
        id = "ultra",
        label = "Ultra",
        toastLabel = "Ultra Mode",
        sharpness = 0.86f,
        denoise = 0.66f,
        hdrStrength = 0.84f,
        vibrance = 0.20f,
        contrast = 1.14f,
        warmth = 0.016f,
        summary = "Max GPU edge sharpening, deep HDR blacks & full artifact smoothing"
    );

    companion object {
        fun fromId(id: String?): VideoEnhanceMode =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: CINEMATIC
    }
}

data class VideoEnhanceState(
    val enabled: Boolean = false,
    val mode: VideoEnhanceMode = VideoEnhanceMode.CINEMATIC,
    /** Null = comparison off; 0f..1f = split divider position (left=Original, right=Enhanced). */
    val compareSplitX: Float? = null,
    val isComparing: Boolean = false
)

object VideoEnhancerEngine {
    private const val PREFS_NAME = "tigerbeats_video_enhance_prefs"
    private const val KEY_ENABLED = "enhance_enabled"
    private const val KEY_MODE = "enhance_mode"

    private val _state = MutableStateFlow(VideoEnhanceState())
    val state: StateFlow<VideoEnhanceState> = _state.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context): VideoEnhanceState {
        if (!loaded) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val enabled = prefs.getBoolean(KEY_ENABLED, false)
            val mode = VideoEnhanceMode.fromId(prefs.getString(KEY_MODE, VideoEnhanceMode.CINEMATIC.id))
            _state.value = VideoEnhanceState(enabled = enabled, mode = mode)
            loaded = true
        }
        return _state.value
    }

    fun setEnabled(context: Context, enabled: Boolean): String {
        ensureLoaded(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
        _state.update { it.copy(enabled = enabled, compareSplitX = null, isComparing = false) }
        val mode = _state.value.mode
        return if (enabled) "MGarmac-o Enhance ON - ${mode.toastLabel}" else "MGarmac-o Enhance OFF"
    }

    fun toggle(context: Context): String {
        val cur = ensureLoaded(context)
        return setEnabled(context, !cur.enabled)
    }

    fun setMode(context: Context, mode: VideoEnhanceMode): String {
        ensureLoaded(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, mode.id)
            .putBoolean(KEY_ENABLED, true)
            .apply()
        _state.update { it.copy(enabled = true, mode = mode) }
        return "MGarmac-o Enhance ON - ${mode.toastLabel}"
    }

    fun setComparing(comparing: Boolean, splitX: Float = 0.5f) {
        _state.update {
            it.copy(
                isComparing = comparing,
                compareSplitX = if (comparing) splitX.coerceIn(0.05f, 0.95f) else null
            )
        }
    }

    fun updateCompareSplit(splitX: Float) {
        _state.update {
            it.copy(
                isComparing = true,
                compareSplitX = splitX.coerceIn(0.05f, 0.95f)
            )
        }
    }
}

/**
 * Hardware-accelerated GLSurfaceView rendering ExoPlayer's decoded frames through a
 * real-time OpenGL ES fragment shader without pausing playback or copying frames to CPU.
 */
class VideoEnhancerGLSurfaceView(
    context: Context,
    private val onDecoderSurfaceReady: (Surface) -> Unit,
    private val onDecoderSurfaceReleased: (Surface) -> Unit
) : GLSurfaceView(context) {

    private val enhancerRenderer: VideoEnhancerRenderer

    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = true
        enhancerRenderer = VideoEnhancerRenderer(
            onRequestRender = { requestRender() },
            onSurfaceCreated = onDecoderSurfaceReady,
            onSurfaceReleased = onDecoderSurfaceReleased
        )
        setRenderer(enhancerRenderer)
        // Only render when a new video frame arrives or shader parameters change (battery-friendly!)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun applyState(state: VideoEnhanceState, videoWidth: Int, videoHeight: Int) {
        enhancerRenderer.updateParams(state, videoWidth, videoHeight)
        requestRender()
    }

    fun releaseResources() {
        queueEvent { enhancerRenderer.release() }
    }

    override fun onDetachedFromWindow() {
        releaseResources()
        super.onDetachedFromWindow()
    }
}

private class VideoEnhancerRenderer(
    private val onRequestRender: () -> Unit,
    private val onSurfaceCreated: (Surface) -> Unit,
    private val onSurfaceReleased: (Surface) -> Unit
) : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    private var programId = 0
    private var textureId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var decoderSurface: Surface? = null

    @Volatile private var frameAvailable = false
    @Volatile private var enhanceState = VideoEnhanceState()
    @Volatile private var texelW = 1f / 1280f
    @Volatile private var texelH = 1f / 720f

    private val stMatrix = FloatArray(16)
    private var uTexMatrixLoc = 0
    private var uTexelSizeLoc = 0
    private var uEnabledLoc = 0
    private var uSharpnessLoc = 0
    private var uDenoiseLoc = 0
    private var uHdrLoc = 0
    private var uVibranceLoc = 0
    private var uContrastLoc = 0
    private var uWarmthLoc = 0
    private var uSplitXLoc = 0
    private var aPositionLoc = 0
    private var aTexCoordLoc = 0

    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_VERTICES.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(QUAD_VERTICES); position(0) }

    private val texBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_TEX_COORDS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(QUAD_TEX_COORDS); position(0) }

    fun updateParams(state: VideoEnhanceState, videoWidth: Int, videoHeight: Int) {
        enhanceState = state
        if (videoWidth > 0 && videoHeight > 0) {
            texelW = (1f / videoWidth.toFloat()).coerceIn(1f / 3840f, 1f / 320f)
            texelH = (1f / videoHeight.toFloat()).coerceIn(1f / 2160f, 1f / 240f)
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        Matrix.setIdentityM(stMatrix, 0)
        GLES20.glClearColor(0f, 0f, 0f, 1f)

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        programId = GLES20.glCreateProgram().also { prog ->
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
        }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)

        aPositionLoc = GLES20.glGetAttribLocation(programId, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")
        uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        uTexelSizeLoc = GLES20.glGetUniformLocation(programId, "uTexelSize")
        uEnabledLoc = GLES20.glGetUniformLocation(programId, "uEnabled")
        uSharpnessLoc = GLES20.glGetUniformLocation(programId, "uSharpness")
        uDenoiseLoc = GLES20.glGetUniformLocation(programId, "uDenoise")
        uHdrLoc = GLES20.glGetUniformLocation(programId, "uHdrStrength")
        uVibranceLoc = GLES20.glGetUniformLocation(programId, "uVibrance")
        uContrastLoc = GLES20.glGetUniformLocation(programId, "uContrast")
        uWarmthLoc = GLES20.glGetUniformLocation(programId, "uWarmth")
        uSplitXLoc = GLES20.glGetUniformLocation(programId, "uSplitX")

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        textureId = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        releaseSurfaceOnly()
        val st = SurfaceTexture(textureId)
        st.setOnFrameAvailableListener(this)
        val surf = Surface(st)
        surfaceTexture = st
        decoderSurface = surf
        onSurfaceCreated(surf)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) {
        frameAvailable = true
        onRequestRender()
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = surfaceTexture
        if (st != null && frameAvailable) {
            frameAvailable = false
            try {
                st.updateTexImage()
                st.getTransformMatrix(stMatrix)
            } catch (_: Throwable) {}
        }

        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (programId == 0) return

        val s = enhanceState
        val m = s.mode

        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, stMatrix, 0)
        GLES20.glUniform2f(uTexelSizeLoc, texelW, texelH)
        GLES20.glUniform1f(uEnabledLoc, if (s.enabled) 1f else 0f)
        GLES20.glUniform1f(uSharpnessLoc, m.sharpness)
        GLES20.glUniform1f(uDenoiseLoc, m.denoise)
        GLES20.glUniform1f(uHdrLoc, m.hdrStrength)
        GLES20.glUniform1f(uVibranceLoc, m.vibrance)
        GLES20.glUniform1f(uContrastLoc, m.contrast)
        GLES20.glUniform1f(uWarmthLoc, m.warmth)
        GLES20.glUniform1f(uSplitXLoc, s.compareSplitX ?: -1f)

        GLES20.glEnableVertexAttribArray(aPositionLoc)
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)
        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, texBuffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)
    }

    fun release() {
        releaseSurfaceOnly()
        if (textureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
        if (programId != 0) {
            GLES20.glDeleteProgram(programId)
            programId = 0
        }
    }

    private fun releaseSurfaceOnly() {
        decoderSurface?.let { surf ->
            onSurfaceReleased(surf)
            try { surf.release() } catch (_: Throwable) {}
        }
        decoderSurface = null
        surfaceTexture?.let { st ->
            st.setOnFrameAvailableListener(null)
            try { st.release() } catch (_: Throwable) {}
        }
        surfaceTexture = null
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        return shader
    }

    companion object {
        private val QUAD_VERTICES = floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f, 1f,
            1f, 1f
        )
        private val QUAD_TEX_COORDS = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )

        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            varying vec2 vScreenX;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTexMatrix * aTexCoord).xy;
                vScreenX = vec2(aTexCoord.x, 0.0);
            }
        """

        // Single-pass GPU pipeline: Bilateral Denoise/Deblock + CAS Adaptive Sharpening +
        // ACES-inspired HDR Tone Mapping + Skin-Safe Vibrance + Contrast + White Balance + Split Compare
        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            varying vec2 vScreenX;
            uniform samplerExternalOES sTexture;
            uniform vec2 uTexelSize;
            uniform float uEnabled;
            uniform float uSharpness;
            uniform float uDenoise;
            uniform float uHdrStrength;
            uniform float uVibrance;
            uniform float uContrast;
            uniform float uWarmth;
            uniform float uSplitX;

            float luma(vec3 c) {
                return dot(c, vec3(0.2126, 0.7152, 0.0722));
            }

            vec3 acesFilmic(vec3 x) {
                float a = 2.51;
                float b = 0.03;
                float c = 2.43;
                float d = 0.59;
                float e = 0.14;
                return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
            }

            void main() {
                vec3 orig = texture2D(sTexture, vTexCoord).rgb;

                // Split-screen comparison divider (left = Original, right = Enhanced)
                if (uSplitX > 0.0) {
                    float dist = abs(vScreenX.x - uSplitX);
                    if (dist < 0.0035) {
                        gl_FragColor = vec4(0.22, 0.85, 1.0, 1.0);
                        return;
                    }
                    if (vScreenX.x < uSplitX) {
                        gl_FragColor = vec4(orig, 1.0);
                        return;
                    }
                }

                if (uEnabled < 0.5) {
                    gl_FragColor = vec4(orig, 1.0);
                    return;
                }

                // 4-tap neighbor sampling for bilateral denoise/deblock + CAS super-res sharpening
                vec3 n = texture2D(sTexture, vTexCoord + vec2(0.0, -uTexelSize.y)).rgb;
                vec3 s = texture2D(sTexture, vTexCoord + vec2(0.0, uTexelSize.y)).rgb;
                vec3 e = texture2D(sTexture, vTexCoord + vec2(uTexelSize.x, 0.0)).rgb;
                vec3 w = texture2D(sTexture, vTexCoord + vec2(-uTexelSize.x, 0.0)).rgb;

                // Edge-preserving bilateral weight (smooths flat grain/blocks, preserves sharp edges)
                float cL = luma(orig);
                float wn = exp(-abs(luma(n) - cL) * 18.0);
                float ws = exp(-abs(luma(s) - cL) * 18.0);
                float we = exp(-abs(luma(e) - cL) * 18.0);
                float ww = exp(-abs(luma(w) - cL) * 18.0);
                float wSum = 1.0 + wn + ws + we + ww;
                vec3 denoised = (orig + n * wn + s * ws + e * we + w * ww) / wSum;
                vec3 base = mix(orig, denoised, uDenoise * 0.65);

                // Adaptive CAS-style edge sharpening with anti-ringing local clamp
                vec3 minRGB = min(min(min(n, s), min(e, w)), base);
                vec3 maxRGB = max(max(max(n, s), max(e, w)), base);
                vec3 blur = (n + s + e + w) * 0.25;
                vec3 detail = base - blur;
                float edgeMask = smoothstep(0.012, 0.14, abs(cL - luma(blur)));
                vec3 sharpened = clamp(base + detail * (uSharpness * 1.45 * edgeMask), minRGB, maxRGB);

                // Auto HDR tone mapping (shadow detail lift + smooth highlight rolloff)
                vec3 lifted = pow(max(sharpened, vec3(0.0)), vec3(mix(1.0, 0.88, uHdrStrength)));
                vec3 hdr = acesFilmic(lifted * mix(1.0, 1.24, uHdrStrength));
                vec3 col = mix(sharpened, hdr, uHdrStrength * 0.72);

                // Contrast S-curve anchored around mid-grey
                col = clamp((col - 0.5) * uContrast + 0.5, 0.0, 1.0);

                // Subtle white-balance normalization
                col = clamp(col * vec3(1.0 + uWarmth, 1.0, 1.0 - uWarmth * 0.85), 0.0, 1.0);

                // Skin-tone protected vibrance boost
                float lum = luma(col);
                float maxC = max(max(col.r, col.g), col.b);
                float minC = min(min(col.r, col.g), col.b);
                float sat = maxC - minC;
                float skinProtect = 1.0 - clamp((col.r - col.b) * 1.8 * step(col.g, col.r), 0.0, 0.65);
                float vibBoost = uVibrance * (1.0 - sat) * skinProtect;
                col = clamp(mix(vec3(lum), col, 1.0 + vibBoost), 0.0, 1.0);

                gl_FragColor = vec4(col, 1.0);
            }
        """
    }
}
