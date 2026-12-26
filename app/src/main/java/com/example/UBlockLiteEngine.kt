package com.example

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Inbuilt uBlock Origin Lite (uBOL) Declarative Network & Cosmetic Filtering Engine.
 * Eliminates any need for external browsers (like Yandex) or third-party extensions:
 * - 3 Official uBOL Filtering Modes: BASIC (Network), OPTIMAL (Network + Cosmetic + Scriptlets), COMPLETE (Max Shield + Annoyances).
 * - 4 Built-in Rulesets: uBlock YouTube Filters, EasyList Ads, EasyPrivacy + Peter Lowe Trackers, and uBlock Annoyances.
 * - Per-site pause/allowlist, live session + lifetime blocked counters, and zero-overhead hot-path URL matching.
 */
object UBlockLiteEngine {

    private const val PREFS = "tigerbeats_ubol_prefs"
    private const val KEY_ENABLED = "ubol_enabled"
    private const val KEY_MODE = "ubol_mode"
    private const val KEY_LIST_YT = "ubol_list_yt"
    private const val KEY_LIST_EASYLIST = "ubol_list_easylist"
    private const val KEY_LIST_PRIVACY = "ubol_list_privacy"
    private const val KEY_LIST_ANNOYANCES = "ubol_list_annoyances"
    private const val KEY_PAUSED_HOSTS = "ubol_paused_hosts"
    private const val KEY_LIFETIME_BLOCKED = "ubol_lifetime_blocked"
    private const val KEY_BLOCK_3P_COOKIES = "privacy_block_3p_cookies"
    private const val KEY_STRIP_TRACKERS = "privacy_strip_url_trackers"
    private const val KEY_ANTI_FINGERPRINT = "privacy_anti_fingerprint"
    private const val KEY_BLOCK_REDIRECTS = "ubol_block_redirects"
    private const val KEY_REDIRECTS_BLOCKED = "ubol_redirects_blocked"

    enum class FilterMode(val id: String, val label: String, val summary: String) {
        BASIC("basic", "Basic", "Fast network ad & tracker blocking only"),
        OPTIMAL("optimal", "Optimal", "Network + YouTube JSON stripper + cosmetic hiding"),
        COMPLETE("complete", "Complete", "Maximum shield + annoyances, cookie & upsell removal");

        companion object {
            fun fromId(raw: String?): FilterMode =
                entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: OPTIMAL
        }
    }

    data class Config(
        val enabled: Boolean = true,
        val mode: FilterMode = FilterMode.OPTIMAL,
        val ublockYouTube: Boolean = true,
        val easyList: Boolean = true,
        val easyPrivacy: Boolean = true,
        val annoyances: Boolean = true,
        val blockThirdPartyCookies: Boolean = true,
        val stripTrackingParams: Boolean = true,
        val fingerprintHardening: Boolean = true,
        val pausedHosts: Set<String> = emptySet()
    ) {
        fun activeRuleCount(): Int {
            if (!enabled) return 0
            var total = 0
            if (ublockYouTube) total += YOUTUBE_AD_HOSTS.size + YOUTUBE_AD_PATHS.size + 32
            if (easyList) total += EASYLIST_HOSTS.size
            if (easyPrivacy) total += EASYPRIVACY_HOSTS.size + PRIVACY_PATHS.size
            if (annoyances || mode == FilterMode.COMPLETE) total += ANNOYANCE_HOSTS.size + 22
            if (stripTrackingParams) total += TRACKING_QUERY_PARAMS.size
            return total
        }
    }

    data class BlockDecision(
        val blocked: Boolean,
        val listName: String = "",
        val matchedRule: String = ""
    )

    @Volatile
    private var cachedConfig: Config = Config()
    @Volatile
    private var initialized = false
    @Volatile
    private var cachedPageHostPair: Pair<String, String>? = null
    private val sessionBlocked = AtomicInteger(0)
    private val lifetimeBlocked = AtomicLong(0L)
    private val redirectsBlocked = AtomicLong(0L)
    @Volatile
    private var blockRedirectsEnabled: Boolean = true

    // Pure thumbnail / avatar / font CDNs — zero ad/tracker payloads, safe O(1) fast-allow in hot path
    private val STATIC_ALLOW_CDN_HOSTS = setOf(
        "i.ytimg.com",
        "yt3.ggpht.com",
        "yt3.googleusercontent.com",
        "fonts.gstatic.com",
        "fonts.googleapis.com"
    )

