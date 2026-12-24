package com.justconvert.app.data

import android.content.Context
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class JustConvertEngine(
    private val context: Context,
    private val readyGate: CompletableDeferred<Result<Unit>>,
    private val initialUpdateGate: CompletableDeferred<Unit>,
) {
    private val updatedThisSession = AtomicBoolean(false)

    private val ytDlpCacheDir: File
        get() = File(context.cacheDir, "ytdlp_cache").apply { mkdirs() }

    private suspend fun awaitReady() {
        readyGate.await().getOrElse { err ->
            throw IllegalStateException("Media engine failed to initialize: ${err.message}", err)
        }
        // Wait briefly for the first-launch yt-dlp auto-update so fresh installs don't run stale bundled yt-dlp
        withTimeoutOrNull(25_000L) {
            initialUpdateGate.await()
        }
    }

    private fun YoutubeDLRequest.applyCommonOptions(playerClient: String? = null) {
        addOption("--no-warnings")
        addOption("--no-check-certificates")
        addOption("--cache-dir", ytDlpCacheDir.absolutePath)
        addOption("--remote-components", "ejs:github")
        if (!playerClient.isNullOrBlank()) {
            addOption("--extractor-args", "youtube:player_client=$playerClient")
        }
    }

    suspend fun fetchMediaInfo(
        url: String,
        processId: String = "fetch_${System.currentTimeMillis()}",
    ): MediaInfo = withContext(Dispatchers.IO) {
        awaitReady()
        val isPlaylist = MediaParser.isPlaylistUrl(url)
        val req = YoutubeDLRequest(url).apply {
            applyCommonOptions()
            addOption("--dump-single-json")
            if (isPlaylist) {
                addOption("--flat-playlist")
            } else {
                addOption("--no-playlist")
            }
        }
        val response = YoutubeDL.getInstance().execute(req, processId)
        val out = response.out?.trim().orEmpty()
        if (out.isBlank()) {
            throw IllegalStateException(cleanErrorMessage(response.err) ?: "Could not fetch media info.")
        }
        MediaParser.parseMediaInfoJson(url, out, isPlaylist)
    }

    suspend fun downloadSingleToDevice(
        url: String,
        title: String,
        format: MediaFormat,
        videoFormatId: String?,
        audioFormatId: String?,
        targetVideoHeight: Int? = null,
        fileName: String,
        processId: String,
        onProgress: (percent: Float, phase: String) -> Unit,
    ): DownloadRecord = withContext(Dispatchers.IO) {
        awaitReady()

        // Try default yt-dlp strategy first, then fallback player clients on 403 / transient errors
        val attempts: List<Pair<String?, Boolean>> = listOf(
            null to true, // default client with exact selected format IDs
            "android_vr,web" to false, // fallback client with height-matched selector
            "tv,mweb" to false, // secondary fallback client
        )

        var lastError: Exception? = null
        var attemptedAutoUpdate = false

        for ((attemptIdx, strategy) in attempts.withIndex()) {
            val (playerClient, useExactIds) = strategy
            val attemptProcId = if (attemptIdx == 0) processId else "${processId}_r$attemptIdx"
            try {
                return@withContext executeDownloadAttempt(
                    url = url,
                    title = title,
                    format = format,
                    videoFormatId = if (useExactIds) videoFormatId else null,
                    audioFormatId = if (useExactIds) audioFormatId else null,
                    targetVideoHeight = targetVideoHeight,
                    playerClient = playerClient,
                    fileName = fileName,
                    processId = attemptProcId,
                    onProgress = onProgress,
                )
            } catch (ce: YoutubeDL.CanceledException) {
                throw ce
            } catch (ie: InterruptedException) {
                throw ie
            } catch (e: Exception) {
                lastError = e
                if (!isRetryableError(e)) {
                    throw IllegalStateException(cleanErrorMessage(e.message) ?: "Download failed.", e)
                }
                Log.w("JustConvertEngine", "Attempt ${attemptIdx + 1} failed (${e.message?.take(120)}); retrying with fallback")
                if (!attemptedAutoUpdate && updatedThisSession.compareAndSet(false, true)) {
                    attemptedAutoUpdate = true
                    onProgress(2f, "Updating YouTube engine & retrying...")
                    runCatching {
                        YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
                    }
                } else if (attemptIdx + 1 < attempts.size) {
                    onProgress(2f, "Retrying with alternate stream...")
                }
            }
        }

        throw IllegalStateException(
            cleanErrorMessage(lastError?.message) ?: "Download failed after retries.",
            lastError,
        )
    }

    private fun executeDownloadAttempt(
        url: String,
        title: String,
        format: MediaFormat,
        videoFormatId: String?,
        audioFormatId: String?,
        targetVideoHeight: Int?,
        playerClient: String?,
        fileName: String,
        processId: String,
        onProgress: (percent: Float, phase: String) -> Unit,
    ): DownloadRecord {
        val workDir = File(context.cacheDir, "jc_work_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}")
            .apply { mkdirs() }
        try {
            val baseName = fileName.removeSuffix(format.extension)
            val template = File(workDir, "$baseName.%(ext)s").absolutePath

            val req = YoutubeDLRequest(url).apply {
                applyCommonOptions(playerClient = playerClient)
                addOption("--no-playlist")
                addOption("--newline")
                addOption("--retries", "3")
                addOption("--fragment-retries", "3")
                addOption("-o", template)

                when (format) {
                    MediaFormat.MP4 -> {
                        val selector = when {
                            !videoFormatId.isNullOrBlank() && !audioFormatId.isNullOrBlank() ->
                                "$videoFormatId+$audioFormatId/bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best"
                            targetVideoHeight != null && targetVideoHeight > 0 ->
                                "bestvideo[height<=$targetVideoHeight][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=$targetVideoHeight]+bestaudio/bestvideo+bestaudio/best"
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

            return DownloadRecord(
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
        for (i in 1..3) {
            runCatching { YoutubeDL.getInstance().destroyProcessById("${processId}_r$i") }
        }
    }

    suspend fun updateEngine(): String = withContext(Dispatchers.IO) {
        readyGate.await().getOrElse { err ->
            throw IllegalStateException("Media engine failed to initialize: ${err.message}", err)
        }
        updatedThisSession.set(true)
        when (YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)) {
            YoutubeDL.UpdateStatus.DONE -> {
                val ver = runCatching { YoutubeDL.getInstance().version(context) }.getOrNull()
                if (!ver.isNullOrBlank()) "Engine updated to yt-dlp $ver" else "Engine updated to latest yt-dlp"
            }
            YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> {
                val ver = runCatching { YoutubeDL.getInstance().version(context) }.getOrNull()
                if (!ver.isNullOrBlank()) "Engine is up to date ($ver)" else "Engine is already up to date"
            }
            else -> "Engine update finished"
        }
    }

    companion object {
        private val RETRYABLE_HINTS = listOf(
            "403",
            "forbidden",
            "429",
            "500",
            "502",
            "503",
            "504",
            "unable to download video data",
            "requested format is not available",
            "timed out",
            "timeout",
            "connection reset",
            "ssl",
            "fragment",
            "nsig",
            "signature",
        )

        internal fun isRetryableError(err: Throwable): Boolean {
            val msg = err.message.orEmpty().lowercase()
            return RETRYABLE_HINTS.any { it in msg }
        }

        internal fun cleanErrorMessage(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val lower = raw.lowercase()
            return when {
                "http error 403" in lower || "403: forbidden" in lower ->
                    "YouTube returned HTTP 403 Forbidden. Try updating the engine (top-right icon) or retrying."
                "http error 429" in lower ->
                    "YouTube rate-limited this request (HTTP 429). Wait a moment and retry."
                "private video" in lower -> "This video is private."
                "video unavailable" in lower -> "This video is unavailable."
                "age-restricted" in lower || "sign in to confirm your age" in lower ->
                    "This video is age-restricted on YouTube."
                "no address associated with hostname" in lower || "unable to resolve host" in lower ->
                    "No internet connection."
                else -> raw.lines()
                    .lastOrNull { it.trim().startsWith("ERROR:", ignoreCase = true) }
                    ?.removePrefix("ERROR:")
                    ?.trim()
                    ?.take(160)
                    ?: raw.trim().take(160)
            }
        }
    }
}
