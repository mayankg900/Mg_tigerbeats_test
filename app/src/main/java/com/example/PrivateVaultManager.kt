package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase
import java.io.File
import java.security.KeyStore
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Search engines offered inside the zero-footprint Private Browser.
 * All operate without logging personal search history to this device.
 */
enum class PrivateSearchEngine(
    val id: String,
    val label: String,
    val homeUrl: String,
    val searchTemplate: String,
    val tagline: String
) {
    DUCKDUCKGO(
        id = "ddg",
        label = "DuckDuckGo",
        homeUrl = "https://duckduckgo.com/",
        searchTemplate = "https://duckduckgo.com/?q=%s&kae=d&kp=1",
        tagline = "Zero-tracking default search"
    ),
    STARTPAGE(
        id = "startpage",
        label = "Startpage",
        homeUrl = "https://www.startpage.com/",
        searchTemplate = "https://www.startpage.com/do/search?query=%s",
        tagline = "Anonymous Google results proxy"
    ),
    BRAVE(
        id = "brave",
        label = "Brave Search",
        homeUrl = "https://search.brave.com/",
        searchTemplate = "https://search.brave.com/search?q=%s",
        tagline = "Independent private index"
    ),
    MOJEEK(
        id = "mojeek",
        label = "Mojeek",
        homeUrl = "https://www.mojeek.com/",
        searchTemplate = "https://www.mojeek.com/search?q=%s",
        tagline = "Independent no-tracking crawler"
    ),
    QWANT(
        id = "qwant",
        label = "Qwant",
        homeUrl = "https://www.qwant.com/",
        searchTemplate = "https://www.qwant.com/?q=%s",
        tagline = "EU privacy-respecting search"
    );

    fun buildSearchUrl(query: String): String {
        val encoded = Uri.encode(query.trim())
        return searchTemplate.replace("%s", encoded)
    }
}

/**
 * Randomized / clean User-Agent profiles to reduce passive browser fingerprinting.
 */
enum class PrivateUserAgentProfile(
    val label: String,
    val userAgent: String?
) {
    CLEAN_MOBILE(
        label = "Clean Mobile",
        userAgent = null // Uses sanitized WebView mobile UA without "; wv)"
    ),
    DESKTOP_LINUX(
        label = "Desktop Linux",
        userAgent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    ),
    ANDROID_FIREFOX(
        label = "Android Firefox",
        userAgent = "Mozilla/5.0 (Android 14; Mobile; rv:136.0) Gecko/136.0 Firefox/136.0"
    ),
    MAC_SAFARI(
        label = "macOS Safari",
        userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15"
    )
}

/**
 * Auto-burn policies for clearing all RAM + disk session state automatically.
 */
enum class AutoBurnPolicy(val label: String, val timeoutMs: Long) {
    OFF("Off", 0L),
    ON_BACKGROUND("On Leave", -1L),
    MIN_5("5 min", 5 * 60_000L),
    MIN_15("15 min", 15 * 60_000L)
}

/**
 * DNS-over-HTTPS (DoH) provider preference shown inside Private Vault Shield.
 * System-level Private DNS is enforced by Android OS; this tracks user preference and optional HTTP proxy override.
 */
enum class PrivateDohProvider(val label: String, val hostname: String, val endpoint: String) {
    SYSTEM("System DNS", "system", ""),
    CLOUDFLARE("Cloudflare", "1dot1dot1dot1.cloudflare-dns.com", "https://cloudflare-dns.com/dns-query"),
    QUAD9("Quad9", "dns.quad9.net", "https://dns.quad9.net/dns-query"),
    ADGUARD("AdGuard", "dns.adguard-dns.com", "https://dns.adguard-dns.com/dns-query")
}

/**
 * Ephemeral in-memory configuration — NEVER persisted to SharedPreferences or disk.
 */
