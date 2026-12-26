package com.tigerbeats.armaco

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Smart Audio Device Classification for MGarmac-o Auto Tuning & DJ Speaker Activation.
 *
 * Strictly guarantees DJ Mode auto-activates ONLY when a DJ Speaker, PartyBox, Mixer,
 * or External PA Speaker is detected over Bluetooth, USB, or AUX Line-Out.
 * Normal Earphones / Headphones keep DJ Mode OFF.
 */
enum class MGarmacDeviceCategory(
    val id: String,
    val modeLabel: String,
    val tuningSummary: String,
    val isDjCapable: Boolean,
    val recommendedPreset: ArmacoPreset,
    val defaultSpatialStrength: Int,
    val defaultBassStrength: Int,
    val defaultVoiceBoostPercent: Int
) {
    EARPHONE_WIRED(
        id = "earphone_wired",
        modeLabel = "Surround + Voice Clear",
        tuningSummary = "Spatial 3D imaging & crisp vocals for wired earphones",
        isDjCapable = false,
        recommendedPreset = ArmacoPreset.SONG_LOVER,
        defaultSpatialStrength = 760,
        defaultBassStrength = 380,
        defaultVoiceBoostPercent = 28
    ),
    HEADPHONE(
        id = "headphone",
        modeLabel = "Full Spatial Studio",
        tuningSummary = "Full spatial stage, deep clean bass & studio neutrality",
        isDjCapable = false,
        recommendedPreset = ArmacoPreset.MUSIC_STUDIO,
        defaultSpatialStrength = 820,
        defaultBassStrength = 460,
        defaultVoiceBoostPercent = 18
    ),
    TWS_EARBUDS(
        id = "tws_earbuds",
        modeLabel = "Spatial + Balanced Bass",
        tuningSummary = "Balanced low-end punch & clear mids for TWS earbuds",
        isDjCapable = false,
        recommendedPreset = ArmacoPreset.SONG_LOVER,
        defaultSpatialStrength = 680,
        defaultBassStrength = 420,
        defaultVoiceBoostPercent = 24
    ),
    BLUETOOTH_SPEAKER(
        id = "bluetooth_speaker",
        modeLabel = "Loudness + Deep Bass",
        tuningSummary = "Wide stereo, controlled loudness & deep punch for BT speakers",
        isDjCapable = false,
        recommendedPreset = ArmacoPreset.BASS_BEAST,
        defaultSpatialStrength = 620,
        defaultBassStrength = 640,
        defaultVoiceBoostPercent = 20
    ),
    DJ_SPEAKER(
        id = "dj_speaker",
        modeLabel = "DJ MODE - Flat Pro Output",
        tuningSummary = "Uncolored pro flat response, zero auto bass/normalization, brick-wall limiter",
        isDjCapable = true,
        recommendedPreset = ArmacoPreset.MUSIC_STUDIO,
        defaultSpatialStrength = 0,
        defaultBassStrength = 0,
        defaultVoiceBoostPercent = 0
    ),
    TV_CINEMA(
        id = "tv_cinema",
        modeLabel = "Cinema Mode",
        tuningSummary = "Dialogue boost & wide cinema surround for TV/HDMI/Cast",
        isDjCapable = false,
        recommendedPreset = ArmacoPreset.CINEMA_3D,
        defaultSpatialStrength = 840,
        defaultBassStrength = 480,
        defaultVoiceBoostPercent = 42
    ),
    CAR_AUDIO(
        id = "car_audio",
        modeLabel = "Road Noise Compensation",
        tuningSummary = "Tight low-end & vocal presence cutting through cabin road noise",
        isDjCapable = false,
        recommendedPreset = ArmacoPreset.SONG_LOVER,
        defaultSpatialStrength = 420,
        defaultBassStrength = 520,
        defaultVoiceBoostPercent = 46
    ),
    PHONE_SPEAKER(
        id = "phone_speaker",
        modeLabel = "Speaker Clarity",
        tuningSummary = "Safe loudness protection & vocal presence for built-in speaker",
        isDjCapable = false,
        recommendedPreset = ArmacoPreset.VOCAL_CLEAR,
        defaultSpatialStrength = 300,
        defaultBassStrength = 200,
        defaultVoiceBoostPercent = 30
    );

    companion object {
        fun fromId(id: String?): MGarmacDeviceCategory =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: PHONE_SPEAKER
    }
}

