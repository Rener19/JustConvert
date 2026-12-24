package com.justconvert.app

import android.app.Application
import android.content.Context
import android.util.Log
import com.justconvert.app.data.DownloadHistoryStore
import com.justconvert.app.data.JustConvertEngine
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class JustConvertApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val engineReady = CompletableDeferred<Result<Unit>>()
    val initialUpdateReady = CompletableDeferred<Unit>()
    lateinit var historyStore: DownloadHistoryStore
        private set
    lateinit var engine: JustConvertEngine
        private set

    override fun onCreate() {
        super.onCreate()
        historyStore = DownloadHistoryStore(this)
        engine = JustConvertEngine(this, engineReady, initialUpdateReady)

        appScope.launch {
            // Reclaim ~85 MB of legacy FFmpeg user data if upgrading from an earlier build
            runCatching {
                val legacyFfmpeg = File(noBackupFilesDir, "youtubedl-android/packages/ffmpeg")
                if (legacyFfmpeg.exists()) {
                    legacyFfmpeg.deleteRecursively()
                }
            }

            val result = runCatching {
                YoutubeDL.getInstance().init(this@JustConvertApplication)
            }
            result.onFailure { err ->
                Log.e("JustConvertApp", "Failed to initialize yt-dlp", err)
            }
            if (result.isSuccess) {
                pruneUnusedPythonRuntimeArtifacts()
            }
            engineReady.complete(result)

            if (result.isSuccess) {
                runAutoUpdateIfDue()
            }
            initialUpdateReady.complete(Unit)
        }
    }

    private fun pruneUnusedPythonRuntimeArtifacts() {
        // Remove static C linker archive (~6 MB) and unused desktop Python stdlib dirs unpacked by youtubedl-android
        val pyRoot = File(noBackupFilesDir, "youtubedl-android/packages/python/usr/lib")
        if (!pyRoot.exists()) return
        listOf(
            File(pyRoot, "quickjs"),
            File(pyRoot, "python3.12/lib2to3"),
            File(pyRoot, "python3.12/pydoc_data"),
        ).forEach { target ->
            runCatching { if (target.exists()) target.deleteRecursively() }
        }
    }

    private fun runAutoUpdateIfDue() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastCheckMs = prefs.getLong(KEY_LAST_YTDLP_UPDATE_MS, 0L)
        val now = System.currentTimeMillis()
        if (lastCheckMs > 0L && now - lastCheckMs < UPDATE_INTERVAL_MS) {
            return
        }
        runCatching {
            val status = YoutubeDL.getInstance().updateYoutubeDL(
                this@JustConvertApplication,
                YoutubeDL.UpdateChannel.STABLE,
            )
            Log.i("JustConvertApp", "yt-dlp auto-update status: $status")
            prefs.edit().putLong(KEY_LAST_YTDLP_UPDATE_MS, System.currentTimeMillis()).apply()
        }.onFailure { err ->
            Log.w("JustConvertApp", "yt-dlp auto-update skipped: ${err.message}")
        }
    }

    companion object {
        private const val PREFS_NAME = "justconvert_engine_prefs"
        private const val KEY_LAST_YTDLP_UPDATE_MS = "last_ytdlp_update_ms"
        private const val UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L
    }
}
