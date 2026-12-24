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
        withTimeoutOrNull(25_000L) {
            initialUpdateGate.await()
        }
    }

    private fun YoutubeDLRequest.applyCommonOptions(playerClient: String? = null) {
        addOption("--no-warnings")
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
        require(MediaParser.isValidYouTubeUrl(url)) {
            "Please enter a valid YouTube video or playlist link."
        }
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
        artist: String? = null,
        format: MediaFormat,
        videoFormatId: String?,
        audioFormatId: String?,
        targetVideoHeight: Int? = null,
        fileName: String,
        processId: String,
        onProgress: (percent: Float, phase: String) -> Unit,
    ): DownloadRecord = withContext(Dispatchers.IO) {
        require(MediaParser.isValidYouTubeUrl(url)) {
            "Only valid YouTube links are supported."
        }
        awaitReady()

        // Try default yt-dlp strategy first, then fallback player clients on 403 / muxer incompatibility
        val attempts: List<Pair<String?, Boolean>> = listOf(
            null to true, // default client with user-selected format IDs
            null to false, // default client with universally MP4/M4A-compatible selectors
            "android_vr,web" to false, // fallback client
            "tv,mweb" to false, // secondary fallback client
        )

        var lastError: Exception? = null
        var attemptedAutoUpdate = false

        for ((attemptIdx, strategy) in attempts.withIndex()) {
            val (playerClient, useExactIds) = strategy
            // Skip duplicate default-client attempt if no exact IDs were supplied
            if (attemptIdx == 1 && videoFormatId.isNullOrBlank() && audioFormatId.isNullOrBlank()) {
                continue
            }
            val attemptProcId = if (attemptIdx == 0) processId else "${processId}_r$attemptIdx"
            try {
                return@withContext executeDownloadAttempt(
                    url = url,
                    title = title,
                    artist = artist,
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
                    onProgress(2f, "Retrying with compatible stream...")
                }
            }
        }

        throw IllegalStateException(
            cleanErrorMessage(lastError?.message) ?: "Download failed after retries.",
            lastError,
        )
    }

    private suspend fun executeDownloadAttempt(
        url: String,
        title: String,
        artist: String?,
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
            val template = File(workDir, "track_%(format_id)s.%(ext)s").absolutePath

            val req = YoutubeDLRequest(url).apply {
                applyCommonOptions(playerClient = playerClient)
                addOption("--no-playlist")
                addOption("--newline")
                addOption("--retries", "3")
                addOption("--fragment-retries", "3")
                addOption("-o", template)

                when (format) {
                    MediaFormat.MP4 -> {
                        // Comma selector downloads separate video & audio files without requiring FFmpeg
                        val vidSel = when {
                            !videoFormatId.isNullOrBlank() -> videoFormatId
                            targetVideoHeight != null && targetVideoHeight > 0 ->
                                "bestvideo[height<=$targetVideoHeight][ext=mp4]/bestvideo[height<=$targetVideoHeight]/bestvideo[ext=mp4]/bestvideo"
                            else -> "bestvideo[ext=mp4][vcodec^=avc1]/bestvideo[ext=mp4]/bestvideo"
                        }
                        val audSel = when {
                            !audioFormatId.isNullOrBlank() -> audioFormatId
                            else -> "bestaudio[ext=m4a]/bestaudio[acodec^=mp4a]/bestaudio"
                        }
                        addOption("-f", "$vidSel,$audSel/best[ext=mp4]/best")
                    }

                    MediaFormat.MP3 -> {
                        val audSel = if (!audioFormatId.isNullOrBlank()) {
                            "$audioFormatId/bestaudio[ext=m4a]/bestaudio/best"
                        } else {
                            "bestaudio[ext=m4a]/bestaudio/best"
                        }
                        addOption("-f", audSel)
                    }
                }
            }

            var lastEmitMs = 0L
            var trackIndex = 0
            YoutubeDL.getInstance().execute(req, processId) { progress, _, line ->
                val now = System.currentTimeMillis()
                val text = line.orEmpty()
                if (text.contains("[download] Destination:", ignoreCase = true)) {
                    trackIndex++
                }
                if (progress >= 0f && (now - lastEmitMs >= 140L || progress >= 99f)) {
                    val scaled = when (format) {
                        MediaFormat.MP4 -> {
                            val base = if (trackIndex <= 1) 0f else 62f
                            val span = if (trackIndex <= 1) 62f else 22f
                            (base + (progress / 100f) * span).coerceIn(0f, 84f)
                        }
                        MediaFormat.MP3 -> (progress * 0.65f).coerceIn(0f, 65f)
                    }
                    val phase = when {
                        format == MediaFormat.MP3 -> "Downloading audio"
                        trackIndex <= 1 -> "Downloading video"
                        else -> "Downloading audio"
                    }
                    onProgress(scaled, "$phase  •  ${scaled.toInt()}%")
                    lastEmitMs = now
                }
            }

            val downloadedFiles = workDir.listFiles()
                ?.filter { it.isFile && it.length() > 0L && !it.name.endsWith(".part") }
                .orEmpty()
            if (downloadedFiles.isEmpty()) {
                throw IllegalStateException("Download completed but no media files were produced.")
            }

            val finalFile = File(workDir, "final_${System.currentTimeMillis()}${format.extension}")

            when (format) {
                MediaFormat.MP4 -> {
                    val inspected = downloadedFiles.map { it to NativeMediaProcessor.inspectFile(it) }
                    val muxed = inspected.firstOrNull { it.second.hasVideo && it.second.hasAudio }?.first
                    if (muxed != null) {
                        muxed.copyTo(finalFile, overwrite = true)
                    } else {
                        val videoFile = inspected.firstOrNull { it.second.hasVideo }?.first
                            ?: throw IllegalStateException("Downloaded video track could not be read.")
                        val audioFile = inspected.firstOrNull { it.second.hasAudio && it.first != videoFile }?.first
                            ?: throw IllegalStateException("Downloaded audio track could not be read.")

                        onProgress(86f, "Merging video & audio...")
                        NativeMediaProcessor.mergeToMp4(videoFile, audioFile, finalFile) { mergePct ->
                            val scaled = (86f + (mergePct / 100f) * 10f).coerceIn(86f, 96f)
                            onProgress(scaled, "Merging video & audio...")
                        }
                    }
                }

                MediaFormat.MP3 -> {
                    val audioFile = downloadedFiles
                        .firstOrNull { NativeMediaProcessor.inspectFile(it).hasAudio }
                        ?: downloadedFiles.maxByOrNull { it.length() }
                        ?: throw IllegalStateException("Downloaded audio track could not be read.")

                    onProgress(68f, "Converting to 320 kbps MP3...")
                    NativeMediaProcessor.convertAudioToMp3(
                        inputAudio = audioFile,
                        outputMp3 = finalFile,
                        title = title,
                        artist = artist,
                        bitrateKbps = 320,
                    ) { encPct ->
                        val scaled = (68f + (encPct / 100f) * 28f).coerceIn(68f, 96f)
                        onProgress(scaled, "Converting to 320 kbps MP3  •  ${encPct.toInt()}%")
                    }
                }
            }

            if (!finalFile.exists() || finalFile.length() == 0L) {
                throw IllegalStateException("Converted output file is missing or empty.")
            }

            onProgress(98f, "Saving to device...")
            val savedUri = MediaStoreSaver.saveToDevice(context, finalFile, fileName, format)

            return DownloadRecord(
                id = UUID.randomUUID().toString(),
                title = title,
                fileName = fileName,
                format = format,
                fileSizeBytes = finalFile.length(),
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
        for (i in 1..4) {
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
            "unsupported mime",
            "failed to add",
            "mpeg4writer",
            "mediamuxer",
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
