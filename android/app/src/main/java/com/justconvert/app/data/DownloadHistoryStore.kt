package com.justconvert.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class DownloadHistoryStore(context: Context) {

    private val storageFile = File(context.filesDir, "download_history.json")
    private val lock = Any()
    private val _records = MutableStateFlow(readFromDisk())
    val records: StateFlow<List<DownloadRecord>> = _records.asStateFlow()

    fun add(record: DownloadRecord) {
        synchronized(lock) {
            val updated = (listOf(record) + _records.value.filterNot { it.id == record.id }).take(200)
            _records.value = updated
            writeToDisk(updated)
        }
    }

    fun remove(id: String) {
        synchronized(lock) {
            val updated = _records.value.filterNot { it.id == id }
            _records.value = updated
            writeToDisk(updated)
        }
    }

    fun removeMany(ids: Set<String>) {
        if (ids.isEmpty()) return
        synchronized(lock) {
            val updated = _records.value.filterNot { it.id in ids }
            _records.value = updated
            writeToDisk(updated)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            _records.value = emptyList()
            writeToDisk(emptyList())
        }
    }

    private fun readFromDisk(): List<DownloadRecord> {
        if (!storageFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(storageFile.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val fmt = if (o.optString("format") == "MP3") MediaFormat.MP3 else MediaFormat.MP4
                    add(
                        DownloadRecord(
                            id = o.optString("id"),
                            title = o.optString("title"),
                            fileName = o.optString("fileName"),
                            format = fmt,
                            fileSizeBytes = o.optLong("fileSizeBytes", 0L),
                            contentUri = o.optString("contentUri"),
                            mimeType = o.optString("mimeType", fmt.mimeType),
                            timestampMs = o.optLong("timestampMs", 0L),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeToDisk(list: List<DownloadRecord>) {
        runCatching {
            val arr = JSONArray()
            for (r in list) {
                arr.put(
                    JSONObject().apply {
                        put("id", r.id)
                        put("title", r.title)
                        put("fileName", r.fileName)
                        put("format", r.format.name)
                        put("fileSizeBytes", r.fileSizeBytes)
                        put("contentUri", r.contentUri)
                        put("mimeType", r.mimeType)
                        put("timestampMs", r.timestampMs)
                    }
                )
            }
            val tmp = File(storageFile.parentFile, "download_history.json.tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(storageFile)
        }
    }
}