data class PrivateVaultConfig(
    val httpsOnly: Boolean = true,
    val blockThirdPartyCookies: Boolean = true,
    val blockAllCookies: Boolean = false,
    val blockJavaScript: Boolean = false,
    val blockWebRtc: Boolean = true,
    val antiFingerprint: Boolean = true,
    val blockImages: Boolean = false,
    val screenshotGuard: Boolean = true,
    val adAndTrackerShield: Boolean = true,
    val blockExternalAppIntents: Boolean = true,
    val blockPrivateLanIps: Boolean = true,
    val stripTrackingParams: Boolean = true,
    val searchEngine: PrivateSearchEngine = PrivateSearchEngine.DUCKDUCKGO,
    val uaProfile: PrivateUserAgentProfile = PrivateUserAgentProfile.CLEAN_MOBILE,
    val autoBurnPolicy: AutoBurnPolicy = AutoBurnPolicy.OFF,
    val dohProvider: PrivateDohProvider = PrivateDohProvider.SYSTEM,
    val customProxyUrl: String = "",
    val vaultPin: String = ""
) {
    val isPinLockEnabled: Boolean get() = vaultPin.length == 4
}

/**
 * Live in-memory telemetry for the current private session (reset to zero on burn/exit).
 */
data class PrivateSessionStats(
    val blockedRequests: Int = 0,
    val strippedParams: Int = 0,
    val upgradedHttps: Int = 0,
    val blockedRedirects: Int = 0,
    val sessionNoiseSeed: Int = (System.nanoTime() xor 0x5A3C91L).toInt().let { if (it == 0) 1337 else it }
)

/**
 * Zero-footprint isolation, shredding, URL sanitization, and hardening utilities
 * exclusively for [PrivateBrowserActivity] (isolated `:private_browser` process).
 */
object PrivateVaultManager {

    const val DATA_DIRECTORY_SUFFIX = "tb_ghost_vault"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val VAULT_KEY_ALIAS = "tigerbeats_private_vault_aes_gcm_v1"
    private const val ENCRYPTED_PREFS_NAME = "tb_private_vault_encrypted"
    private const val ENVELOPE_PREFIX = "v1:"
    private const val GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_LENGTH_BYTES = 12
    private const val GCM_TAG_LENGTH_BITS = 128
    private const val KEY_SIZE_BITS = 256
    private val suffixInitialized = AtomicBoolean(false)
    private val vaultCryptoLock = Any()

    /** Checks whether a stored string already uses the versioned AES-GCM envelope format. */
    fun isEncryptedEnvelope(value: String?): Boolean =
        value != null && value.startsWith(ENVELOPE_PREFIX) && value.length > ENVELOPE_PREFIX.length

