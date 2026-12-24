package com.justconvert.app.data

import androidx.compose.runtime.Immutable

enum class MediaFormat(val label: String, val extension: String, val mimeType: String) {
    MP4("MP4", ".mp4", "video/mp4"),
    MP3("MP3", ".mp3", "audio/mpeg"),
}

@Immutable
data class VideoStreamOption(
    val formatId: String,
    val resolution: String,
    val height: Int,
    val fps: Int?,
    val codecLabel: String,
    val rawCodec: String,
    val ext: String,
    val fileSizeBytes: Long?,
) {
    val displayTitle: String
        get() = buildString {
            append(resolution)
            if (fps != null && fps > 30) append(" ${fps}fps")
        }

    val displaySubtitle: String
        get() = buildString {
            append(codecLabel)
            fileSizeBytes?.let {
                append("  •  ")
                append(MediaParser.formatFileSize(it))
            }
        }
}

@Immutable
data class AudioStreamOption(
    val formatId: String,
    val bitrateKbps: Int,
    val codecLabel: String,
    val rawCodec: String,
    val ext: String,
    val fileSizeBytes: Long?,
) {
    val displayTitle: String
        get() = if (bitrateKbps > 0) "${bitrateKbps} kbps" else "Best Audio"

    val displaySubtitle: String
        get() = buildString {
            append(codecLabel)
            fileSizeBytes?.let {
                append("  •  ")
                append(MediaParser.formatFileSize(it))
            }
        }
}

@Immutable
data class PlaylistEntry(
    val id: String,
    val title: String,
    val url: String,
    val durationSeconds: Long?,
    val thumbnailUrl: String? = null,
)

@Immutable
data class MediaInfo(
    val sourceUrl: String,
    val title: String,
    val uploader: String?,
    val thumbnailUrl: String?,
    val durationSeconds: Long?,
    val isPlaylist: Boolean,
    val videoStreams: List<VideoStreamOption> = emptyList(),
    val audioStreams: List<AudioStreamOption> = emptyList(),
    val playlistEntries: List<PlaylistEntry> = emptyList(),
)

@Immutable
sealed interface DownloadState {
    data object Idle : DownloadState

    @Immutable
    data class Active(
        val title: String,
        val phaseLabel: String,
        val progressPercent: Float,
        val currentItem: Int = 1,
        val totalItems: Int = 1,
        val isRetryPass: Boolean = false,
    ) : DownloadState

    @Immutable
    data class Completed(
        val summary: String,
        val lastRecord: DownloadRecord?,
        val skippedNotes: List<String> = emptyList(),
    ) : DownloadState

    @Immutable
    data class Failed(
        val message: String,
    ) : DownloadState
}

@Immutable
data class DownloadRecord(
    val id: String,
    val title: String,
    val fileName: String,
    val format: MediaFormat,
    val fileSizeBytes: Long,
    val contentUri: String,
    val mimeType: String,
    val timestampMs: Long,
)
