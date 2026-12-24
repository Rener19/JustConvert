package com.justconvert.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.justconvert.app.JustConvertApplication
import com.justconvert.app.MainActivity
import com.justconvert.app.R
import com.justconvert.app.data.DownloadRecord
import com.justconvert.app.data.DownloadState
import com.justconvert.app.data.JustConvertEngine
import com.justconvert.app.data.MediaFormat
import com.justconvert.app.data.MediaInfo
import com.justconvert.app.data.MediaParser
import com.justconvert.app.data.PlaylistEntry
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Shared in-process bridge between DownloadForegroundService and Compose ViewModels.
 * Synchronized to guarantee rapid button taps can never launch overlapping download jobs.
 */
object DownloadSessionBus {
    private val lock = Any()
    private val _state = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    @Volatile
    private var pendingJob: PendingDownloadRequest? = null

    fun tryBegin(request: PendingDownloadRequest): Boolean = synchronized(lock) {
        if (_state.value is DownloadState.Active) return false
        pendingJob = request
        val total = if (request.mediaInfo.isPlaylist) request.mediaInfo.playlistEntries.size else 1
        val firstTitle = if (request.mediaInfo.isPlaylist) {
            request.mediaInfo.playlistEntries.firstOrNull()?.title ?: request.mediaInfo.title
        } else {
            request.mediaInfo.title
        }
        val initialPhase = if (request.mediaInfo.isPlaylist) {
            "[1/$total] Starting playlist..."
        } else {
            "Starting download..."
        }
        _state.value = DownloadState.Active(
            title = firstTitle,
            phaseLabel = initialPhase,
            progressPercent = 0f,
            currentItem = 1,
            totalItems = total,
        )
        true
    }

    internal fun consumePending(): PendingDownloadRequest? = synchronized(lock) {
        val req = pendingJob
        pendingJob = null
        req
    }

    internal fun failStart(message: String) = synchronized(lock) {
        pendingJob = null
        _state.value = DownloadState.Failed(message)
    }

    internal fun update(newState: DownloadState) = synchronized(lock) {
        _state.value = newState
    }

    fun resetIfIdleOrFinished() = synchronized(lock) {
        if (_state.value !is DownloadState.Active) {
            _state.value = DownloadState.Idle
        }
    }
}

data class PendingDownloadRequest(
    val mediaInfo: MediaInfo,
    val format: MediaFormat,
    val videoFormatId: String?,
    val audioFormatId: String?,
    val targetVideoHeight: Int? = null,
)

class DownloadForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    @Volatile
    private var activeProcessId: String? = null

    @Volatile
    private var isCancelled: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()

        if (intent?.action == ACTION_CANCEL) {
            cancelActiveDownload()
            return START_NOT_STICKY
        }

        // Ignore duplicate start commands if a download job is already executing
        if (activeJob?.isActive == true) {
            return START_NOT_STICKY
        }

        val request = DownloadSessionBus.consumePending() ?: run {
            stopSelf()
            return START_NOT_STICKY
        }

        isCancelled = false
        val initialNotification = buildProgressNotification(
            title = request.mediaInfo.title,
            text = if (request.mediaInfo.isPlaylist) {
                "[1/${request.mediaInfo.playlistEntries.size}] Starting playlist..."
            } else {
                "Preparing download..."
            },
            progress = 0,
            indeterminate = true,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        activeJob = serviceScope.launch {
            runDownloadJob(request)
        }
        return START_NOT_STICKY
    }

    private suspend fun runDownloadJob(req: PendingDownloadRequest) {
        val app = application as JustConvertApplication
        val engine = app.engine
        val history = app.historyStore
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        try {
            if (!req.mediaInfo.isPlaylist) {
                val procId = "dl_single_${System.currentTimeMillis()}"
                activeProcessId = procId
                val fileName = "${MediaParser.sanitizeFileName(req.mediaInfo.title)}${req.format.extension}"
                var lastNotifMs = 0L

                DownloadSessionBus.update(
                    DownloadState.Active(
                        title = req.mediaInfo.title,
                        phaseLabel = "Starting download...",
                        progressPercent = 0f,
                    )
                )

                val record = engine.downloadSingleToDevice(
                    url = req.mediaInfo.sourceUrl,
                    title = req.mediaInfo.title,
                    artist = req.mediaInfo.uploader,
                    format = req.format,
                    videoFormatId = req.videoFormatId,
                    audioFormatId = req.audioFormatId,
                    targetVideoHeight = req.targetVideoHeight,
                    fileName = fileName,
                    processId = procId,
                ) { pct, phase ->
                    if (isCancelled) return@downloadSingleToDevice
                    DownloadSessionBus.update(
                        DownloadState.Active(
                            title = req.mediaInfo.title,
                            phaseLabel = phase,
                            progressPercent = pct,
                        )
                    )
                    val now = System.currentTimeMillis()
                    if (now - lastNotifMs >= 450L) {
                        nm.notify(
                            NOTIFICATION_ID,
                            buildProgressNotification(req.mediaInfo.title, phase, pct.toInt(), false),
                        )
                        lastNotifMs = now
                    }
                }

                history.add(record)
                val sizeStr = MediaParser.formatFileSize(record.fileSizeBytes)
                val summary = if (sizeStr.isNotBlank()) "${record.fileName} ($sizeStr)" else record.fileName
                DownloadSessionBus.update(DownloadState.Completed(summary = summary, lastRecord = record))
                showCompletionNotification("Download complete", summary)
            } else {
                val entries = req.mediaInfo.playlistEntries
                val total = entries.size
                val usedNames = mutableSetOf<String>()
                var completedCount = 0
                var lastSaved: DownloadRecord? = null
                val failedFirstPass = mutableListOf<Pair<Int, PlaylistEntry>>()
                var lastNotifMs = 0L

                suspend fun downloadEntry(
                    idxLabel: String,
                    currentIdx: Int,
                    batchTotal: Int,
                    entry: PlaylistEntry,
                    isRetry: Boolean,
                ): DownloadRecord {
                    val procId = "dl_pl_${currentIdx}_${System.currentTimeMillis()}"
                    activeProcessId = procId
                    val baseOverall = (((currentIdx - 1).toFloat() / batchTotal) * 100f).coerceIn(0f, 99f)

                    // Immediately publish active state before yt-dlp extraction starts
                    DownloadSessionBus.update(
                        DownloadState.Active(
                            title = entry.title,
                            phaseLabel = "${idxLabel}Preparing...",
                            progressPercent = if (isRetry) 0f else baseOverall,
                            currentItem = currentIdx,
                            totalItems = batchTotal,
                            isRetryPass = isRetry,
                        )
                    )
                    nm.notify(
                        NOTIFICATION_ID,
                        buildProgressNotification(
                            title = "${req.mediaInfo.title} ($currentIdx/$batchTotal)",
                            text = "${idxLabel}${entry.title}",
                            progress = (if (isRetry) 0f else baseOverall).toInt(),
                            indeterminate = false,
                        ),
                    )
                    lastNotifMs = System.currentTimeMillis()

                    val fileName = MediaParser.uniqueFileName(entry.title, req.format.extension, usedNames)
                    return engine.downloadSingleToDevice(
                        url = entry.url,
                        title = entry.title,
                        artist = req.mediaInfo.uploader,
                        format = req.format,
                        videoFormatId = null,
                        audioFormatId = null,
                        fileName = fileName,
                        processId = procId,
                    ) { pct, phase ->
                        if (isCancelled) return@downloadSingleToDevice
                        val overall = (((currentIdx - 1) + (pct / 100f)) / batchTotal * 100f).coerceIn(0f, 99f)
                        DownloadSessionBus.update(
                            DownloadState.Active(
                                title = entry.title,
                                phaseLabel = "$idxLabel$phase",
                                progressPercent = if (isRetry) pct else overall,
                                currentItem = currentIdx,
                                totalItems = batchTotal,
                                isRetryPass = isRetry,
                            )
                        )
                        val now = System.currentTimeMillis()
                        if (now - lastNotifMs >= 500L) {
                            nm.notify(
                                NOTIFICATION_ID,
                                buildProgressNotification(
                                    title = "${req.mediaInfo.title} ($currentIdx/$batchTotal)",
                                    text = "$idxLabel${entry.title}",
                                    progress = (if (isRetry) pct else overall).toInt(),
                                    indeterminate = false,
                                ),
                            )
                            lastNotifMs = now
                        }
                    }
                }

                for ((i, entry) in entries.withIndex()) {
                    if (isCancelled) throw CancellationException("Cancelled by user")
                    val num = i + 1
                    try {
                        val rec = downloadEntry("[$num/$total] ", num, total, entry, isRetry = false)
                        history.add(rec)
                        lastSaved = rec
                        completedCount++
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (ce: YoutubeDL.CanceledException) {
                        throw CancellationException("Cancelled", ce)
                    } catch (_: Exception) {
                        if (isCancelled) throw CancellationException("Cancelled by user")
                        failedFirstPass.add(num to entry)
                    }
                    if (num < total) delay(400L)
                }

                val skippedNotes = mutableListOf<String>()
                if (failedFirstPass.isNotEmpty() && !isCancelled) {
                    DownloadSessionBus.update(
                        DownloadState.Active(
                            title = failedFirstPass.first().second.title,
                            phaseLabel = "Retrying ${failedFirstPass.size} failed ${if (failedFirstPass.size == 1) "video" else "videos"}...",
                            progressPercent = 0f,
                            currentItem = 1,
                            totalItems = failedFirstPass.size,
                            isRetryPass = true,
                        )
                    )
                    delay(1500L)
                    for ((rIdx, pair) in failedFirstPass.withIndex()) {
                        if (isCancelled) throw CancellationException("Cancelled by user")
                        val (origNum, entry) = pair
                        val retryNum = rIdx + 1
                        try {
                            val rec = downloadEntry(
                                "[Retry $retryNum/${failedFirstPass.size}] ",
                                retryNum,
                                failedFirstPass.size,
                                entry,
                                isRetry = true,
                            )
                            history.add(rec)
                            lastSaved = rec
                            completedCount++
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (ce: YoutubeDL.CanceledException) {
                            throw CancellationException("Cancelled", ce)
                        } catch (err: Exception) {
                            if (isCancelled) throw CancellationException("Cancelled by user")
                            val shortReason = JustConvertEngine.cleanErrorMessage(err.message)?.take(72) ?: "Failed"
                            skippedNotes.add("#$origNum ${entry.title.take(26)}: $shortReason")
                        }
                        if (retryNum < failedFirstPass.size) delay(600L)
                    }
                }

                val folderLabel = if (req.format == MediaFormat.MP4) "Movies/JustConvert" else "Music/JustConvert"
                if (completedCount == 0) {
                    val reason = skippedNotes.firstOrNull() ?: "No videos in this playlist could be downloaded."
                    val msg = "0/$total downloaded. $reason"
                    DownloadSessionBus.update(DownloadState.Failed(msg))
                    showCompletionNotification("Playlist failed", msg)
                } else {
                    val summary = "$completedCount/$total saved to $folderLabel"
                    DownloadSessionBus.update(
                        DownloadState.Completed(
                            summary = summary,
                            lastRecord = lastSaved,
                            skippedNotes = skippedNotes,
                        )
                    )
                    showCompletionNotification("Playlist complete", summary)
                }
            }
        } catch (_: CancellationException) {
            DownloadSessionBus.update(DownloadState.Idle)
        } catch (_: YoutubeDL.CanceledException) {
            DownloadSessionBus.update(DownloadState.Idle)
        } catch (err: Exception) {
            if (isCancelled) {
                DownloadSessionBus.update(DownloadState.Idle)
            } else {
                val msg = JustConvertEngine.cleanErrorMessage(err.message) ?: "Download failed unexpectedly."
                DownloadSessionBus.update(DownloadState.Failed(msg))
                showCompletionNotification("Download failed", msg)
            }
        } finally {
            activeProcessId = null
            activeJob = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun cancelActiveDownload() {
        isCancelled = true
        val app = application as JustConvertApplication
        activeProcessId?.let { app.engine.cancelProcess(it) }
        activeJob?.cancel()
        activeJob = null
        activeProcessId = null
        DownloadSessionBus.update(DownloadState.Idle)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "JustConvert Downloads",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Live progress notifications for active JustConvert downloads"
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildProgressNotification(
        title: String,
        text: String,
        progress: Int,
        indeterminate: Boolean,
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DownloadForegroundService::class.java).apply { action = ACTION_CANCEL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_justconvert)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .setProgress(100, progress.coerceIn(0, 100), indeterminate)
            .addAction(0, "Cancel", cancelIntent)
            .build()
    }

    private fun showCompletionNotification(title: String, text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_justconvert)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        nm.notify(DONE_NOTIFICATION_ID, notif)
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    companion object {
        private const val CHANNEL_ID = "justconvert_downloads"
        private const val NOTIFICATION_ID = 1001
        private const val DONE_NOTIFICATION_ID = 1002
        const val ACTION_START = "com.justconvert.app.ACTION_START"
        const val ACTION_CANCEL = "com.justconvert.app.ACTION_CANCEL"

        fun start(context: Context, request: PendingDownloadRequest): Boolean {
            if (!DownloadSessionBus.tryBegin(request)) {
                return false
            }
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_START
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Exception) {
                DownloadSessionBus.failStart("Could not start download service: ${e.message?.take(100) ?: "unknown error"}")
                false
            }
        }

        fun cancel(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_CANCEL
            }
            runCatching { context.startService(intent) }
                .onFailure { DownloadSessionBus.update(DownloadState.Idle) }
        }
    }
}
