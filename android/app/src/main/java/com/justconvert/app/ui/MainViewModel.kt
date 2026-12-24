package com.justconvert.app.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.justconvert.app.JustConvertApplication
import com.justconvert.app.data.DeleteFileResult
import com.justconvert.app.data.DownloadRecord
import com.justconvert.app.data.DownloadState
import com.justconvert.app.data.JustConvertEngine
import com.justconvert.app.data.MediaFormat
import com.justconvert.app.data.MediaInfo
import com.justconvert.app.data.MediaParser
import com.justconvert.app.data.MediaStoreSaver
import com.justconvert.app.service.DownloadForegroundService
import com.justconvert.app.service.DownloadSessionBus
import com.justconvert.app.service.PendingDownloadRequest
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class PendingSystemDelete(
    val recordIds: Set<String>,
    val uris: List<Uri>,
)

@Immutable
data class ConvertUiState(
    val urlInput: String = "",
    val selectedFormat: MediaFormat = MediaFormat.MP4,
    val isFetching: Boolean = false,
    val fetchError: String? = null,
    val mediaInfo: MediaInfo? = null,
    val selectedVideoFormatId: String? = null,
    val selectedAudioFormatId: String? = null,
    val selectedPlaylistIds: Set<String> = emptySet(),
    val isUpdatingEngine: Boolean = false,
) {
    val selectedVideoStream
        get() = mediaInfo?.videoStreams?.firstOrNull { it.formatId == selectedVideoFormatId }
            ?: mediaInfo?.videoStreams?.firstOrNull()

    val selectedAudioStream
        get() = mediaInfo?.audioStreams?.firstOrNull { it.formatId == selectedAudioFormatId }
            ?: mediaInfo?.audioStreams?.firstOrNull()

    val selectedPlaylistCount: Int
        get() = mediaInfo?.playlistEntries?.count { it.id in selectedPlaylistIds } ?: 0

    val canDownload: Boolean
        get() = mediaInfo != null && !isFetching && (
            (mediaInfo.isPlaylist && selectedPlaylistCount > 0) ||
                (!mediaInfo.isPlaylist && selectedFormat == MediaFormat.MP4 && selectedVideoStream != null && selectedAudioStream != null) ||
                (!mediaInfo.isPlaylist && selectedFormat == MediaFormat.MP3 && selectedAudioStream != null)
            )
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as JustConvertApplication

    private val _uiState = MutableStateFlow(ConvertUiState())
    val uiState: StateFlow<ConvertUiState> = _uiState.asStateFlow()

    val downloadState: StateFlow<DownloadState> = DownloadSessionBus.state
    val historyRecords: StateFlow<List<DownloadRecord>> = app.historyStore.records

    private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbarMessages: SharedFlow<String> = _snackbarMessages.asSharedFlow()

    private val _toastMessages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toastMessages: SharedFlow<String> = _toastMessages.asSharedFlow()

    private val _switchToConvertEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    val switchToConvertEvents: SharedFlow<Unit> = _switchToConvertEvents.asSharedFlow()

    private val _systemDeleteRequests = MutableSharedFlow<PendingSystemDelete>(extraBufferCapacity = 2)
    val systemDeleteRequests: SharedFlow<PendingSystemDelete> = _systemDeleteRequests.asSharedFlow()

    private var fetchJob: Job? = null
    private var activeFetchProcessId: String? = null
    private var fetchSeq = 0

    private val isControlsLocked: Boolean
        get() = downloadState.value is DownloadState.Active || downloadState.value is DownloadState.Completed

    fun onUrlChanged(newUrl: String) {
        _uiState.update { it.copy(urlInput = newUrl, fetchError = null) }
    }

    fun onSharedTextReceived(sharedText: String?) {
        val extracted = MediaParser.extractUrl(sharedText) ?: return
        _switchToConvertEvents.tryEmit(Unit)
        if (downloadState.value is DownloadState.Active) {
            _snackbarMessages.tryEmit("A download is in progress. Wait for it to finish first.")
            return
        }
        reset(clearUrl = false)
        _uiState.update { it.copy(urlInput = extracted, fetchError = null) }
        fetchMedia()
    }

    fun onFormatSelected(format: MediaFormat) {
        if (isControlsLocked) return
        _uiState.update { state ->
            val info = state.mediaInfo
            val bestAudId = if (info != null && !info.isPlaylist) {
                pickDefaultAudioId(info, format)
            } else {
                state.selectedAudioFormatId
            }
            state.copy(selectedFormat = format, selectedAudioFormatId = bestAudId)
        }
    }

    fun onVideoStreamSelected(formatId: String) {
        if (isControlsLocked) return
        _uiState.update { it.copy(selectedVideoFormatId = formatId) }
    }

    fun onAudioStreamSelected(formatId: String) {
        if (isControlsLocked) return
        _uiState.update { it.copy(selectedAudioFormatId = formatId) }
    }

    fun togglePlaylistEntry(entryId: String) {
        if (isControlsLocked) return
        _uiState.update { state ->
            val updated = if (entryId in state.selectedPlaylistIds) {
                state.selectedPlaylistIds - entryId
            } else {
                state.selectedPlaylistIds + entryId
            }
            state.copy(selectedPlaylistIds = updated)
        }
    }

    fun setAllPlaylistEntriesSelected(selectAll: Boolean) {
        if (isControlsLocked) return
        _uiState.update { state ->
            val ids = if (selectAll) {
                state.mediaInfo?.playlistEntries?.map { it.id }?.toSet().orEmpty()
            } else {
                emptySet()
            }
            state.copy(selectedPlaylistIds = ids)
        }
    }

    private fun pickDefaultAudioId(info: MediaInfo, format: MediaFormat): String? {
        if (format == MediaFormat.MP4) {
            val aac = info.audioStreams.firstOrNull {
                it.codecLabel.equals("AAC", ignoreCase = true) || it.ext.equals("m4a", ignoreCase = true)
            }
            if (aac != null) return aac.formatId
        }
        return info.audioStreams.firstOrNull()?.formatId
    }

    private fun cancelActiveFetch() {
        activeFetchProcessId?.let { app.engine.cancelProcess(it) }
        activeFetchProcessId = null
        fetchJob?.cancel()
        fetchJob = null
    }

    fun fetchMedia() {
        val raw = _uiState.value.urlInput.trim()
        val url = MediaParser.extractUrl(raw)
        if (url.isNullOrBlank() || !MediaParser.isValidYouTubeUrl(url)) {
            _uiState.update { it.copy(fetchError = "Please enter a valid YouTube video or playlist link.") }
            return
        }
        if (downloadState.value is DownloadState.Active) {
            _snackbarMessages.tryEmit("Please wait for the active download to finish.")
            return
        }

        cancelActiveFetch()
        val seq = ++fetchSeq
        val procId = "fetch_${seq}_${System.currentTimeMillis()}"
        activeFetchProcessId = procId
        DownloadSessionBus.resetIfIdleOrFinished()

        _uiState.update {
            it.copy(
                urlInput = url,
                isFetching = true,
                fetchError = null,
                mediaInfo = null,
                selectedVideoFormatId = null,
                selectedAudioFormatId = null,
                selectedPlaylistIds = emptySet(),
            )
        }

        fetchJob = viewModelScope.launch {
            try {
                val info = app.engine.fetchMediaInfo(url, processId = procId)
                if (seq != fetchSeq) return@launch
                activeFetchProcessId = null
                _uiState.update { cur ->
                    cur.copy(
                        isFetching = false,
                        mediaInfo = info,
                        selectedVideoFormatId = info.videoStreams.firstOrNull()?.formatId,
                        selectedAudioFormatId = pickDefaultAudioId(info, cur.selectedFormat),
                        selectedPlaylistIds = info.playlistEntries.map { it.id }.toSet(),
                        fetchError = null,
                    )
                }
            } catch (_: CancellationException) {
                // Cancelled cleanly via Reset or new fetch
            } catch (_: YoutubeDL.CanceledException) {
                // Cancelled cleanly via Reset or new fetch
            } catch (e: Exception) {
                if (seq != fetchSeq) return@launch
                activeFetchProcessId = null
                val msg = JustConvertEngine.cleanErrorMessage(e.message) ?: "Failed to fetch streams from YouTube."
                _uiState.update { it.copy(isFetching = false, fetchError = msg) }
            }
        }
    }

    fun startDownload(context: Context) {
        if (isControlsLocked) return
        val state = _uiState.value
        val info = state.mediaInfo ?: return
        if (!state.canDownload) return

        val effectiveInfo = if (info.isPlaylist) {
            val selected = info.playlistEntries.filter { it.id in state.selectedPlaylistIds }
            if (selected.isEmpty()) return
            info.copy(playlistEntries = selected)
        } else {
            info
        }

        val req = PendingDownloadRequest(
            mediaInfo = effectiveInfo,
            format = state.selectedFormat,
            videoFormatId = state.selectedVideoStream?.formatId,
            audioFormatId = state.selectedAudioStream?.formatId,
            targetVideoHeight = state.selectedVideoStream?.height,
        )
        DownloadForegroundService.start(context, req)
    }

    fun cancelDownload(context: Context) {
        DownloadForegroundService.cancel(context)
        _snackbarMessages.tryEmit("Download cancelled")
    }

    fun reset(clearUrl: Boolean = true) {
        if (downloadState.value is DownloadState.Active) {
            _snackbarMessages.tryEmit("Wait for or cancel the active download before resetting.")
            return
        }
        fetchSeq++
        cancelActiveFetch()
        DownloadSessionBus.resetIfIdleOrFinished()
        _uiState.update {
            it.copy(
                urlInput = if (clearUrl) "" else it.urlInput,
                isFetching = false,
                fetchError = null,
                mediaInfo = null,
                selectedVideoFormatId = null,
                selectedAudioFormatId = null,
                selectedPlaylistIds = emptySet(),
            )
        }
    }

    fun updateYtDlpEngine() {
        if (_uiState.value.isUpdatingEngine) return
        _uiState.update { it.copy(isUpdatingEngine = true) }
        viewModelScope.launch {
            val msg = runCatching { app.engine.updateEngine() }
                .getOrElse { "Engine update failed: ${it.message?.take(80)}" }
            _uiState.update { it.copy(isUpdatingEngine = false) }
            _snackbarMessages.tryEmit(msg)
        }
    }

    /**
     * Permanently deletes the selected files from device storage and removes them from history.
     */
    fun deleteRecordsFromDevice(context: Context, recordIds: Set<String>) {
        if (recordIds.isEmpty()) return
        val targets = historyRecords.value.filter { it.id in recordIds }
        if (targets.isEmpty()) return

        viewModelScope.launch {
            val deletedIds = mutableSetOf<String>()
            val consentIds = mutableSetOf<String>()
            val consentUris = mutableListOf<Uri>()
            var failedCount = 0

            withContext(Dispatchers.IO) {
                for (rec in targets) {
                    when (val res = MediaStoreSaver.deleteFromDevice(context, rec)) {
                        DeleteFileResult.Deleted -> deletedIds.add(rec.id)
                        is DeleteFileResult.NeedsSystemConsent -> {
                            consentIds.add(rec.id)
                            consentUris.add(res.uri)
                        }
                        DeleteFileResult.Failed -> failedCount++
                    }
                }
            }

            if (deletedIds.isNotEmpty()) {
                app.historyStore.removeMany(deletedIds)
            }

            if (consentUris.isNotEmpty()) {
                _systemDeleteRequests.tryEmit(PendingSystemDelete(consentIds, consentUris))
                return@launch
            }

            val toastMsg = when {
                deletedIds.size == 1 && failedCount == 0 -> {
                    val name = targets.firstOrNull { it.id in deletedIds }?.fileName ?: "file"
                    "Deleted $name from device"
                }
                deletedIds.isNotEmpty() && failedCount == 0 ->
                    "Deleted ${deletedIds.size} files from device"
                deletedIds.isNotEmpty() ->
                    "Deleted ${deletedIds.size} files ($failedCount could not be removed)"
                else ->
                    "Could not delete file from device storage"
            }
            _toastMessages.tryEmit(toastMsg)
        }
    }

    fun onSystemDeleteCompleted(pending: PendingSystemDelete, approved: Boolean) {
        if (approved) {
            app.historyStore.removeMany(pending.recordIds)
            val count = pending.recordIds.size
            _toastMessages.tryEmit(
                if (count == 1) "Deleted file from device" else "Deleted $count files from device",
            )
        } else {
            _toastMessages.tryEmit("Delete cancelled")
        }
    }

    fun deleteAllHistoryFromDevice(context: Context) {
        val allIds = historyRecords.value.map { it.id }.toSet()
        deleteRecordsFromDevice(context, allIds)
    }

    override fun onCleared() {
        cancelActiveFetch()
        super.onCleared()
    }
}
