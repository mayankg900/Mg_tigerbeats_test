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
class MultiPlatformMusicResolverTest {

    @Test
    fun detectPlatform_identifiesAllSupportedMusicSocialDirectAndQueryInputs() {
        assertEquals(MediaLink.Platform.YOUTUBE, MediaLink.detectPlatform("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals(MediaLink.Platform.YOUTUBE, MediaLink.detectPlatform("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals(MediaLink.Platform.SPOTIFY, MediaLink.detectPlatform("https://open.spotify.com/track/0VjIjW4GlUZAMYd2vXMi3b"))
        assertEquals(MediaLink.Platform.SPOTIFY, MediaLink.detectPlatform("https://spotify.link/AbCdEf123"))
        assertEquals(MediaLink.Platform.SPOTIFY, MediaLink.detectPlatform("https://spotify.app.link/XyZ123"))
        assertEquals(MediaLink.Platform.APPLE_MUSIC, MediaLink.detectPlatform("https://music.apple.com/us/album/after-hours/1499378108?i=1499378607"))
        assertEquals(MediaLink.Platform.SOUNDCLOUD, MediaLink.detectPlatform("https://soundcloud.com/artist-name/track-name"))
        assertEquals(MediaLink.Platform.SOUNDCLOUD, MediaLink.detectPlatform("https://on.soundcloud.com/short123"))
        assertEquals(MediaLink.Platform.BANDCAMP, MediaLink.detectPlatform("https://artist.bandcamp.com/track/cool-song"))
        assertEquals(MediaLink.Platform.DEEZER, MediaLink.detectPlatform("https://www.deezer.com/track/123456789"))
        assertEquals(MediaLink.Platform.TIDAL, MediaLink.detectPlatform("https://listen.tidal.com/track/987654321"))
        assertEquals(MediaLink.Platform.JIOSAAVN, MediaLink.detectPlatform("https://www.jiosaavn.com/song/tum-hi-ho/ABC123"))
        assertEquals(MediaLink.Platform.SHAZAM, MediaLink.detectPlatform("https://www.shazam.com/track/123456/song-name"))
        assertEquals(MediaLink.Platform.SOCIAL_VIDEO, MediaLink.detectPlatform("https://www.instagram.com/reel/ABC123xyz/"))
        assertEquals(MediaLink.Platform.SOCIAL_VIDEO, MediaLink.detectPlatform("https://www.tiktok.com/@user/video/123456789"))
        assertEquals(MediaLink.Platform.SOCIAL_VIDEO, MediaLink.detectPlatform("https://x.com/user/status/123456789"))
        assertEquals(MediaLink.Platform.SOCIAL_VIDEO, MediaLink.detectPlatform("https://twitter.com/user/status/123456789"))
        assertEquals(MediaLink.Platform.SOCIAL_VIDEO, MediaLink.detectPlatform("https://www.facebook.com/watch/?v=123456"))
        assertEquals(MediaLink.Platform.SOCIAL_VIDEO, MediaLink.detectPlatform("https://vimeo.com/123456789"))
        assertEquals(MediaLink.Platform.SOCIAL_VIDEO, MediaLink.detectPlatform("https://www.dailymotion.com/video/x8abcde"))
        assertEquals(MediaLink.Platform.SOCIAL_VIDEO, MediaLink.detectPlatform("https://www.reddit.com/r/videos/comments/abc123/test/"))
        assertEquals(MediaLink.Platform.SOCIAL_VIDEO, MediaLink.detectPlatform("https://www.twitch.tv/videos/123456789"))
        assertEquals(MediaLink.Platform.DIRECT_MEDIA, MediaLink.detectPlatform("https://cdn.example.com/audio/song.mp3"))
        assertEquals(MediaLink.Platform.SEARCH_QUERY, MediaLink.detectPlatform("Blinding Lights The Weeknd"))
    }

    @Test
    fun shareTextExtraction_andHttpToHttpsUpgradeWorkForPublicHosts() {
        val shareText = "Check out Blinding Lights by The Weeknd! http://open.spotify.com/track/0VjIjW4GlUZAMYd2vXMi3b)."
        val extracted = MediaLink.extractEmbeddedUrl(shareText)
        assertEquals("https://open.spotify.com/track/0VjIjW4GlUZAMYd2vXMi3b", extracted)
        assertEquals(
            "https://open.spotify.com/track/0VjIjW4GlUZAMYd2vXMi3b",
            MediaLink.canonicalOrQuery(shareText)
        )
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            MediaLink.canonicalOrQuery("Listen to this http://youtu.be/dQw4w9WgXcQ!")
        )
        assertEquals(
            "Blinding Lights The Weeknd",
            MediaLink.canonicalOrQuery("  Blinding   Lights  The Weeknd  ")
        )
    }

    @Test
    fun ssrfValidation_blocksPrivateIpsLoopbackLocalhostAndDangerousSchemes() {
        val blocked = listOf(
            "http://127.0.0.1/audio.mp3",
            "https://127.0.0.1/audio.mp3",
            "https://localhost/audio.mp3",
            "https://10.0.0.5/track.flac",
            "https://172.16.4.12/track.m4a",
            "https://192.168.1.10/song.wav",
            "https://169.254.169.254/latest/meta-data/",
            "https://[::1]/audio.mp3",
            "https://my-nas.local/song.mp3",
            "https://internal.service.internal/song.mp3",
            "https://user:pass@example.com/song.mp3",
            "file:///data/data/com.aistudio.tigerbeats.armaco/cache/last_crash.txt",
            "javascript:alert(1)"
        )
        for (url in blocked) {
            assertNull("canonicalOrDirectMedia must block $url", MediaLink.canonicalOrDirectMedia(url))
            assertNull("canonicalOrQuery must block explicit unsafe URL $url", MediaLink.canonicalOrQuery(url))
        }
        assertFalse(MediaLink.isPlainSearchQuery("127.0.0.1"))
        assertFalse(MediaLink.isPlainSearchQuery("localhost"))
        assertTrue(MediaLink.isPlainSearchQuery("Kesariya Arijit Singh"))
    }

    @Test
    fun htmlMetadataParser_extractsOpenGraphAndJsonLdMusicRecording() {
        val html = """
            <html><head>
              <meta property="og:title" content="Blinding Lights | Spotify" />
              <meta property="og:description" content="The Weeknd · After Hours · Song · 2020" />
              <meta property="og:image" content="https://i.scdn.co/image/ab67616d0000b273cover" />
              <meta property="music:duration" content="200" />
              <script type="application/ld+json">
                {"@context":"https://schema.org","@type":"MusicRecording","name":"Blinding Lights","byArtist":{"@type":"MusicGroup","name":"The Weeknd"},"duration":"PT3M20S","image":"https://i.scdn.co/image/hd_cover"}
              </script>
            </head></html>
        """.trimIndent()
        val meta = MultiPlatformMusicResolver.parseHtmlMetadata(MediaLink.Platform.SPOTIFY, html)
        assertNotNull(meta)
        assertEquals("Blinding Lights", meta!!.title)
        assertEquals("The Weeknd", meta.artist)
        assertEquals(200, meta.durationSec)
        assertEquals("https://i.scdn.co/image/hd_cover", meta.coverArtUrl)
        assertEquals(200, MultiPlatformMusicResolver.parseIsoDurationSec("PT3M20S"))
        assertEquals(
            "1499378607",
            MultiPlatformMusicResolver.extractAppleMusicTrackId("https://music.apple.com/us/album/after-hours/1499378108?i=1499378607")
        )
    }

    @Test
    fun scoreCandidate_prefersOfficialAudioAndDurationMatchOverCoverOrLive() {
        val meta = MultiPlatformMusicResolver.ResolvedTrackMeta(
            platform = MediaLink.Platform.SPOTIFY,
            title = "Blinding Lights",
            artist = "The Weeknd",
            durationSec = 200,
            coverArtUrl = "https://i.scdn.co/image/cover",
            searchQuery = "The Weeknd Blinding Lights"
        )
        val official = MultiPlatformMusicResolver.SearchCandidate(
            videoId = "fHI8X4OXluQ",
            title = "The Weeknd - Blinding Lights (Official Audio)",
            uploader = "The Weeknd - Topic",
            durationSec = 201
        )
        val cover = MultiPlatformMusicResolver.SearchCandidate(
            videoId = "abcDEF12345",
            title = "Blinding Lights (Acoustic Live Cover - Slowed Reverb)",
            uploader = "Random Covers Channel",
            durationSec = 265
        )
        val remix = MultiPlatformMusicResolver.SearchCandidate(
            videoId = "xyzABC98765",
            title = "The Weeknd - Blinding Lights (Club Remix 1 Hour)",
            uploader = "EDM Edits",
            durationSec = 3600
        )

        val officialScore = MultiPlatformMusicResolver.scoreCandidate(official, meta)
        val coverScore = MultiPlatformMusicResolver.scoreCandidate(cover, meta)
        val remixScore = MultiPlatformMusicResolver.scoreCandidate(remix, meta)

        assertTrue("Official audio ($officialScore) must beat cover ($coverScore)", officialScore > coverScore)
        assertTrue("Official audio ($officialScore) must beat remix ($remixScore)", officialScore > remixScore)

        // When the requested song itself is a remix, "remix" must NOT be penalized relative to a version missing it
        val remixMeta = meta.copy(title = "Blinding Lights (Remix)")
        val requestedRemix = MultiPlatformMusicResolver.SearchCandidate(
            videoId = "rEmIx123456",
            title = "The Weeknd - Blinding Lights (Remix) Official Audio",
            uploader = "The WeekndVEVO",
            durationSec = 202
        )
        val wrongCover = requestedRemix.copy(
            videoId = "cOvEr123456",
            title = "The Weeknd - Blinding Lights (Remix) Live Cover",
            uploader = "FanChannel"
        )
        assertTrue(
            MultiPlatformMusicResolver.scoreCandidate(requestedRemix, remixMeta) >
                MultiPlatformMusicResolver.scoreCandidate(wrongCover, remixMeta)
        )
    }

    @Test
    fun platformEngineBucket_separatesPlatformsForAdaptiveMemory() {
        assertEquals(
            ConversionPriorityMemory.BUCKET_ONLINE_ENGINE_YT_AUDIO,
            ConversionPriorityMemory.platformEngineBucket(MediaLink.Platform.YOUTUBE, wantVideo = false)
        )
        assertEquals(
            ConversionPriorityMemory.BUCKET_ONLINE_ENGINE_YT_VIDEO,
            ConversionPriorityMemory.platformEngineBucket(MediaLink.Platform.YOUTUBE, wantVideo = true)
        )
        assertEquals(
            "online_engine_spotify_audio",
            ConversionPriorityMemory.platformEngineBucket(MediaLink.Platform.SPOTIFY, wantVideo = false)
        )
        assertEquals(
            "online_engine_social_video_video",
            ConversionPriorityMemory.platformEngineBucket(MediaLink.Platform.SOCIAL_VIDEO, wantVideo = true)
        )
    }
}
