package com.justconvert.app.data

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class JustConvertEngine(
    private val context: Context,
    private val readyGate: CompletableDeferred<Result<Unit>>,
) {
    private suspend fun awaitReady() {
        readyGate.await().getOrElse { err ->
            throw IllegalStateException("Media engine failed to initialize: ${err.message}", err)
        }
    }

    suspend fun fetchMediaInfo(url: String): MediaInfo = withContext(Dispatchers.IO) {
        awaitReady()
        val isPlaylist = MediaParser.isPlaylistUrl(url)
        val req = YoutubeDLRequest(url).apply {
            addOption("--dump-single-json")
            addOption("--no-warnings")
            addOption("--no-check-certificates")
            if (isPlaylist) {
                addOption("--flat-playlist")
            } else {
                addOption("--no-playlist")
            }
        }
        val response = YoutubeDL.getInstance().execute(req, "fetch_${System.currentTimeMillis()}")
        val out = response.out?.trim().orEmpty()
        if (out.isBlank()) {
            throw IllegalStateException(response.err?.take(180) ?: "Could not fetch media info.")
        }
        MediaParser.parseMediaInfoJson(url, out, isPlaylist)
    }

    suspend fun downloadSingleToDevice(
        url: String,
        title: String,
        format: MediaFormat,
        videoFormatId: String?,
        audioFormatId: String?,
        fileName: String,
        processId: String,
        onProgress: (percent: Float, phase: String) -> Unit,
    ): DownloadRecord = withContext(Dispatchers.IO) {
        awaitReady()
        val workDir = File(context.cacheDir, "jc_work_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val baseName = fileName.removeSuffix(format.extension)
            val template = File(workDir, "$baseName.%(ext)s").absolutePath

            val req = YoutubeDLRequest(url).apply {
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--newline")
                addOption("--retries", "3")
                addOption("--fragment-retries", "3")
                addOption("-o", template)

                when (format) {
                    MediaFormat.MP4 -> {
                        val selector = when {
                            !videoFormatId.isNullOrBlank() && !audioFormatId.isNullOrBlank() ->
                                "$videoFormatId+$audioFormatId/bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best"
                            else ->
                                "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best"
                        }
                        addOption("-f", selector)
                        addOption("--merge-output-format", "mp4")
                    }

                    MediaFormat.MP3 -> {
                        val selector = if (!audioFormatId.isNullOrBlank()) {
                            "$audioFormatId/bestaudio/best"
                        } else {
                            "bestaudio/best"
                        }
                        addOption("-f", selector)
                        addOption("-x")
                        addOption("--audio-format", "mp3")
                        addOption("--audio-quality", "320K")
                    }
                }
            }

            var lastEmitMs = 0L
            YoutubeDL.getInstance().execute(req, processId) { progress, _, line ->
                val now = System.currentTimeMillis()
                val lower = line.orEmpty().lowercase()
                val isPostProcess = "[merger]" in lower || "[extractaudio]" in lower || "[ffmpeg]" in lower
                if (isPostProcess) {
                    val phase = if (format == MediaFormat.MP4) "Merging video & audio..." else "Converting to 320 kbps MP3..."
                    onProgress(94f, phase)
                    lastEmitMs = now
                } else if (progress >= 0f && (now - lastEmitMs >= 140L || progress >= 99f)) {
                    val scaled = (progress * 0.90f).coerceIn(0f, 90f)
                    val phase = if (format == MediaFormat.MP4) "Downloading media" else "Downloading audio"
                    onProgress(scaled, "$phase  •  ${scaled.toInt()}%")
                    lastEmitMs = now
                }
            }

            val outputFile = workDir.listFiles()
                ?.filter { it.isFile && it.length() > 0L }
                ?.maxByOrNull {
                    val extBonus = if (it.name.endsWith(format.extension, ignoreCase = true)) 1_000_000_000_000L else 0L
                    extBonus + it.length()
                }
                ?: throw IllegalStateException("Download completed but no output file was produced.")

            onProgress(98f, "Saving to device...")
            val savedUri = MediaStoreSaver.saveToDevice(context, outputFile, fileName, format)

            DownloadRecord(
                id = UUID.randomUUID().toString(),
                title = title,
                fileName = fileName,
                format = format,
                fileSizeBytes = outputFile.length(),
                contentUri = savedUri.toString(),
                mimeType = format.mimeType,
                timestampMs = System.currentTimeMillis(),
            )
        } finally {
            workDir.deleteRecursively()
        }
    }

    fun cancelProcess(processId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }

    suspend fun updateEngine(): String = withContext(Dispatchers.IO) {
        awaitReady()
        when (YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)) {
            YoutubeDL.UpdateStatus.DONE -> "Engine updated to latest yt-dlp"
            YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Engine is already up to date"
            else -> "Engine update finished"
        }
    }
}
