package com.justconvert.app.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.justconvert.app.JustConvertApplication
import com.justconvert.app.data.DownloadRecord
import com.justconvert.app.data.DownloadState
import com.justconvert.app.data.JustConvertEngine
import com.justconvert.app.data.MediaFormat
import com.justconvert.app.data.MediaInfo
import com.justconvert.app.data.MediaParser
import com.justconvert.app.service.DownloadForegroundService
import com.justconvert.app.service.DownloadSessionBus
import com.justconvert.app.service.PendingDownloadRequest
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class ConvertUiState(
    val urlInput: String = "",
    val selectedFormat: MediaFormat = MediaFormat.MP4,
    val isFetching: Boolean = false,
    val fetchError: String? = null,
    val mediaInfo: MediaInfo? = null,
    val selectedVideoFormatId: String? = null,
    val selectedAudioFormatId: String? = null,
    val isUpdatingEngine: Boolean = false,
) {
    val selectedVideoStream
        get() = mediaInfo?.videoStreams?.firstOrNull { it.formatId == selectedVideoFormatId }
            ?: mediaInfo?.videoStreams?.firstOrNull()

    val selectedAudioStream
        get() = mediaInfo?.audioStreams?.firstOrNull { it.formatId == selectedAudioFormatId }
            ?: mediaInfo?.audioStreams?.firstOrNull()

    val canDownload: Boolean
        get() = mediaInfo != null && !isFetching && (
            mediaInfo.isPlaylist ||
                (selectedFormat == MediaFormat.MP4 && selectedVideoStream != null && selectedAudioStream != null) ||
                (selectedFormat == MediaFormat.MP3 && selectedAudioStream != null)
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

    private val _switchToConvertEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    val switchToConvertEvents: SharedFlow<Unit> = _switchToConvertEvents.asSharedFlow()

    private var fetchJob: Job? = null
    private var activeFetchProcessId: String? = null
    private var fetchSeq = 0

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
        if (downloadState.value is DownloadState.Active) return
        _uiState.update { it.copy(selectedFormat = format) }
    }

    fun onVideoStreamSelected(formatId: String) {
        _uiState.update { it.copy(selectedVideoFormatId = formatId) }
    }

    fun onAudioStreamSelected(formatId: String) {
        _uiState.update { it.copy(selectedAudioFormatId = formatId) }
    }

    private fun cancelActiveFetch() {
        activeFetchProcessId?.let { app.engine.cancelProcess(it) }
        activeFetchProcessId = null
        fetchJob?.cancel()
        fetchJob = null
    }

    fun fetchMedia() {
        val raw = _uiState.value.urlInput.trim()
        val url = MediaParser.extractUrl(raw) ?: raw
        if (url.isBlank()) {
            _uiState.update { it.copy(fetchError = "Paste a YouTube video or playlist link first.") }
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
            )
        }

        fetchJob = viewModelScope.launch {
            try {
                val info = app.engine.fetchMediaInfo(url, processId = procId)
                if (seq != fetchSeq) return@launch
                activeFetchProcessId = null
                _uiState.update {
                    it.copy(
                        isFetching = false,
                        mediaInfo = info,
                        selectedVideoFormatId = info.videoStreams.firstOrNull()?.formatId,
                        selectedAudioFormatId = info.audioStreams.firstOrNull()?.formatId,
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
        val state = _uiState.value
        val info = state.mediaInfo ?: return
        if (!state.canDownload) return
        val req = PendingDownloadRequest(
            mediaInfo = info,
            format = state.selectedFormat,
            videoFormatId = state.selectedVideoStream?.formatId,
            audioFormatId = state.selectedAudioStream?.formatId,
            targetVideoHeight = state.selectedVideoStream?.height,
        )
        // Atomically locks the session on the calling thread so rapid double-taps are ignored immediately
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

    fun removeHistoryItem(id: String) {
        app.historyStore.remove(id)
    }

    fun clearHistory() {
        app.historyStore.clearAll()
        _snackbarMessages.tryEmit("Download history cleared")
    }

    override fun onCleared() {
        cancelActiveFetch()
        super.onCleared()
    }
}