    // URL Tracking Parameters stripped automatically before navigation (excluding OAuth/auth URLs)
    private val TRACKING_QUERY_PARAMS = setOf(
        "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id", "utm_name",
        "fbclid", "gclid", "dclid", "gbraid", "wbraid", "msclkid", "yclid", "twclid", "ttclid",
        "igshid", "igsh", "mc_cid", "mc_eid", "_hsenc", "_hsmi", "hsctatracking", "vero_id",
        "mkt_tok", "oly_enc_id", "oly_anon_id", "ref_src", "ref_url", "spm", "si", "pp"
    )

    // 1) uBlock Filters — YouTube & Google Video Ads (2025–2026)
    private val YOUTUBE_AD_HOSTS = setOf(
        "doubleclick.net",
        "googleads.g.doubleclick.net",
        "googleads4.g.doubleclick.net",
        "pubads.g.doubleclick.net",
        "securepubads.g.doubleclick.net",
        "ad.doubleclick.net",
        "m.doubleclick.net",
        "static.doubleclick.net",
        "stats.g.doubleclick.net",
        "googlesyndication.com",
        "pagead2.googlesyndication.com",
        "tpc.googlesyndication.com",
        "ade.googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "imasdk.googleapis.com",
        "s0.2mdn.net",
        "ads.youtube.com",
        "ads.tiktok.com",
        "static.ads-twitter.com",
        "ads-api.twitter.com"
    )

    private val YOUTUBE_AD_PATHS = listOf(
        "youtube.com/pagead/",
        "m.youtube.com/pagead/",
        "google.com/pagead/",
        "youtube.com/pcs/activeview",
        "youtube.com/api/stats/ads",
        "s.youtube.com/api/stats/ads",
        "youtube.com/api/stats/atr",
        "youtube.com/api/stats/delayplay",
        "youtube.com/ad_data_204",
        "youtube.com/ptracking",
        "youtube.com/get_midroll_info",
        "youtube.com/youtubei/v1/player/ad_break",
        "youtube.com/youtubei/v1/ad_break",
        "googlevideo.com/ptracking"
    )

    // 2) EasyList — Major Web Ad Networks & Popups
    private val EASYLIST_HOSTS = setOf(
        "adnxs.com",
        "taboola.com",
        "outbrain.com",
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "adsterra.com",
        "criteo.com",
        "criteo.net",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "amazon-adsystem.com",
        "revcontent.com",
        "mgid.com",
        "zedo.com",
        "casalemedia.com",
        "media.net",
        "sharethrough.com",
        "bidswitch.net",
        "spotxchange.com",
        "springserve.com",
        "teads.tv",
        "adroll.com",
        "smartadserver.com",
        "yieldmo.com",
        "33across.com",
        "lijit.com",
        "sovrn.com",
        "indexww.com",
        "contextweb.com",
        "gumgum.com",
        "kargo.com",
        "triplelift.com",
        "adform.net",
        "exoclick.com",
        "trafficjunky.net",
        "juicyads.com",
        "infolinks.com",
        "chitika.net",
        "buysellads.com",
        "carbonads.net",
        "adsrvr.org",
        "rlcdn.com"
    )

    // 3) EasyPrivacy & Peter Lowe — Trackers, Analytics, Telemetry
    private val EASYPRIVACY_HOSTS = setOf(
        "google-analytics.com",
        "googletagmanager.com",
        "doubleverify.com",
        "moatads.com",
        "adsafeprotected.com",
        "scorecardresearch.com",
        "quantserve.com",
        "hotjar.com",
        "mixpanel.com",
        "segment.io",
        "segment.com",
        "amplitude.com",
        "analytics.tiktok.com",
        "bat.bing.com",
        "clarity.ms",
        "fullstory.com",
        "bugsnag.com",
        "newrelic.com",
        "nr-data.net",
        "branch.io",
        "appsflyer.com",
        "adjust.com",
        "omtrdc.net",
        "chartbeat.com",
        "chartbeat.net",
        "krxd.net",
        "bluekai.com",
        "demdex.net",
        "everesttech.net",
        "exelator.com",
        "tapad.com",
        "agkn.com",
        "narrative.io",
        "crwdcntrl.net",
        "connect.facebook.net",
        "pixel.facebook.com",
        "analytics.twitter.com",
        "snap.licdn.com",
        "px.ads.linkedin.com",
        "ct.pinterest.com",
        "sc-static.net",
        "tr.snapchat.com",
        "browser-intake-datadoghq.com",
        "sentry.io",
        "ingest.sentry.io",
        "sdk.iad-01.braze.com",
        "wzrkt.com",
        "clevertap-prod.com",
        "c.bing.com",
        "sb.scorecardresearch.com"
    )