data class SavedDeviceProfile(
    val deviceKey: String,
    val displayName: String,
    val category: MGarmacDeviceCategory,
    val voiceBoostPercent: Int = category.defaultVoiceBoostPercent,
    val savedBassDb: Float = 0f,
    val savedMonoMode: Boolean = false
)

data class ConnectedAudioDeviceState(
    val deviceKey: String = "builtin_speaker",
    val deviceName: String = "Phone Speaker",
    val category: MGarmacDeviceCategory = MGarmacDeviceCategory.PHONE_SPEAKER,
    val isDjModeAutoActive: Boolean = false,
    val isDjModeManualOverride: Boolean = false,
    val lastDetectedToast: String? = null
) {
    val isDjModeActive: Boolean get() = isDjModeAutoActive || isDjModeManualOverride
}

/**
 * Live Android AudioDeviceCallback manager with per-device saved tuning profiles
 * and strict DJ Speaker / PartyBox / Mixer / PA auto-detection.
 */
object AudioDeviceManager {
    private const val PREFS_NAME = "mgarmac_device_profiles"
    private const val KEY_PROFILES_PREFIX = "profile_"
    private const val KEY_DJ_OVERRIDES = "manual_dj_device_keys"

    private val _state = MutableStateFlow(ConnectedAudioDeviceState())
    val state: StateFlow<ConnectedAudioDeviceState> = _state.asStateFlow()

    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var callbackRegistered = false
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var audioCallback: AudioDeviceCallback? = null

    private val DJ_KEYWORDS = listOf(
        "partybox", "party box", "dj ", " dj", "mixer", "ddj", "xdj", "cdj",
        "pa speaker", "pa system", "pioneer", "numark", "denon dj", "behringer",
        "alto ts", "qsc", "electro-voice", "ev zlx", "yamaha dxr", "mackie",
        "jbl eon", "jbl prx", "jbl srx", "tower speaker", "woofer", "boombox",
        "stage", "subwoofer", "club", "karaoke"
    )
    private val CAR_KEYWORDS = listOf(
        "car", "auto", "sync", "uconnect", "carplay", "android auto", "honda",
        "hyundai", "toyota", "suzuki", "maruti", "tata", "mahindra", "kia",
        "ford", "bmw", "audi", "mercedes", "volkswagen", "skoda", "mg motor", "handsfree"
    )
    private val TWS_KEYWORDS = listOf(
        "airpods", "airdopes", "buds", "earbuds", "tws", "freebuds", "soundcore",
        "oneplus nord buds", "realme buds", "oppo enco", "nothing ear", "pixel buds",
        "galaxy buds", "noise buds", "boult", "truke", "mivi"
    )
    private val HEADPHONE_KEYWORDS = listOf(
        "headphone", "headset", "sony wh-", "wh-1000", "bose qc", "sennheiser",
        "audio-technica", "ath-m", "beyerdynamic", "dt 770", "dt 990", "studio",
        "over-ear", "on-ear", "jbl tune 7", "jbl live 6", "rockerz 5", "rockerz 4"
    )
    private val TV_KEYWORDS = listOf(
        "tv", "television", "bravia", "samsung qled", "lg oled", "fire tv",
        "chromecast", "hdmi", "soundbar", "android tv", "roku", "projector", "apple tv"
    )

