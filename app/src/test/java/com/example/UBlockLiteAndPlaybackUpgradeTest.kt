package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UBlockLiteAndPlaybackUpgradeTest {

    @Test
    fun uBlockLiteBlocksYouTubeAdsAndAllowsRealStreams() {
        val cfg = UBlockLiteEngine.Config(enabled = true, mode = UBlockLiteEngine.FilterMode.OPTIMAL)

        assertTrue(UBlockLiteEngine.evaluateRequest("https://googleads.g.doubleclick.net/pagead/id", "https://m.youtube.com/", cfg).blocked)
        assertTrue(UBlockLiteEngine.evaluateRequest("https://www.youtube.com/youtubei/v1/player/ad_break", "https://m.youtube.com/", cfg).blocked)
        assertTrue(UBlockLiteEngine.evaluateRequest("https://rr1---sn.googlevideo.com/videoplayback?expire=1&oad=1", "https://m.youtube.com/", cfg).blocked)
        assertTrue(UBlockLiteEngine.evaluateRequest("https://cdn.taboola.com/libtrc/feed.js", "https://example.com/", cfg).blocked)
        assertTrue(UBlockLiteEngine.evaluateRequest("https://www.google-analytics.com/g/collect", "https://example.com/", cfg).blocked)
        assertTrue(UBlockLiteEngine.evaluateRequest("https://cdn.cookielaw.org/scripttemplates/otSDKStub.js", "https://example.com/", cfg).blocked)

        // Real video & audio playback (including standard CDN ctier=L streams) must never be blocked
        assertFalse(UBlockLiteEngine.evaluateRequest("https://rr1---sn.googlevideo.com/videoplayback?expire=999&itag=251&mime=audio/webm", "https://m.youtube.com/", cfg).blocked)
        assertFalse(UBlockLiteEngine.evaluateRequest("https://rr1---sn.googlevideo.com/videoplayback?expire=999&itag=140&ctier=L&mime=audio/mp4", "https://m.youtube.com/", cfg).blocked)
        assertTrue(UBlockLiteEngine.evaluateRequest("https://rr1---sn.googlevideo.com/videoplayback?expire=999&itag=140&adformat=15_2_1", "https://m.youtube.com/", cfg).blocked)
        assertFalse(UBlockLiteEngine.evaluateRequest("https://i.ytimg.com/vi/K4DyBUG242c/hqdefault.jpg", "https://m.youtube.com/", cfg).blocked)
    }

    @Test
    fun uBlockLiteRespectsPausedHostAndDisabledState() {
        val pausedCfg = UBlockLiteEngine.Config(
            enabled = true,
            mode = UBlockLiteEngine.FilterMode.COMPLETE,
            pausedHosts = setOf("youtube.com")
        )
        assertFalse(UBlockLiteEngine.evaluateRequest("https://googleads.g.doubleclick.net/pagead/id", "https://m.youtube.com/watch?v=K4DyBUG242c", pausedCfg).blocked)
        assertTrue(UBlockLiteEngine.evaluateRequest("https://googleads.g.doubleclick.net/pagead/id", "https://news.example.org/", pausedCfg).blocked)

        val disabledCfg = UBlockLiteEngine.Config(enabled = false)
        assertFalse(UBlockLiteEngine.evaluateRequest("https://googleads.g.doubleclick.net/pagead/id", "https://m.youtube.com/", disabledCfg).blocked)
        assertEquals(0, disabledCfg.activeRuleCount())
    }

    @Test
    fun vocalStudioProfileProvidesCrispVocalPresence() {
        val vocal = ListeningEffects.Profile.fromId("vocal_studio")
        assertEquals(ListeningEffects.Profile.VOCAL_STUDIO, vocal)
        assertEquals(ListeningEffects.Profile.VOCAL_STUDIO, ListeningEffects.Profile.fromId("vocal"))
        assertTrue(vocal!!.gainAt(3200f, earGuardEnabled = false) > 0)
        assertTrue(vocal.gainAt(65f, earGuardEnabled = false) < 0)
    }

    @Test
    fun innerTubeSearchParserExtractsViewsAndPublishedAge() {
        val sampleJson = """
            {
              "contents": {
                "videoRenderer": {
                  "videoId": "K4DyBUG242c",
                  "title": { "runs": [ { "text": "Cartoon - On & On" } ] },
                  "ownerText": { "runs": [ { "text": "NoCopyrightSounds" } ] },
                  "lengthText": { "simpleText": "3:28" },
                  "shortViewCountText": { "simpleText": "540M views" },
                  "publishedTimeText": { "simpleText": "9 years ago" }
                }
              }
            }
        """.trimIndent()
        val arr = YouTubeGatewayClient.parseInnerTubeSearchResults(sampleJson)
        assertEquals(1, arr.length())
        val first = arr.getJSONObject(0)
        assertEquals("K4DyBUG242c", first.getString("videoId"))
        assertEquals("540M views", first.getString("viewsText"))
        assertEquals("9 years ago", first.getString("publishedText"))
        assertEquals(208L, first.getLong("duration"))
    }

    @Test
    fun uBlockLiteFastAllowsStaticCdnAssetsAndNormalizesPlaybackSpeed() {
        val cfg = UBlockLiteEngine.Config(enabled = true, mode = UBlockLiteEngine.FilterMode.COMPLETE)
        assertFalse(UBlockLiteEngine.evaluateRequest("https://i.ytimg.com/vi/K4DyBUG242c/mqdefault.jpg", "https://m.youtube.com/watch?v=K4DyBUG242c", cfg).blocked)
        assertFalse(UBlockLiteEngine.evaluateRequest("https://yt3.ggpht.com/ytc/avatar=s88-c-k-c0x00ffffff-no-rj", "https://m.youtube.com/", cfg).blocked)
        assertFalse(UBlockLiteEngine.evaluateRequest("https://fonts.gstatic.com/s/roboto/v30/KFOmCnqEu92Fr1Mu4mxK.woff2", "https://m.youtube.com/", cfg).blocked)
        assertTrue(UBlockLiteEngine.evaluateRequest("https://www.youtube.com/youtubei/v1/log_event?alt=json", "https://m.youtube.com/", cfg).blocked)

        assertEquals(1.0f, YouTubeActivity.normalizePlaybackSpeed(Float.NaN), 0.001f)
        assertEquals(0.75f, YouTubeActivity.normalizePlaybackSpeed(0.25f), 0.001f)
        assertEquals(1.25f, YouTubeActivity.normalizePlaybackSpeed(1.24f), 0.001f)
        assertEquals(1.5f, YouTubeActivity.normalizePlaybackSpeed(1.55f), 0.001f)
        assertEquals(2.0f, YouTubeActivity.normalizePlaybackSpeed(4.0f), 0.001f)
    }
}
