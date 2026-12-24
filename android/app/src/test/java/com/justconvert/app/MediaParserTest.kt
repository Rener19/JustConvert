package com.justconvert.app

import com.justconvert.app.data.MediaParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaParserTest {

    @Test
    fun extractUrl_handlesShareSheetText() {
        assertEquals(
            "https://youtu.be/dQw4w9WgXcQ?si=abc123",
            MediaParser.extractUrl("Check out this video! https://youtu.be/dQw4w9WgXcQ?si=abc123"),
        )
        assertEquals(
            "https://www.youtube.com/watch?v=abc",
            MediaParser.extractUrl("  https://www.youtube.com/watch?v=abc.  "),
        )
        assertNull(MediaParser.extractUrl("No link here"))
        assertNull(MediaParser.extractUrl("   "))
    }

    @Test
    fun isPlaylistUrl_distinguishesPlaylistFromWatchUrl() {
        assertTrue(MediaParser.isPlaylistUrl("https://www.youtube.com/playlist?list=PL12345"))
        assertTrue(MediaParser.isPlaylistUrl("https://music.youtube.com/playlist?list=OLAK5uy"))
        assertFalse(MediaParser.isPlaylistUrl("https://www.youtube.com/watch?v=abc&list=PL12345"))
        assertFalse(MediaParser.isPlaylistUrl("https://youtu.be/abc"))
    }

    @Test
    fun isValidYouTubeUrl_acceptsYouTubeAndRejectsInjectionOrNonHttp() {
        assertTrue(MediaParser.isValidYouTubeUrl("https://www.youtube.com/watch?v=jNQXAC9IVRw"))
        assertTrue(MediaParser.isValidYouTubeUrl("https://youtu.be/jNQXAC9IVRw?si=abc"))
        assertTrue(MediaParser.isValidYouTubeUrl("https://m.youtube.com/shorts/abc123"))
        assertTrue(MediaParser.isValidYouTubeUrl("https://music.youtube.com/playlist?list=PL123"))

        assertFalse(MediaParser.isValidYouTubeUrl("--exec=id"))
        assertFalse(MediaParser.isValidYouTubeUrl("file:///etc/passwd"))
        assertFalse(MediaParser.isValidYouTubeUrl("https://example.com/watch?v=123"))
        assertFalse(MediaParser.isValidYouTubeUrl("javascript:alert(1)"))
        assertFalse(MediaParser.isValidYouTubeUrl("   "))
    }

    @Test
    fun sanitizeAndUniqueFileName_preventsCollisionsAndLongPaths() {
        assertEquals("My Video Part 1", MediaParser.sanitizeFileName("My Video: Part #1!  "))
        assertEquals("JustConvert_Output", MediaParser.sanitizeFileName("🔥🔥🔥..."))
        assertEquals(40, MediaParser.sanitizeFileName("A".repeat(150), maxLen = 40).length)

        val used = mutableSetOf<String>()
        assertEquals("Track.mp3", MediaParser.uniqueFileName("Track", ".mp3", used))
        assertEquals("Track (2).mp3", MediaParser.uniqueFileName("Track", ".mp3", used))
        assertEquals("Track (3).mp3", MediaParser.uniqueFileName("Track", ".mp3", used))
    }

    @Test
    fun formattingHelpers_produceCleanOutput() {
        assertEquals("H.264", MediaParser.friendlyCodec("avc1.640028"))
        assertEquals("VP9", MediaParser.friendlyCodec("vp09.00.51.08"))
        assertEquals("AV1", MediaParser.friendlyCodec("av01.0.08M.08"))
        assertEquals("Opus", MediaParser.friendlyCodec("opus"))
        assertEquals("AAC", MediaParser.friendlyCodec("mp4a.40.2"))

        assertEquals("512 B", MediaParser.formatFileSize(512))
        assertEquals("42.8 MB", MediaParser.formatFileSize(44_879_052))
        assertEquals("3:05", MediaParser.formatDuration(185))
        assertEquals("1:02:09", MediaParser.formatDuration(3729))
    }

    @Test
    fun parseMediaInfoJson_sortsVideoAndAudioStreamsCorrectly() {
        val sampleJson = """
            {
              "title": "Demo Guitar Lesson",
              "uploader": "Guitar Channel",
              "duration": 245,
              "thumbnail": "https://i.ytimg.com/vi/abc/maxresdefault.jpg",
              "formats": [
                {"format_id": "248", "ext": "webm", "height": 1080, "fps": 30, "vcodec": "vp9", "acodec": "none", "filesize": 25000000},
                {"format_id": "137", "ext": "mp4", "height": 1080, "fps": 30, "vcodec": "avc1.640028", "acodec": "none", "filesize": 30000000},
                {"format_id": "136", "ext": "mp4", "height": 720, "fps": 60, "vcodec": "avc1.4d401f", "acodec": "none", "filesize": 18000000},
                {"format_id": "140", "ext": "m4a", "vcodec": "none", "acodec": "mp4a.40.2", "abr": 128, "filesize": 4000000},
                {"format_id": "251", "ext": "webm", "vcodec": "none", "acodec": "opus", "abr": 160, "filesize": 5000000}
              ]
            }
        """.trimIndent()

        val info = MediaParser.parseMediaInfoJson("https://youtu.be/abc", sampleJson, isPlaylistRequest = false)
        assertFalse(info.isPlaylist)
        assertEquals("Demo Guitar Lesson", info.title)
        assertEquals("Guitar Channel", info.uploader)
        assertEquals(3, info.videoStreams.size)
        // H.264 1080p ranked ahead of VP9 1080p
        assertEquals("137", info.videoStreams[0].formatId)
        assertEquals("H.264", info.videoStreams[0].codecLabel)
        assertEquals("248", info.videoStreams[1].formatId)
        assertEquals("136", info.videoStreams[2].formatId)
        // Opus 160kbps ranked ahead of AAC 128kbps
        assertEquals(2, info.audioStreams.size)
        assertEquals("251", info.audioStreams[0].formatId)
        assertEquals("140", info.audioStreams[1].formatId)
    }

    @Test
    fun parseMediaInfoJson_parsesPlaylistAndSkipsDeletedEntries() {
        val playlistJson = """
            {
              "_type": "playlist",
              "title": "Chill Beats",
              "uploader": "LoFi Radio",
              "entries": [
                {"id": "vid1", "title": "Track One", "duration": 180},
                {"id": "vid2", "title": "[Deleted video]"},
                {"id": "vid3", "title": "[Private video]"},
                {"id": "vid3b", "title": "[Unavailable video]"},
                {"id": "vid3c", "title": "Region Blocked Song", "availability": "unavailable"},
                {"id": "vid4", "title": "Track Two", "url": "https://www.youtube.com/watch?v=vid4", "duration": 210}
              ]
            }
        """.trimIndent()

        val info = MediaParser.parseMediaInfoJson(
            "https://www.youtube.com/playlist?list=PL1",
            playlistJson,
            isPlaylistRequest = true,
        )
        assertTrue(info.isPlaylist)
        assertEquals("Chill Beats", info.title)
        assertEquals(2, info.playlistEntries.size)
        assertEquals("https://www.youtube.com/watch?v=vid1", info.playlistEntries[0].url)
        assertEquals("https://www.youtube.com/watch?v=vid4", info.playlistEntries[1].url)
        assertEquals("https://i.ytimg.com/vi/vid1/hqdefault.jpg", info.thumbnailUrl)
    }
}