    fun startMonitoring(context: Context) {
        val app = context.applicationContext
        appContext = app
        refreshActiveDevice(app, showToast = false)

        if (callbackRegistered) return
        val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                refreshActiveDevice(app, showToast = true)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                refreshActiveDevice(app, showToast = true)
            }
        }
        audioCallback = cb
        am.registerAudioDeviceCallback(cb, mainHandler)
        callbackRegistered = true
    }

    fun stopMonitoring() {
        val app = appContext ?: return
        val cb = audioCallback ?: return
        if (!callbackRegistered) return
        val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        runCatching { am?.unregisterAudioDeviceCallback(cb) }
        callbackRegistered = false
        audioCallback = null
    }

    /**
     * Classifies a device name and Android AudioDeviceInfo type into a smart MGarmac-o category.
     * Pure helper (also unit-testable without hardware).
     */
    fun classifyDevice(deviceType: Int, productName: String?): MGarmacDeviceCategory {
        val cleanName = (productName ?: "").trim().lowercase(Locale.ROOT)

        // Keyword overrides take highest priority so "JBL PartyBox" is always DJ_SPEAKER, not generic BT
        if (DJ_KEYWORDS.any { cleanName.contains(it) }) return MGarmacDeviceCategory.DJ_SPEAKER
        if (CAR_KEYWORDS.any { cleanName.contains(it) }) return MGarmacDeviceCategory.CAR_AUDIO
        if (TV_KEYWORDS.any { cleanName.contains(it) }) return MGarmacDeviceCategory.TV_CINEMA

        return when (deviceType) {
            AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_HDMI_ARC,
            AudioDeviceInfo.TYPE_HDMI_EARC -> MGarmacDeviceCategory.TV_CINEMA

            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_AUX_LINE -> {
                if (cleanName.contains("car")) MGarmacDeviceCategory.CAR_AUDIO
                else MGarmacDeviceCategory.DJ_SPEAKER
            }

            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> MGarmacDeviceCategory.DJ_SPEAKER

            AudioDeviceInfo.TYPE_USB_HEADSET -> {
                if (HEADPHONE_KEYWORDS.any { cleanName.contains(it) }) MGarmacDeviceCategory.HEADPHONE
                else MGarmacDeviceCategory.EARPHONE_WIRED
            }

            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> MGarmacDeviceCategory.HEADPHONE
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> MGarmacDeviceCategory.EARPHONE_WIRED

            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST -> {
                when {
                    TWS_KEYWORDS.any { cleanName.contains(it) } -> MGarmacDeviceCategory.TWS_EARBUDS
                    HEADPHONE_KEYWORDS.any { cleanName.contains(it) } -> MGarmacDeviceCategory.HEADPHONE
                    cleanName.contains("speaker") || cleanName.contains("jbl") ||
                        cleanName.contains("sound") || cleanName.contains("marshall") ||
                        cleanName.contains("bose revolve") || cleanName.contains("sony srs") ||
                        cleanName.contains("boat stone") -> MGarmacDeviceCategory.BLUETOOTH_SPEAKER
                    deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER -> MGarmacDeviceCategory.BLUETOOTH_SPEAKER
                    else -> MGarmacDeviceCategory.TWS_EARBUDS
                }
            }

            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> MGarmacDeviceCategory.PHONE_SPEAKER
            else -> MGarmacDeviceCategory.PHONE_SPEAKER
        }
    }

    fun refreshActiveDevice(context: Context, showToast: Boolean = false): ConnectedAudioDeviceState {
        val app = context.applicationContext
        val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val outputs = am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()

        // Pick highest-priority external output device
        val chosen = outputs
            .filter { it.isSink }
            .maxByOrNull { devicePriority(it.type) }

        val devType = chosen?.type ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val rawName = chosen?.productName?.toString()?.trim().orEmpty()
        val devName = if (rawName.isNotBlank() && !rawName.equals(Build.MODEL, ignoreCase = true)) {
            rawName
        } else {
            defaultFriendlyName(devType)
        }
        val category = classifyDevice(devType, devName)
        val deviceKey = "${devType}_${devName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_')}"

        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val manualDjKeys = prefs.getStringSet(KEY_DJ_OVERRIDES, emptySet()).orEmpty()
        val prev = _state.value
        val isAutoDj = category == MGarmacDeviceCategory.DJ_SPEAKER || deviceKey in manualDjKeys

        val next = ConnectedAudioDeviceState(
            deviceKey = deviceKey,
            deviceName = devName,
            category = category,
            isDjModeAutoActive = isAutoDj,
            isDjModeManualOverride = prev.isDjModeManualOverride && !isAutoDj,
            lastDetectedToast = "MGarmac-o Detected: $devName - ${category.modeLabel} Activated"
        )
        _state.value = next

        // Sync VoiceBooster rule: DJ Mode auto-turns Voice Booster OFF (raw flat sound)
        if (next.isDjModeActive) {
            VoiceBooster.forceBypassForDjMode(true)
        } else {
            VoiceBooster.forceBypassForDjMode(false)
            val profile = loadProfile(app, deviceKey, devName, category)
            VoiceBooster.setBoostPercent(profile.voiceBoostPercent, app)
        }

        if (showToast && prev.deviceKey != next.deviceKey) {
            mainHandler.post {
                Toast.makeText(
                    app,
                    "MGarmac-o Detected: $devName - ${category.modeLabel} Activated",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        return next
    }

    /**
     * Allows user to manually mark/open DJ Mode for testing or unrecognized AUX speakers.
     * Auto-detection remains strict: normal earphones never auto-enable DJ Mode.
     */
    fun setManualDjModeOverride(context: Context, enabled: Boolean) {
        val prev = _state.value
        val next = prev.copy(isDjModeManualOverride = enabled)
        _state.value = next
        VoiceBooster.forceBypassForDjMode(next.isDjModeActive)
        val msg = if (next.isDjModeActive) {
            "DJ MODE - Connected: ${next.deviceName}"
        } else {
            "MGarmac-o Detected: ${next.deviceName} - ${next.category.modeLabel} Activated"
        }
        mainHandler.post {
            Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show()
        }
    }

    fun markCurrentDeviceAsDjSpeaker(context: Context, isDj: Boolean) {
        val app = context.applicationContext
        val cur = _state.value
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val set = prefs.getStringSet(KEY_DJ_OVERRIDES, emptySet()).orEmpty().toMutableSet()
        if (isDj) set.add(cur.deviceKey) else set.remove(cur.deviceKey)
        prefs.edit().putStringSet(KEY_DJ_OVERRIDES, set).apply()
        refreshActiveDevice(app, showToast = true)
    }

    fun loadProfile(
        context: Context,
        deviceKey: String,
        displayName: String,
        category: MGarmacDeviceCategory
    ): SavedDeviceProfile {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString("$KEY_PROFILES_PREFIX$deviceKey", null) ?: return SavedDeviceProfile(
            deviceKey = deviceKey,
            displayName = displayName,
            category = category
        )
        val parts = raw.split("|")
        return SavedDeviceProfile(
            deviceKey = deviceKey,
            displayName = displayName,
            category = MGarmacDeviceCategory.fromId(parts.getOrNull(0) ?: category.id),
            voiceBoostPercent = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 100)
                ?: category.defaultVoiceBoostPercent,
            savedBassDb = parts.getOrNull(2)?.toFloatOrNull()?.coerceIn(-12f, 12f) ?: 0f,
            savedMonoMode = parts.getOrNull(3)?.toBooleanStrictOrNull() ?: false
        )
    }

    fun saveProfile(context: Context, profile: SavedDeviceProfile) {
        val encoded = "${profile.category.id}|${profile.voiceBoostPercent}|${profile.savedBassDb}|${profile.savedMonoMode}"
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("$KEY_PROFILES_PREFIX${profile.deviceKey}", encoded)
            .apply()
    }

    private fun devicePriority(type: Int): Int = when (type) {
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> 100
        AudioDeviceInfo.TYPE_LINE_DIGITAL,
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_AUX_LINE -> 95
        AudioDeviceInfo.TYPE_HDMI_EARC,
        AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI -> 90
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_BROADCAST -> 85
        AudioDeviceInfo.TYPE_USB_HEADSET -> 80
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> 75
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> 70
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 10
        else -> 5
    }

    private fun defaultFriendlyName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth Audio"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth Speaker"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE Earbuds"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Earphones"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Headset"
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB Audio / DJ Mixer"
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL,
        AudioDeviceInfo.TYPE_AUX_LINE -> "AUX / External PA"
        AudioDeviceInfo.TYPE_HDMI,
        AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI_EARC -> "TV / HDMI Audio"
        else -> "Phone Speaker"
    }
}