    private val PRIVACY_PATHS = listOf(
        "youtube.com/youtubei/v1/log_event",
        "youtube.com/api/stats/qoe",
        "play.google.com/log",
        "facebook.com/tr",
        "/collect?v=2&tid=",
        "/g/collect?"
    )

    // 4) uBlock Annoyances — Cookie Banners, Push Nags, Funding Choices
    private val ANNOYANCE_HOSTS = setOf(
        "fundingchoicesmessages.google.com",
        "consent.cookiebot.com",
        "cdn.cookielaw.org",
        "cdn.privacy-mgmt.com",
        "quantcast.mgr.consensu.org",
        "onesignal.com",
        "pushcrew.com",
        "subscribers.com",
        "intercom.io",
        "drift.com",
        "zendesk.com"
    )

    // 5) Risky Site Shield — Malware, Cryptojackers, Scam Redirectors & Aggressive Popunder/Adware Traps
    private val RISKY_SITE_HOSTS = setOf(
        "coinhive.com",
        "coin-hive.com",
        "cryptoloot.pro",
        "authedmine.com",
        "jsecoin.com",
        "minero.cc",
        "webminepool.com",
        "adf.ly",
        "bc.vc",
        "ouo.io",
        "ouo.press",
        "linkvertise.com",
        "shorte.st",
        "clk.sh",
        "exe.io",
        "fc.lc",
        "gplinks.co",
        "shrinkme.io",
        "za.gl",
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "adsterra.com",
        "exoclick.com",
        "trafficjunky.net",
        "juicyads.com",
        "hilltopads.net",
        "clickadu.com",
        "pushame.com",
        "onclkds.com",
        "deloplen.com",
        "revrtb.com",
        "syndication.exdynsrv.com",
        "realsrv.com",
        "pproops.com"
    )

    private val DANGEROUS_DOWNLOAD_EXTS = listOf(
        ".apk", ".xapk", ".apks", ".exe", ".msi", ".bat", ".cmd", ".scr", ".vbs", ".ps1", ".dmg", ".sh"
    )

    private val RAW_IPV4_HOST_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /**
     * Evaluates a main-frame navigation URL for risky sites:
     * - Malware, cryptojacking, adware/popunder traps, and malicious link-shortener chains
     * - Punycode homograph/phishing domains (xn--)
     * - Direct public IP URLs (commonly used for phishing & malware droppers)
     * - Drive-by executable / APK download URLs
     * Safe public websites (Wikipedia, GitHub, SoundCloud, news, docs, etc.) are allowed freely.
     */
    fun evaluateRiskySite(rawUrl: String?): BlockDecision {
        if (rawUrl.isNullOrBlank()) return BlockDecision(false)
        val lower = rawUrl.trim().lowercase(Locale.ROOT)
        val host = extractRawHost(lower)
        if (host.isEmpty()) return BlockDecision(false)

        if (matchesHostSet(host, RISKY_SITE_HOSTS)) {
            return BlockDecision(true, "Risky Site Shield", host)
        }
        if (host.contains("xn--")) {
            return BlockDecision(true, "Phishing Lookalike Shield", "punycode:$host")
        }
        if (RAW_IPV4_HOST_REGEX.matches(host)) {
            return BlockDecision(true, "Risky IP Site Shield", host)
        }
        val pathOnly = lower.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')
        if (pathOnly.isNotEmpty()) {
            for (ext in DANGEROUS_DOWNLOAD_EXTS) {
                if (pathOnly.endsWith(ext)) {
                    return BlockDecision(true, "Drive-By Download Shield", ext)
                }
            }
        }
        return BlockDecision(false)
    }

    private val REDIRECT_AD_PATH_TOKENS = listOf(
        "/click?", "/click.php", "/popunder", "/popup?", "/redirect.php", "/redir?",
        "/afu.php", "/adclick", "/aclk?", "/pagead/aclk", "/track/click", "/out.php?url=",
        "/go.php?", "/visit.php?", "/jumper?", "zoneid=", "pop_under", "adurl="
    )