    internal fun encodeAesGcmPayload(iv: ByteArray, ciphertext: ByteArray): String {
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        return ENVELOPE_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    internal fun decodeAesGcmPayload(envelope: String): Pair<ByteArray, ByteArray>? {
        if (!isEncryptedEnvelope(envelope)) return null
        return runCatching {
            val raw = Base64.decode(envelope.removePrefix(ENVELOPE_PREFIX), Base64.NO_WRAP)
            if (raw.size <= GCM_IV_LENGTH_BYTES) return null
            val iv = raw.copyOfRange(0, GCM_IV_LENGTH_BYTES)
            val ct = raw.copyOfRange(GCM_IV_LENGTH_BYTES, raw.size)
            iv to ct
        }.getOrNull()
    }

    internal fun encryptWithSecretKey(key: SecretKey, plaintext: String): String {
        val cipher = Cipher.getInstance(GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return encodeAesGcmPayload(iv, ciphertext)
    }

    internal fun decryptWithSecretKey(key: SecretKey, envelope: String): String? {
        val (iv, ciphertext) = decodeAesGcmPayload(envelope) ?: return null
        return runCatching {
            val cipher = Cipher.getInstance(GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateKeystoreKey(): SecretKey? = synchronized(vaultCryptoLock) {
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getEntry(VAULT_KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
            if (existing != null) return@runCatching existing.secretKey

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                VAULT_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_SIZE_BITS)
                .setRandomizedEncryptionRequired(true)
                .build()
            generator.init(spec)
            generator.generateKey()
        }.getOrNull()
    }

    /** Encrypts [plaintext] using the Android Keystore AES-256-GCM key (`v1:` envelope). */
    fun encryptString(plaintext: String): String? {
        val key = getOrCreateKeystoreKey() ?: return null
        return runCatching { encryptWithSecretKey(key, plaintext) }.getOrNull()
    }

    /** Decrypts a `v1:` AES-256-GCM envelope produced by [encryptString]. */
    fun decryptString(envelope: String): String? {
        val key = getOrCreateKeystoreKey() ?: return null
        return decryptWithSecretKey(key, envelope)
    }

    /**
     * Stores [value] encrypted with Android Keystore AES-256-GCM inside private-mode prefs.
     * Never writes plaintext to disk; returns `false` if Keystore encryption is unavailable.
     */
    fun putEncryptedValue(context: Context, key: String, value: String): Boolean {
        val encrypted = encryptString(value) ?: return false
        context.applicationContext
            .getSharedPreferences(ENCRYPTED_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(key, encrypted)
            .apply()
        return true
    }

    /**
     * Reads and decrypts [key] from the encrypted vault store.
     * If a legacy unencrypted entry is encountered, returns it safely AND migrates it in-place
     * to an AES-256-GCM envelope so plaintext does not remain on disk.
     */
    fun getDecryptedValue(context: Context, key: String): String? {
        val prefs = context.applicationContext.getSharedPreferences(ENCRYPTED_PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(key, null) ?: return null
        return if (isEncryptedEnvelope(raw)) {
            decryptString(raw)
        } else {
            // Safe in-place migration of any legacy unencrypted entry.
            val migrated = encryptString(raw)
            if (migrated != null) {
                prefs.edit().putString(key, migrated).apply()
            }
            raw
        }
    }

    /**
     * Migrates any legacy unencrypted values from [legacyPrefsName] into the AES-256-GCM
     * encrypted store and deletes the original plaintext keys once encrypted successfully.
     */
    fun migrateLegacyUnencryptedEntries(
        context: Context,
        legacyPrefsName: String,
        keys: Collection<String>
    ): Int {
        if (keys.isEmpty()) return 0
        val appCtx = context.applicationContext
        val legacyPrefs = appCtx.getSharedPreferences(legacyPrefsName, Context.MODE_PRIVATE)
        val targetPrefs = appCtx.getSharedPreferences(ENCRYPTED_PREFS_NAME, Context.MODE_PRIVATE)
        val targetEditor = targetPrefs.edit()
        val legacyEditor = legacyPrefs.edit()
        var migratedCount = 0
        for (k in keys) {
            val plaintext = legacyPrefs.getString(k, null) ?: continue
            val encrypted = encryptString(plaintext) ?: continue
            targetEditor.putString(k, encrypted)
            legacyEditor.remove(k)
            migratedCount++
        }
        if (migratedCount > 0) {
            targetEditor.apply()
            legacyEditor.apply()
        }
        return migratedCount
    }

    fun removeEncryptedValue(context: Context, key: String) {
        context.applicationContext
            .getSharedPreferences(ENCRYPTED_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(key)
            .apply()
    }

    fun clearEncryptedVault(context: Context) {
        context.applicationContext
            .getSharedPreferences(ENCRYPTED_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }

    // Strictly in-memory Complete ruleset config — avoids reading/writing UBlockLite SharedPreferences.
    val strictShieldConfig = UBlockLiteEngine.Config(
        enabled = true,
        mode = UBlockLiteEngine.FilterMode.COMPLETE,
        ublockYouTube = true,
        easyList = true,
        easyPrivacy = true,
        annoyances = true,
        blockThirdPartyCookies = true,
        stripTrackingParams = true,
        fingerprintHardening = true,
        pausedHosts = emptySet()
    )

    private val TRACKING_PARAMS = setOf(
        "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id", "utm_name",
        "fbclid", "gclid", "dclid", "gbraid", "wbraid", "msclkid", "yclid", "twclid", "ttclid",
        "igshid", "igsh", "mc_cid", "mc_eid", "_hsenc", "_hsmi", "hsctatracking", "vero_id",
        "mkt_tok", "oly_enc_id", "oly_anon_id", "ref_src", "ref_url", "spm", "si", "pp",
        "s_kwcid", "ef_id", "guccounter", "guce_referrer", "guce_referrer_sig"
    )

    /**
     * Must be invoked in `:private_browser` BEFORE any WebView or CookieManager is touched.
     * Guarantees true OS-level separation from TigerBeats' normal YouTube/Browser cookies and storage.
     */
    fun configureIsolatedDataDirectory() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && suffixInitialized.compareAndSet(false, true)) {
            runCatching {
                WebView.setDataDirectorySuffix(DATA_DIRECTORY_SUFFIX)
            }
        }
    }

    /**
     * Deletes any leftover disk files from previous private vault sessions before starting fresh.
     */
    fun purgeVaultDiskDirectories(context: Context) {
        val dataDir = context.applicationInfo?.dataDir?.let { File(it) } ?: context.filesDir.parentFile
        val candidates = listOfNotNull(
            dataDir?.let { File(it, "app_webview_$DATA_DIRECTORY_SUFFIX") },
            dataDir?.let { File(it, "app_textures_$DATA_DIRECTORY_SUFFIX") },
            File(context.cacheDir, "WebView_$DATA_DIRECTORY_SUFFIX"),
            File(context.cacheDir, DATA_DIRECTORY_SUFFIX)
        )
        for (dir in candidates) {
            if (dir.exists()) {
                runCatching { dir.deleteRecursively() }
            }
        }
    }

    /**
     * Performs a complete forensic wipe of all in-process WebView state, cookies, storage,
     * caches, SSL preferences, and on-disk vault directories.
     */
    @Suppress("DEPRECATION")
    fun shredAllTraces(
        context: Context,
        webViews: List<WebView> = emptyList(),
        clearClipboard: Boolean = false
    ) {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.removeSessionCookies(null)
            cm.flush()
        }
        runCatching { WebStorage.getInstance().deleteAllData() }
        runCatching {
            val db = WebViewDatabase.getInstance(context)
            db.clearHttpAuthUsernamePassword()
            db.clearFormData()
        }
        for (wv in webViews) {
            runCatching {
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.clearHistory()
                wv.clearCache(true)
                wv.clearFormData()
                wv.clearSslPreferences()
            }
        }
        if (clearClipboard) {
            runCatching {
                val clip = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    clip?.clearPrimaryClip()
                } else {
                    clip?.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }
        purgeVaultDiskDirectories(context)
    }

    /**
     * Strips known cross-site tracking query parameters from an HTTPS/HTTP URL.
     * Returns pair of (cleanUrl, removedParamCount).
     */
    fun stripTrackingParams(rawUrl: String): Pair<String, Int> {
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return rawUrl to 0
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return rawUrl to 0
        val names = runCatching { uri.queryParameterNames }.getOrNull() ?: return rawUrl to 0
        if (names.isEmpty()) return rawUrl to 0

        var removed = 0
        val kept = ArrayList<Pair<String, String>>()
        for (name in names) {
            val lower = name.lowercase(Locale.ROOT)
            if (lower in TRACKING_PARAMS || lower.startsWith("utm_") || lower.startsWith("ga_")) {
                removed++
            } else {
                for (value in uri.getQueryParameters(name)) {
                    kept.add(name to value)
                }
            }
        }
        if (removed == 0) return rawUrl to 0
        val builder = uri.buildUpon().clearQuery()
        for ((k, v) in kept) {
            builder.appendQueryParameter(k, v)
        }
        return builder.build().toString() to removed
    }

    /**
     * Resolves user address-bar input into a safe URL or private search query.
     */
    fun resolveUserInput(input: String, engine: PrivateSearchEngine): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return engine.homeUrl
        if (trimmed.startsWith("about:blank", ignoreCase = true)) return "about:blank"

        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("https://")) return trimmed
        if (lower.startsWith("http://")) return trimmed

        // Treat single token with dot and no spaces as domain
        val looksLikeDomain = !trimmed.contains(' ') &&
            trimmed.contains('.') &&
            !trimmed.startsWith('.') &&
            !trimmed.endsWith('.') &&
            trimmed.length <= 200
        return if (looksLikeDomain) {
            "https://$trimmed"
        } else {
            engine.buildSearchUrl(trimmed)
        }
    }

    /**
     * Upgrades http:// to https:// when HTTPS-Only mode is active.
     */
    fun upgradeToHttpsIfNeeded(url: String, httpsOnly: Boolean): Pair<String, Boolean> {
        if (!httpsOnly) return url to false
        if (url.startsWith("http://", ignoreCase = true)) {
            return ("https://" + url.substring(7)) to true
        }
        return url to false
    }

    /**
     * Detects loopback, link-local, and RFC1918 private LAN hosts to block local network probing.
     */
    fun isPrivateOrLocalHost(rawUrl: String): Boolean {
        val host = runCatching { Uri.parse(rawUrl).host?.lowercase(Locale.ROOT) }.getOrNull() ?: return false
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "::1" || host.endsWith(".local") || host.endsWith(".internal")) return true
        val parts = host.split('.')
        if (parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }) {
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            if (a == 10 || a == 127 || a == 0) return true
            if (a == 169 && b == 254) return true
            if (a == 172 && b in 16..31) return true
            if (a == 192 && b == 168) return true
        }
        return false
    }

    /**
     * Evaluates whether a network request should be blocked by the strict zero-disk Ad & Tracker Shield.
     */
    fun shouldBlockRequest(rawUrl: String?, pageUrl: String?, config: PrivateVaultConfig): Boolean {
        if (!config.adAndTrackerShield || rawUrl.isNullOrBlank()) return false
        return UBlockLiteEngine.evaluateRequest(rawUrl, pageUrl, strictShieldConfig).blocked
    }

    /**
     * Privacy-hardening headers sent with every top-level navigation.
     */
    fun privacyHeaders(): Map<String, String> = mapOf(
        "DNT" to "1",
        "Sec-GPC" to "1",
        "Save-Data" to "on"
    )

    /**
     * Generates per-session anti-fingerprinting, WebRTC leak guard, beacon blocker,
     * and cosmetic ad-hiding script injected at page start.
     */
    fun buildHardeningJs(config: PrivateVaultConfig, sessionNoiseSeed: Int): String {
        val sb = StringBuilder(2400)
        sb.append("(function(){try{")
        sb.append("if(window.__tbGhostHardened)return;window.__tbGhostHardened=true;")

        // Always enforce DNT + Global Privacy Control + webdriver masking
        sb.append("try{Object.defineProperty(navigator,'doNotTrack',{get:function(){return '1';},configurable:true});}catch(e){}")
        sb.append("try{Object.defineProperty(navigator,'globalPrivacyControl',{get:function(){return true;},configurable:true});}catch(e){}")
        sb.append("try{Object.defineProperty(navigator,'webdriver',{get:function(){return false;},configurable:true});}catch(e){}")

        // Block unauthorized clipboard reads
        sb.append("try{if(navigator.clipboard&&navigator.clipboard.readText){navigator.clipboard.readText=function(){return Promise.reject(new Error('Blocked by Private Vault'));};}}catch(e){}")

        // Block WebRTC local/public IP leaks
        if (config.blockWebRtc) {
            sb.append("try{var blk=function(){throw new Error('WebRTC disabled in Private Vault');};")
            sb.append("['RTCPeerConnection','webkitRTCPeerConnection','mozRTCPeerConnection'].forEach(function(k){")
            sb.append("try{Object.defineProperty(window,k,{get:function(){return blk;},set:function(){},configurable:true});}catch(e){}});")
            sb.append("}catch(e){}")
        }

        // Anti-Fingerprinting (Canvas subtle noise + spoofed hardware hints + beacon blocker)
        if (config.antiFingerprint) {
            val seed = (sessionNoiseSeed and 0xFF).coerceAtLeast(1)
            sb.append("try{Object.defineProperty(navigator,'deviceMemory',{get:function(){return 4;},configurable:true});}catch(e){}")
            sb.append("try{Object.defineProperty(navigator,'hardwareConcurrency',{get:function(){return 4;},configurable:true});}catch(e){}")
            sb.append("try{Object.defineProperty(navigator,'getBattery',{value:undefined,configurable:true});}catch(e){}")
            sb.append("try{if(navigator.sendBeacon){navigator.sendBeacon=function(){return true;};}}catch(e){}")
            // Subtle deterministic per-session canvas pixel perturbation (defeats cross-session canvas hashes)
            sb.append("try{var __s=$seed;")
            sb.append("var __origTD=HTMLCanvasElement.prototype.toDataURL;")
            sb.append("HTMLCanvasElement.prototype.toDataURL=function(){try{var c=this.getContext('2d');if(c&&this.width>8&&this.height>8){var d=c.getImageData(0,0,Math.min(this.width,16),Math.min(this.height,16));if(d&&d.data&&d.data.length>4){d.data[0]=(d.data[0]^(__s&1));c.putImageData(d,0,0);}}}catch(e){}return __origTD.apply(this,arguments);};")
            sb.append("}catch(e){}")
        }

        // Cosmetic Ad / Cookie Banner / Anti-Adblock Defuser CSS
        if (config.adAndTrackerShield) {
            sb.append("try{Object.defineProperty(window,'adBlockDetected',{get:function(){return false;},set:function(){},configurable:true});}catch(e){}")
            sb.append("try{var st=document.getElementById('tb-ghost-css');if(!st){st=document.createElement('style');st.id='tb-ghost-css';(document.head||document.documentElement).appendChild(st);}")
            sb.append("st.textContent='ins.adsbygoogle,[data-ad-slot],[data-ad-client],[id^=\"google_ads_iframe\"],.adsbygoogle,.ad-container,.ad-banner,.sponsored-content,.taboola-widget,.outbrain-widget,iframe[src*=\"doubleclick.net\"],iframe[src*=\"googlesyndication.com\"],[id*=\"cookie-banner\"],[class*=\"cookie-consent\"],[id*=\"onetrust\"],[class*=\"consent-banner\"]{display:none!important;height:0!important;max-height:0!important;opacity:0!important;pointer-events:none!important;}';}catch(e){}")
        }

        sb.append("}catch(e){}})();")
        return sb.toString()
    }

    /**
     * Clean Reader View extractor script — returns simplified readable text from any webpage.
     */
    const val READER_EXTRACT_JS =
        "(function(){try{" +
            "var title=document.title||'';" +
            "var root=document.querySelector('article,main,[role=\"main\"]')||document.body;" +
            "if(!root)return JSON.stringify({title:title,text:'No readable content found.'});" +
            "var clone=root.cloneNode(true);" +
            "clone.querySelectorAll('script,style,noscript,nav,footer,header,aside,iframe,form,svg,button').forEach(function(el){el.remove();});" +
            "var txt=(clone.innerText||'').replace(/\\n{3,}/g,'\\n\\n').trim();" +
            "if(txt.length>24000)txt=txt.slice(0,24000)+'\\n\\n[Truncated for memory safety]';" +
            "return JSON.stringify({title:title,text:txt||'No readable content found.'});" +
            "}catch(e){return JSON.stringify({title:'',text:'Could not extract reader text.'});}})();"

    /**
     * Formats a domain label cleanly for the stealth address bar.
     */
    fun displayHost(url: String): String {
        if (url.isBlank() || url == "about:blank") return "New Private Tab"
        return runCatching {
            val uri = Uri.parse(url)
            (uri.host ?: url).removePrefix("www.")
        }.getOrDefault(url)
    }

    data class QuickSite(val label: String, val url: String, val subtitle: String)

    val quickSites: List<QuickSite> = listOf(
        QuickSite("DuckDuckGo", "https://duckduckgo.com/", "Private Search"),
        QuickSite("Startpage", "https://www.startpage.com/", "Anonymous Web"),
        QuickSite("Brave Search", "https://search.brave.com/", "Independent Index"),
        QuickSite("Wikipedia", "https://en.m.wikipedia.org/", "Open Encyclopedia"),
        QuickSite("Proton", "https://proton.me/", "Encrypted Email"),
        QuickSite("Archive.org", "https://archive.org/", "Digital Library"),
        QuickSite("Cover Tracks", "https://coveryourtracks.eff.org/", "EFF Privacy Test"),
        QuickSite("Mullvad Check", "https://mullvad.net/en/check", "IP / Leak Audit")
    )
}
