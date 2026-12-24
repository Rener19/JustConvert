package com.justconvert.app

import com.justconvert.app.data.DownloadState
import com.justconvert.app.data.JustConvertEngine
import com.justconvert.app.data.MediaFormat
import com.justconvert.app.data.MediaInfo
import com.justconvert.app.data.PlaylistEntry
import com.justconvert.app.service.DownloadSessionBus
import com.justconvert.app.service.PendingDownloadRequest
import com.justconvert.app.ui.ConvertUiState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadReliabilityTest {

    @After
    fun tearDown() {
        DownloadSessionBus.failStart("cleanup")
        DownloadSessionBus.resetIfIdleOrFinished()
    }

    @Test
    fun downloadSessionBus_immediatelyLocksAndRejectsSpamClicksForPlaylists() {
        val playlistInfo = MediaInfo(
            sourceUrl = "https://www.youtube.com/playlist?list=PLTEST",
            title = "Test Playlist",
            uploader = "Tester",
            thumbnailUrl = null,
            durationSeconds = null,
            isPlaylist = true,
            playlistEntries = listOf(
                PlaylistEntry("v1", "Video One", "https://www.youtube.com/watch?v=v1", 60),
                PlaylistEntry("v2", "Video Two", "https://www.youtube.com/watch?v=v2", 90),
            ),
        )
        val req = PendingDownloadRequest(
            mediaInfo = playlistInfo,
            format = MediaFormat.MP4,
            videoFormatId = null,
            audioFormatId = null,
        )

        assertTrue(DownloadSessionBus.tryBegin(req))
        val active = DownloadSessionBus.state.value
        assertTrue(active is DownloadState.Active)
        active as DownloadState.Active
        assertEquals("Video One", active.title)
        assertEquals(1, active.currentItem)
        assertEquals(2, active.totalItems)
        assertTrue(active.phaseLabel.startsWith("[1/2]"))

        // Rapid spam clicks must be rejected immediately while active
        assertFalse(DownloadSessionBus.tryBegin(req))
        assertFalse(DownloadSessionBus.tryBegin(req))
    }

    @Test
    fun engineErrorHelpers_detectRetryable403AndFormatCleanMessages() {
        assertTrue(JustConvertEngine.isRetryableError(RuntimeException("ERROR: unable to download video data: HTTP Error 403: Forbidden")))
        assertTrue(JustConvertEngine.isRetryableError(RuntimeException("Requested format is not available")))
        assertFalse(JustConvertEngine.isRetryableError(RuntimeException("Private video")))

        val clean403 = JustConvertEngine.cleanErrorMessage("ERROR: unable to download video data: HTTP Error 403: Forbidden")
        assertTrue(clean403.orEmpty().contains("403"))
        assertEquals("This video is private.", JustConvertEngine.cleanErrorMessage("ERROR: [youtube] xyz: Private video"))
    }

    @Test
    fun playlistSelectionState_controlsCanDownloadAndSelectedCount() {
        val playlistInfo = MediaInfo(
            sourceUrl = "https://www.youtube.com/playlist?list=PLTEST",
            title = "Test Playlist",
            uploader = "Tester",
            thumbnailUrl = null,
            durationSeconds = null,
            isPlaylist = true,
            playlistEntries = listOf(
                PlaylistEntry("v1", "Video One", "https://www.youtube.com/watch?v=v1", 60),
                PlaylistEntry("v2", "Video Two", "https://www.youtube.com/watch?v=v2", 90),
                PlaylistEntry("v3", "Video Three", "https://www.youtube.com/watch?v=v3", 120),
            ),
        )
        val allChecked = ConvertUiState(
            mediaInfo = playlistInfo,
            selectedPlaylistIds = setOf("v1", "v2", "v3"),
        )
        assertEquals(3, allChecked.selectedPlaylistCount)
        assertTrue(allChecked.canDownload)

        val partial = allChecked.copy(selectedPlaylistIds = setOf("v1", "v3"))
        assertEquals(2, partial.selectedPlaylistCount)
        assertTrue(partial.canDownload)

        val none = allChecked.copy(selectedPlaylistIds = emptySet())
        assertEquals(0, none.selectedPlaylistCount)
        assertFalse(none.canDownload)
    }
}