    private val AUTH_SAFE_HOSTS = setOf(
        "accounts.google.com", "myaccount.google.com", "consent.google.com",
        "accounts.youtube.com", "oauth2.googleapis.com"
    )

    /**
     * Blocks unwanted automatic redirects (cross-host redirects without a user gesture,
     * known popunder/adware click trackers, or risky redirect targets).
     * Allows same-site redirects, user-initiated navigation, and Google/YouTube sign-in flows.
     */
    fun evaluateRedirect(
        targetUrl: String?,
        sourcePageUrl: String?,
        hasUserGesture: Boolean
    ): BlockDecision {
        if (!blockRedirectsEnabled || !cachedConfig.enabled) return BlockDecision(false)
        if (targetUrl.isNullOrBlank()) return BlockDecision(false)
        val lower = targetUrl.trim().lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return BlockDecision(false)

        val risky = evaluateRiskySite(lower)
        if (risky.blocked) return risky

        val targetHost = normalizeHost(lower)
        if (targetHost.isEmpty()) return BlockDecision(false)

        val rawTargetHost = extractRawHost(lower)
        if (rawTargetHost in AUTH_SAFE_HOSTS ||
            rawTargetHost.startsWith("accounts.google.") ||
            lower.contains("/o/oauth2") ||
            lower.contains("/signin") ||
            lower.contains("/servicelogin")
        ) {
            return BlockDecision(false)
        }

        val sourceHost = normalizeHost(sourcePageUrl)
        if (sourceHost.isNotEmpty() && isSitePaused(null, sourceHost)) {
            return BlockDecision(false)
        }

        // Known ad/popunder redirect network host
        if (matchesHostSet(rawTargetHost, EASYLIST_HOSTS) || matchesHostSet(rawTargetHost, YOUTUBE_AD_HOSTS)) {
            return BlockDecision(true, "Redirect Ad Shield", rawTargetHost)
        }

        // Cross-host redirect fired without a user tap (classic popunder/hijack pattern)
        val isCrossHost = sourceHost.isNotEmpty() &&
            targetHost != sourceHost &&
            !targetHost.endsWith(".$sourceHost") &&
            !sourceHost.endsWith(".$targetHost")

        if (isCrossHost && !hasUserGesture) {
            for (token in REDIRECT_AD_PATH_TOKENS) {
                if (lower.contains(token)) {
                    return BlockDecision(true, "Redirect Hijack Shield", token)
                }
            }
            // Allow YouTube/Google ecosystem transitions without gesture (e.g. google.com -> youtube.com)
            val bothGoogleEcosystem = (sourceHost.endsWith("google.com") || sourceHost.endsWith("youtube.com")) &&
                (targetHost.endsWith("google.com") || targetHost.endsWith("youtube.com") || targetHost.endsWith("youtu.be"))
            if (!bothGoogleEcosystem &&
                !sourceHost.contains("accounts.") &&
                !lower.contains("/callback") &&
                !lower.contains("/auth")
            ) {
                return BlockDecision(true, "Auto-Redirect Blocked", targetHost)
            }
        }
        return BlockDecision(false)
    }

    fun isBlockRedirectsEnabled(context: Context? = null): Boolean {
        if (context != null) ensureLoaded(context)
        return blockRedirectsEnabled
    }

