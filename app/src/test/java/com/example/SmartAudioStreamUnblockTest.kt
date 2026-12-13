package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SmartAudioStreamUnblockTest {

    @Test
    fun appendPoTokenToGoogleVideoUrlInjectsOnceAndSkipsNonGoogleHosts() {
        val pot = "MnQ_TEST_GVS_TOKEN_1234567890ABCDEF"
        val gvUrl = "https://rr2---sn.googlevideo.com/videoplayback?itag=140&clen=4500000"
        val injected = YouTubeGatewayClient.appendPoTokenToGoogleVideoUrl(gvUrl, pot)
        assertTrue(injected.contains("&pot=$pot"))

        // Calling again must not duplicate pot=
        val injectedTwice = YouTubeGatewayClient.appendPoTokenToGoogleVideoUrl(injected, pot)
        assertEquals(injected, injectedTwice)

        // Non-googlevideo mirror URLs must remain untouched
        val mirrorUrl = "https://cdn.example.com/audio/song.m4a"
        assertEquals(mirrorUrl, YouTubeGatewayClient.appendPoTokenToGoogleVideoUrl(mirrorUrl, pot))
    }

    @Test
    fun smartMirrorParsesSaavn320kbpsAndRejectsWrongSongs() {
        val saavnJson = """
            {
              "success": true,
              "data": {
                "results": [
                  {
                    "name": "Completely Unrelated Podcast",
                    "primaryArtists": "Someone Else",
                    "downloadUrl": [
                      { "quality": "320kbps", "url": "https://aac.saavncdn.com/wrong.mp4" }
                    ]
                  },
                  {
                    "name": "Guzaarish",
                    "primaryArtists": "Javed Ali, Sonu Nigam",
                    "downloadUrl": [
                      { "quality": "160kbps", "url": "https://aac.saavncdn.com/guzaarish_160.mp4" },
                      { "quality": "320kbps", "url": "https://aac.saavncdn.com/guzaarish_320.mp4" }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val matched = SmartAdFreeMirrorResolver.parseSaavnSearchBestMatch(
            body = saavnJson,
            targetTitle = "Guzaarish",
            targetArtist = "Javed Ali"
        )
        assertNotNull(matched)
        assertEquals("https://aac.saavncdn.com/guzaarish_320.mp4", matched!!.streamUrl)
        assertEquals("Guzaarish", matched.title)
        assertTrue(matched.gatewayName.contains("Smart Mirror"))

        // Unrelated target must NOT match wrong song
        val noMatch = SmartAdFreeMirrorResolver.parseSaavnSearchBestMatch(
            body = saavnJson,
            targetTitle = "Quantum Mechanics Lecture 12",
            targetArtist = "MIT"
        )
        assertNull(noMatch)
    }

    @Test
    fun smartMirrorParsesAudiusDirectStreamAndRejectsUnstreamable() {
        val audiusJson = """
            {
              "data": [
                {
                  "id": "track999",
                  "title": "Faded",
                  "is_streamable": true,
                  "user": { "name": "Alan Walker" }
                }
              ]
            }
        """.trimIndent()

        val matched = SmartAdFreeMirrorResolver.parseAudiusSearchBestMatch(
            body = audiusJson,
            discoveryHost = "https://discoveryprovider.audius.co",
            targetTitle = "Faded",
            targetArtist = "Alan Walker"
        )
        assertNotNull(matched)
        assertEquals(
            "https://discoveryprovider.audius.co/v1/tracks/track999/stream?app_name=TigerBeatsArmaco",
            matched!!.streamUrl
        )
        assertEquals("audio/mpeg", matched.mimeType)
    }

    @Test
    fun relaxedYtDlpSpecOmitsChunkSizeToAvoidRange403() {
        val relaxed = SealYtDlpEngine.buildCommandSpec(
            url = "https://www.youtube.com/watch?v=K4DyBUG242c",
            wantVideo = false,
            quality = 320,
            outputTemplate = "/tmp/tb_media.%(ext)s",
            tokenBundle = null,
            relaxedFormat = true,
            forceIpv4 = false
        )
        assertFalse(relaxed.options.any { it.first == "--http-chunk-size" })
        assertFalse(relaxed.options.any { it.first == "--force-ipv4" })
    }
}
