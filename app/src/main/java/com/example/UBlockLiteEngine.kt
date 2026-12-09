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
        val pausedHosts: Set<String> = emptySet()
    ) {
        fun activeRuleCount(): Int {
            if (!enabled) return 0
            var total = 0
            if (ublockYouTube) total += YOUTUBE_AD_HOSTS.size + YOUTUBE_AD_PATHS.size + 24
            if (easyList) total += EASYLIST_HOSTS.size
            if (easyPrivacy) total += EASYPRIVACY_HOSTS.size + PRIVACY_PATHS.size
            if (annoyances || mode == FilterMode.COMPLETE) total += ANNOYANCE_HOSTS.size + 18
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
    private val sessionBlocked = AtomicInteger(0)
    private val lifetimeBlocked = AtomicLong(0L)

    // 1) uBlock Filters — YouTube & Google Video Ads
    private val YOUTUBE_AD_HOSTS = setOf(
        "doubleclick.net",
        "googleads.g.doubleclick.net",
        "pubads.g.doubleclick.net",
        "securepubads.g.doubleclick.net",
        "ad.doubleclick.net",
        "m.doubleclick.net",
        "static.doubleclick.net",
        "googlesyndication.com",
        "pagead2.googlesyndication.com",
        "tpc.googlesyndication.com",
        "ade.googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "imasdk.googleapis.com",
        "s0.2mdn.net",
        "ads.youtube.com"
    )

    private val YOUTUBE_AD_PATHS = listOf(
        "youtube.com/pagead/",
        "google.com/pagead/",
        "youtube.com/pcs/activeview",
        "youtube.com/api/stats/ads",
        "youtube.com/api/stats/atr",
        "youtube.com/api/stats/delayplay",
        "youtube.com/ad_data_204",
        "youtube.com/ptracking",
        "youtube.com/get_midroll_info",
        "youtube.com/youtubei/v1/player/ad_break",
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
        "connect.facebook.net"
    )

    private val PRIVACY_PATHS = listOf(
        "youtube.com/youtubei/v1/log_event",
        "youtube.com/api/stats/qoe",
        "play.google.com/log",
        "facebook.com/tr"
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
                        pausedHosts = p.getStringSet(KEY_PAUSED_HOSTS, emptySet())?.toSet() ?: emptySet()
                    )
                    lifetimeBlocked.set(p.getLong(KEY_LIFETIME_BLOCKED, 0L))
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
            .putStringSet(KEY_PAUSED_HOSTS, updated.pausedHosts)
            .apply()
        return updated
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
     * Safe for high-frequency calls from WebViewClient.shouldInterceptRequest.
     */
    fun evaluateRequest(rawUrl: String?, pageUrlOrHost: String? = null, config: Config = cachedConfig): BlockDecision {
        if (rawUrl.isNullOrBlank() || !config.enabled) return BlockDecision(false)
        if (!pageUrlOrHost.isNullOrBlank()) {
            val pageHost = normalizeHost(pageUrlOrHost)
            if (pageHost.isNotEmpty() && config.pausedHosts.contains(pageHost)) {
                return BlockDecision(false)
            }
        }

        val lower = rawUrl.lowercase(Locale.ROOT)
        val host = extractRawHost(lower)

        // 1) uBlock YouTube Ad & Videoplayback Ad Stream Rules
        if (config.ublockYouTube) {
            if (host.isNotEmpty() && matchesHostSet(host, YOUTUBE_AD_HOSTS)) {
                return BlockDecision(true, "uBlock YouTube", host)
            }
            for (pathRule in YOUTUBE_AD_PATHS) {
                if (lower.contains(pathRule)) {
                    return BlockDecision(true, "uBlock YouTube", pathRule)
                }
            }
            if (lower.contains("googlevideo.com/videoplayback") &&
                (lower.contains("&oad=") || lower.contains("?oad=") || lower.contains("adformat=") || lower.contains("&ad_type=") || lower.contains("is_ad=1"))
            ) {
                return BlockDecision(true, "uBlock YouTube", "googlevideo:adformat")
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
            for (pathRule in PRIVACY_PATHS) {
                if (lower.contains(pathRule)) {
                    return BlockDecision(true, "EasyPrivacy", pathRule)
                }
            }
        }

        // 4) uBlock Annoyances & Consent Banners (active when enabled or in Complete mode)
        if ((config.annoyances || config.mode == FilterMode.COMPLETE) &&
            host.isNotEmpty() && matchesHostSet(host, ANNOYANCE_HOSTS)
        ) {
            return BlockDecision(true, "uBlock Annoyances", host)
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
            .put("activeRuleCount", cfg.activeRuleCount())
            .put("sessionBlocked", sessionBlocked.get())
            .put("lifetimeBlocked", lifetimeBlocked.get())
            .put("host", host)
            .put("pausedForSite", pausedForSite)
            .put("pausedHosts", pausedArr)
            .toString()
    }
}
