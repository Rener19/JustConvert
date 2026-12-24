package com.justconvert.app

import android.app.Application
import android.util.Log
import com.justconvert.app.data.DownloadHistoryStore
import com.justconvert.app.data.JustConvertEngine
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class JustConvertApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val engineReady = CompletableDeferred<Result<Unit>>()
    lateinit var historyStore: DownloadHistoryStore
        private set
    lateinit var engine: JustConvertEngine
        private set

    override fun onCreate() {
        super.onCreate()
        historyStore = DownloadHistoryStore(this)
        engine = JustConvertEngine(this, engineReady)

        appScope.launch {
            val result = runCatching {
                YoutubeDL.getInstance().init(this@JustConvertApplication)
                FFmpeg.getInstance().init(this@JustConvertApplication)
            }
            result.onFailure { err ->
                Log.e("JustConvertApp", "Failed to initialize yt-dlp/ffmpeg", err)
            }
            engineReady.complete(result)
        }
    }
}