    fun setBlockRedirectsEnabled(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        blockRedirectsEnabled = enabled
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BLOCK_REDIRECTS, enabled)
            .apply()
    }

    fun recordRedirectBlocked(context: Context?): Long {
        val total = redirectsBlocked.incrementAndGet()
        recordBlocked(context, 1)
        if (context != null) {
            try {
                context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_REDIRECTS_BLOCKED, total)
                    .apply()
            } catch (_: Exception) {}
        }
        return total
    }

    fun getRedirectsBlockedCount(context: Context? = null): Long {
        if (context != null) ensureLoaded(context)
        return redirectsBlocked.get()
    }

    fun ensureLoaded(context: Context): Config {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    cachedConfig = Config(
                        enabled = p.getBoolean(KEY_ENABLED, true),
                        mode = FilterMode.fromId(p.getString(KEY_MODE, FilterMode.OPTIMAL.id)),
                        ublockYouTube = p.getBoolean(KEY_LIST_YT, true),
                        easyList = p.getBoolean(KEY_LIST_EASYLIST, true),
                        easyPrivacy = p.getBoolean(KEY_LIST_PRIVACY, true),
                        annoyances = p.getBoolean(KEY_LIST_ANNOYANCES, true),
                        blockThirdPartyCookies = p.getBoolean(KEY_BLOCK_3P_COOKIES, true),
                        stripTrackingParams = p.getBoolean(KEY_STRIP_TRACKERS, true),
                        fingerprintHardening = p.getBoolean(KEY_ANTI_FINGERPRINT, true),
                        pausedHosts = p.getStringSet(KEY_PAUSED_HOSTS, emptySet())?.toSet() ?: emptySet()
                    )
                    lifetimeBlocked.set(p.getLong(KEY_LIFETIME_BLOCKED, 0L))
                    redirectsBlocked.set(p.getLong(KEY_REDIRECTS_BLOCKED, 0L))
                    blockRedirectsEnabled = p.getBoolean(KEY_BLOCK_REDIRECTS, true)
                    initialized = true
                }
            }
        }
        return cachedConfig
    }

    fun getConfig(context: Context? = null): Config =
        if (context != null) ensureLoaded(context) else cachedConfig

    fun updateConfig(context: Context, transform: (Config) -> Config): Config {
        val current = ensureLoaded(context)
        val updated = transform(current)
        cachedConfig = updated
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, updated.enabled)
            .putString(KEY_MODE, updated.mode.id)
            .putBoolean(KEY_LIST_YT, updated.ublockYouTube)
            .putBoolean(KEY_LIST_EASYLIST, updated.easyList)
            .putBoolean(KEY_LIST_PRIVACY, updated.easyPrivacy)
            .putBoolean(KEY_LIST_ANNOYANCES, updated.annoyances)
            .putBoolean(KEY_BLOCK_3P_COOKIES, updated.blockThirdPartyCookies)
            .putBoolean(KEY_STRIP_TRACKERS, updated.stripTrackingParams)
            .putBoolean(KEY_ANTI_FINGERPRINT, updated.fingerprintHardening)
            .putStringSet(KEY_PAUSED_HOSTS, updated.pausedHosts)
            .apply()
        return updated
    }

    /**
     * Strips cross-site tracking parameters (utm_*, fbclid, gclid, si, pp, igshid, etc.)
     * while preserving functional params (v, list, t, search_query, OAuth state/nonce).
     */
    fun stripTrackingParams(rawUrl: String, config: Config = cachedConfig): String {
        if (!config.enabled || !config.stripTrackingParams) return rawUrl
        val lowerUrl = rawUrl.lowercase(Locale.ROOT)
        val host = extractRawHost(lowerUrl)
        if (host.startsWith("accounts.google.") ||
            host.startsWith("myaccount.google.") ||
            host.startsWith("consent.google.") ||
            host == "accounts.youtube.com" ||
            lowerUrl.contains("/signin") ||
            lowerUrl.contains("/accounts/setsid") ||
            lowerUrl.contains("/servicelogin") ||
            lowerUrl.contains("/o/oauth2")
        ) {
            return rawUrl
        }
        val qIdx = rawUrl.indexOf('?')
        if (qIdx < 0) return rawUrl
        val hashIdx = rawUrl.indexOf('#', qIdx)
        val base = rawUrl.substring(0, qIdx)
        val query = if (hashIdx >= 0) rawUrl.substring(qIdx + 1, hashIdx) else rawUrl.substring(qIdx + 1)
        val fragment = if (hashIdx >= 0) rawUrl.substring(hashIdx) else ""
        if (query.isBlank()) return rawUrl
        var stripped = false
        val kept = ArrayList<String>()
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val key = part.substringBefore('=').lowercase(Locale.ROOT)
            if (TRACKING_QUERY_PARAMS.contains(key) || key.startsWith("utm_")) {
                stripped = true
            } else {
                kept.add(part)
            }
        }
        if (!stripped) return rawUrl
        return if (kept.isEmpty()) base + fragment else "$base?${kept.joinToString("&")}$fragment"
    }

    /**
     * Privacy hardening JS injected before page scripts:
     * - Exposes DNT & Global Privacy Control (GPC) signals
     * - Drops navigator.sendBeacon calls targeting ad/telemetry endpoints
     * - Neutralizes battery/hardware fingerprinting APIs
     */
    fun buildPrivacyHardeningJs(context: Context, pageUrl: String?): String {
        val cfg = ensureLoaded(context)
        if (!cfg.enabled || !cfg.fingerprintHardening) return ""
        if (isSitePaused(context, pageUrl)) return ""
        return "(function(){try{" +
            "if(window.__tbPrivacyShieldInstalled)return;window.__tbPrivacyShieldInstalled=true;" +
            "try{Object.defineProperty(navigator,'doNotTrack',{get:function(){return '1';},configurable:true});}catch(e){}" +
            "try{Object.defineProperty(navigator,'globalPrivacyControl',{get:function(){return true;},configurable:true});}catch(e){}" +
            "try{if(navigator.getBattery){navigator.getBattery=function(){return Promise.resolve({charging:true,chargingTime:0,dischargingTime:Infinity,level:1,addEventListener:function(){},removeEventListener:function(){}});};}}catch(e){}" +
            "try{Object.defineProperty(navigator,'hardwareConcurrency',{get:function(){return 4;},configurable:true});}catch(e){}" +
            "try{Object.defineProperty(navigator,'deviceMemory',{get:function(){return 4;},configurable:true});}catch(e){}" +
            "try{if(navigator.sendBeacon){var ob=navigator.sendBeacon.bind(navigator);" +
            "navigator.sendBeacon=function(u,d){try{var s=String(u||'').toLowerCase();" +
            "if(s.indexOf('log_event')!==-1||s.indexOf('stats/ads')!==-1||s.indexOf('stats/qoe')!==-1||s.indexOf('doubleclick')!==-1||s.indexOf('google-analytics')!==-1||s.indexOf('facebook.com/tr')!==-1||s.indexOf('clarity.ms')!==-1||s.indexOf('hotjar')!==-1||s.indexOf('pagead')!==-1){" +
            "if(window.TbStreamSniffer&&window.TbStreamSniffer.onAdBlocked){window.TbStreamSniffer.onAdBlocked(1);}" +
            "return true;}}catch(e){}return ob(u,d);};}}catch(e){}" +
            "}catch(e){}})();"
    }

    fun normalizeHost(urlOrHost: String?): String {
        if (urlOrHost.isNullOrBlank()) return ""
        val trimmed = urlOrHost.trim().lowercase(Locale.ROOT)
        val host = if (trimmed.contains("://")) {
            extractRawHost(trimmed)
        } else {
            trimmed.substringBefore('/').substringBefore('?').substringBefore(':')
        }
        return host.removePrefix("www.").removePrefix("m.")
    }

    fun isSitePaused(context: Context? = null, pageUrlOrHost: String?): Boolean {
        val host = normalizeHost(pageUrlOrHost)
        if (host.isEmpty()) return false
        return getConfig(context).pausedHosts.contains(host)
    }

    fun toggleSitePaused(context: Context, pageUrlOrHost: String?): Boolean {
        val host = normalizeHost(pageUrlOrHost)
        if (host.isEmpty()) return false
        var nowPaused = false
        updateConfig(context) { cur ->
            val next = cur.pausedHosts.toMutableSet()
            if (next.contains(host)) {
                next.remove(host)
                nowPaused = false
            } else {
                next.add(host)
                nowPaused = true
            }
            cur.copy(pausedHosts = next)
        }
        return nowPaused
    }

    fun recordBlocked(context: Context?, count: Int = 1): Int {
        val delta = count.coerceAtLeast(1)
        val sess = sessionBlocked.addAndGet(delta)
        val total = lifetimeBlocked.addAndGet(delta.toLong())
        if (context != null && (sess == 1 || sess % 5 == 0)) {
            try {
                context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_LIFETIME_BLOCKED, total)
                    .apply()
            } catch (_: Exception) {}
        }
        return sess
    }

    fun getSessionBlockedCount(): Int = sessionBlocked.get()
    fun getLifetimeBlockedCount(): Long = lifetimeBlocked.get()

    /**
     * Evaluates a network URL against active uBlock Origin Lite declarative rules.
     * Optimized for high-frequency calls from WebViewClient.shouldInterceptRequest.
     */
    fun evaluateRequest(rawUrl: String?, pageUrlOrHost: String? = null, config: Config = cachedConfig): BlockDecision {
        if (rawUrl.isNullOrBlank() || !config.enabled) return BlockDecision(false)
        if (!pageUrlOrHost.isNullOrBlank() && config.pausedHosts.isNotEmpty()) {
            val cached = cachedPageHostPair
            val pageHost = if (cached != null && cached.first == pageUrlOrHost) {
                cached.second
            } else {
                normalizeHost(pageUrlOrHost).also { cachedPageHostPair = pageUrlOrHost to it }
            }
            if (pageHost.isNotEmpty() && config.pausedHosts.contains(pageHost)) {
                return BlockDecision(false)
            }
        }

        val lower = rawUrl.lowercase(Locale.ROOT)
        val host = extractRawHost(lower)
        if (host.isNotEmpty() && STATIC_ALLOW_CDN_HOSTS.contains(host)) {
            return BlockDecision(false)
        }

        val isYtOrGoogleOrGooglevideo = host.endsWith("youtube.com") ||
            host.endsWith("google.com") ||
            host.endsWith("googlevideo.com")

        // 1) ARMAC-O Ad Shield Video & Stream Ad Rules
        if (config.ublockYouTube) {
            if (host.isNotEmpty() && matchesHostSet(host, YOUTUBE_AD_HOSTS)) {
                return BlockDecision(true, "MGarmac-o Ad Shield", host)
            }
            if (isYtOrGoogleOrGooglevideo) {
                for (pathRule in YOUTUBE_AD_PATHS) {
                    if (lower.contains(pathRule)) {
                        return BlockDecision(true, "MGarmac-o Ad Shield", pathRule)
                    }
                }
                if (host.endsWith("googlevideo.com") &&
                    lower.contains("googlevideo.com/videoplayback") &&
                    (lower.contains("&oad=") || lower.contains("?oad=") || lower.contains("adformat=") ||
                        lower.contains("&ad_type=") || lower.contains("is_ad=1") || lower.contains("&adurl="))
                ) {
                    return BlockDecision(true, "MGarmac-o Ad Shield", "googlevideo:adformat")
                }
            }
        }

        // 2) EasyList Ad Network Rules
        if (config.easyList && host.isNotEmpty() && matchesHostSet(host, EASYLIST_HOSTS)) {
            return BlockDecision(true, "EasyList", host)
        }

        // 3) EasyPrivacy & Peter Lowe Tracker Rules
        if (config.easyPrivacy) {
            if (host.isNotEmpty() && matchesHostSet(host, EASYPRIVACY_HOSTS)) {
                return BlockDecision(true, "EasyPrivacy", host)
            }
            if (host.endsWith("youtube.com") ||
                host == "play.google.com" ||
                host.endsWith("facebook.com") ||
                lower.contains("/collect")
            ) {
                for (pathRule in PRIVACY_PATHS) {
                    if (lower.contains(pathRule)) {
                        return BlockDecision(true, "EasyPrivacy", pathRule)
                    }
                }
            }
        }

        // 4) ARMAC-O Annoyances & Consent Banners (active when enabled or in Complete mode)
        if ((config.annoyances || config.mode == FilterMode.COMPLETE) &&
            host.isNotEmpty() && matchesHostSet(host, ANNOYANCE_HOSTS)
        ) {
            return BlockDecision(true, "MGarmac-o Annoyances", host)
        }

        return BlockDecision(false)
    }

    private fun extractRawHost(lowerUrl: String): String {
        val schemeIdx = lowerUrl.indexOf("://")
        val start = if (schemeIdx >= 0) schemeIdx + 3 else 0
        val end = lowerUrl.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) lowerUrl.length else it }
        if (end <= start) return ""
        return lowerUrl.substring(start, end).substringAfter('@').substringBefore(':')
    }

    private fun matchesHostSet(host: String, rules: Set<String>): Boolean {
        if (rules.contains(host)) return true
        var dot = host.indexOf('.')
        while (dot > 0 && dot < host.length - 1) {
            val parent = host.substring(dot + 1)
            if (rules.contains(parent)) return true
            dot = host.indexOf('.', dot + 1)
        }
        return false
    }

    /**
     * Generates the uBOL cosmetic CSS + scriptlet injection payload for Optimal & Complete modes.
     * In BASIC mode, returns empty string (pure network blocking, zero DOM scripts).
     */
    fun buildCosmeticAndScriptletJs(context: Context, pageUrl: String?): String {
        val cfg = ensureLoaded(context)
        if (!cfg.enabled || cfg.mode == FilterMode.BASIC) return ""
        if (isSitePaused(context, pageUrl)) return ""

        val includeAnnoyances = cfg.annoyances || cfg.mode == FilterMode.COMPLETE
        val annoyanceCss = if (includeAnnoyances) {
            "ytm-mealbar-promo-renderer,ytm-upsell-dialog-renderer,tp-yt-paper-dialog:has(ytm-upsell-dialog-renderer)," +
                "ytm-open-app-button,ytm-banner-promo-renderer,.open-in-app-button," +
                "yt-mealbar-promo-renderer,ytd-popup-container tp-yt-iron-overlay-backdrop," +
                "[id*=\"cookie-banner\"],[class*=\"cookie-consent\"],[id*=\"onetrust\"],[class*=\"consent-banner\"]" +
                "{display:none!important;height:0!important;opacity:0!important;pointer-events:none!important;}"
        } else {
            ""
        }

        return "(function(){try{" +
            "if(window.__tbUbolScriptletInstalled)return;window.__tbUbolScriptletInstalled=true;" +
            // uBOL set-constant scriptlets (defuse anti-adblock & ad probe globals)
            "try{Object.defineProperty(window,'adBlockDetected',{get:function(){return false;},set:function(){},configurable:true});}catch(e){}" +
            "try{Object.defineProperty(window,'google_ad_status',{get:function(){return 1;},set:function(){},configurable:true});}catch(e){}" +
            // uBOL Cosmetic CSS Injection (general web ads + optional annoyances)
            "var css='ins.adsbygoogle,[data-ad-slot],[data-ad-client],[id^=\"google_ads_iframe\"]," +
            ".adsbygoogle,.ad-container,.ad-banner,.sponsored-content,.taboola-widget,.outbrain-widget," +
            "iframe[src*=\"doubleclick.net\"],iframe[src*=\"googlesyndication.com\"]," +
            "ytd-enforcement-message-view-model,ytm-promoted-sparkles-web-renderer,ytm-ad-slot-renderer,ad-slot-renderer," +
            "ytd-ad-slot-renderer,ytd-in-feed-ad-layout-renderer,ytd-promoted-sparkles-web-renderer,ytd-banner-promo-renderer," +
            "ytm-reel-ad-renderer,ad-avatar-lockup-view-model,ad-badge-view-model,ytm-brand-video-shelf-renderer," +
            ".ytp-ad-module,.ytp-ad-overlay-slot,.ytp-ad-player-overlay-layout,.ytp-ad-action-interstitial" +
            "{display:none!important;visibility:hidden!important;opacity:0!important;background:transparent!important;height:0!important;max-height:0!important;pointer-events:none!important;}" +
            annoyanceCss + "';" +
            "var st=document.getElementById('tb-ubol-cosmetic-css');" +
            "if(!st){st=document.createElement('style');st.id='tb-ubol-cosmetic-css';(document.head||document.documentElement).appendChild(st);}" +
            "st.textContent=css;" +
            "}catch(e){}})();"
    }

    fun statusJson(context: Context, pageUrlOrHost: String? = null): String {
        val cfg = ensureLoaded(context)
        val host = normalizeHost(pageUrlOrHost)
        val pausedForSite = host.isNotEmpty() && cfg.pausedHosts.contains(host)
        val pausedArr = JSONArray()
        cfg.pausedHosts.forEach { pausedArr.put(it) }
        return JSONObject()
            .put("enabled", cfg.enabled)
            .put("mode", cfg.mode.id)
            .put("modeLabel", cfg.mode.label)
            .put("modeSummary", cfg.mode.summary)
            .put("ublockYouTube", cfg.ublockYouTube)
            .put("easyList", cfg.easyList)
            .put("easyPrivacy", cfg.easyPrivacy)
            .put("annoyances", cfg.annoyances)
            .put("blockThirdPartyCookies", cfg.blockThirdPartyCookies)
            .put("stripTrackingParams", cfg.stripTrackingParams)
            .put("fingerprintHardening", cfg.fingerprintHardening)
            .put("activeRuleCount", cfg.activeRuleCount())
            .put("sessionBlocked", sessionBlocked.get())
            .put("lifetimeBlocked", lifetimeBlocked.get())
            .put("host", host)
            .put("pausedForSite", pausedForSite)
            .put("pausedHosts", pausedArr)
            .toString()
    }
}
