package com.justconvert.app.data

import org.json.JSONObject
import java.net.URI
import java.util.Locale

object MediaParser {

    private val urlRegex = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
    private val allowedYouTubeHosts = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtu.be",
        "www.youtu.be",
    )

    private val unavailableTitles = setOf(
        "[deleted video]",
        "[private video]",
        "[unavailable video]",
        "[video unavailable]",
    )
    private val unavailableStates = setOf(
        "private",
        "needs_auth",
        "unavailable",
        "subscriber_only",
        "premium_only",
    )

    fun extractUrl(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null
        return urlRegex.find(rawText.trim())?.value?.trimEnd('.', ',', ')', ']')
    }

    fun isValidYouTubeUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith("-")) return false
        return runCatching {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase(Locale.US)
            val host = uri.host?.lowercase(Locale.US)
            (scheme == "https" || scheme == "http") && host != null && host in allowedYouTubeHosts
        }.getOrDefault(false)
    }

    fun isPlaylistUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        return "playlist?" in lower || "/playlist" in lower
    }

    fun sanitizeFileName(title: String, maxLen: Int = 96): String {
        val cleaned = buildString(title.length) {
            for (c in title) {
                if (c.isLetterOrDigit() || c == ' ' || c == '-' || c == '_') append(c)
            }
        }.trim(' ', '.')
        val capped = if (cleaned.length > maxLen) cleaned.take(maxLen).trimEnd(' ', '.') else cleaned
        return capped.ifEmpty { "JustConvert_Output" }
    }

    fun uniqueFileName(baseTitle: String, ext: String, usedLowerNames: MutableSet<String>): String {
        val safeBase = sanitizeFileName(baseTitle)
        var candidate = "$safeBase$ext"
        var index = 2
        while (candidate.lowercase(Locale.US) in usedLowerNames) {
            candidate = "$safeBase ($index)$ext"
            index++
        }
        usedLowerNames.add(candidate.lowercase(Locale.US))
        return candidate
    }

    fun friendlyCodec(rawCodec: String?): String {
        val c = rawCodec?.lowercase(Locale.US)?.trim().orEmpty()
        return when {
            c.isEmpty() || c == "none" -> "Unknown"
            c.startsWith("avc1") || c.contains("h264") -> "H.264"
            c.startsWith("av01") || c.contains("av1") -> "AV1"
            c.startsWith("vp9") || c.startsWith("vp09") -> "VP9"
            c.startsWith("hev1") || c.startsWith("hvc1") -> "HEVC"
            c.startsWith("mp4a") || c.contains("aac") -> "AAC"
            c.contains("opus") -> "Opus"
            c.contains("vorbis") -> "Vorbis"
            else -> rawCodec.orEmpty().substringBefore('.')
        }
    }

    fun formatFileSize(bytes: Long?): String {
        if (bytes == null || bytes <= 0L) return ""
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / kb)
            bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / mb)
            else -> String.format(Locale.US, "%.2f GB", bytes / gb)
        }
    }

    fun formatDuration(seconds: Long?): String {
        if (seconds == null || seconds <= 0L) return ""
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%d:%02d", m, s)
        }
    }

    fun parseMediaInfoJson(sourceUrl: String, rawJson: String, isPlaylistRequest: Boolean): MediaInfo {
        val root = JSONObject(rawJson)
        val type = root.optString("_type", "")
        val hasEntries = root.has("entries") && !root.isNull("entries")

        if (isPlaylistRequest || type == "playlist" || hasEntries) {
            val entriesArr = root.optJSONArray("entries")
            val entries = mutableListOf<PlaylistEntry>()
            var firstThumb: String? = pickThumbnail(root)

            if (entriesArr != null) {
                for (i in 0 until entriesArr.length()) {
                    val item = entriesArr.optJSONObject(i) ?: continue
                    val id = item.optString("id", "").trim()
                    val title = item.optString("title", "").ifBlank { "Video ${i + 1}" }
                    val availability = item.optString("availability", "").trim().lowercase(Locale.US)
                    val titleLower = title.trim().lowercase(Locale.US)
                    if (titleLower in unavailableTitles || availability in unavailableStates) {
                        continue
                    }
                    // yt-dlp flat-playlist sometimes marks hidden/unavailable entries with no channel and no duration
                    val hasChannel = item.optString("channel", "").isNotBlank() ||
                        item.optString("uploader", "").isNotBlank() ||
                        item.optString("channel_id", "").isNotBlank()
                    val rawDur = item.optLong("duration", -1L)
                    if (!hasChannel && rawDur <= 0L && titleLower.startsWith("[") && titleLower.endsWith("]")) {
                        continue
                    }
                    val itemUrl = item.optString("webpage_url", "").ifBlank {
                        item.optString("url", "").let { u ->
                            when {
                                u.startsWith("http") -> u
                                id.isNotBlank() -> "https://www.youtube.com/watch?v=$id"
                                else -> ""
                            }
                        }
                    }
                    if (itemUrl.isBlank()) continue
                    val entryThumb = pickThumbnail(item) ?: id.takeIf { it.isNotBlank() }?.let {
                        "https://i.ytimg.com/vi/$it/mqdefault.jpg"
                    }
                    if (firstThumb == null) {
                        firstThumb = pickThumbnail(item) ?: id.takeIf { it.isNotBlank() }?.let {
                            "https://i.ytimg.com/vi/$it/hqdefault.jpg"
                        }
                    }
                    val dur = item.optLong("duration", -1L).takeIf { it > 0L }
                    entries.add(
                        PlaylistEntry(
                            id = id.ifBlank { "item_$i" },
                            title = title,
                            url = itemUrl,
                            durationSeconds = dur,
                            thumbnailUrl = entryThumb,
                        )
                    )
                }
            }

            if (entries.isEmpty()) {
                throw IllegalStateException("No playable videos were found in this playlist, or it is private.")
            }

            return MediaInfo(
                sourceUrl = sourceUrl,
                title = root.optString("title", "").ifBlank { "YouTube Playlist" },
                uploader = root.optString("uploader", "").ifBlank { root.optString("channel", "").ifBlank { null } },
                thumbnailUrl = firstThumb,
                durationSeconds = null,
                isPlaylist = true,
                playlistEntries = entries,
            )
        }

        // Single video stream parsing
        val formatsArr = root.optJSONArray("formats")
        val rawVideos = mutableListOf<VideoStreamOption>()
        val rawAudios = mutableListOf<AudioStreamOption>()

        if (formatsArr != null) {
            for (i in 0 until formatsArr.length()) {
                val f = formatsArr.optJSONObject(i) ?: continue
                val formatId = f.optString("format_id", "").trim()
                if (formatId.isBlank()) continue
                val ext = f.optString("ext", "").lowercase(Locale.US)
                val vcodec = f.optString("vcodec", "none")
                val acodec = f.optString("acodec", "none")
                val hasVideo = vcodec.isNotBlank() && !vcodec.equals("none", ignoreCase = true)
                val hasAudio = acodec.isNotBlank() && !acodec.equals("none", ignoreCase = true)
                val size = f.optLong("filesize", -1L).takeIf { it > 0L }
                    ?: f.optLong("filesize_approx", -1L).takeIf { it > 0L }

                if (hasVideo) {
                    val height = f.optInt("height", 0)
                    if (height <= 0) continue
                    val fps = f.optDouble("fps", 0.0).toInt().takeIf { it > 0 }
                    rawVideos.add(
                        VideoStreamOption(
                            formatId = formatId,
                            resolution = "${height}p",
                            height = height,
                            fps = fps,
                            codecLabel = friendlyCodec(vcodec),
                            rawCodec = vcodec,
                            ext = ext.ifBlank { "mp4" },
                            fileSizeBytes = size,
                        )
                    )
                } else if (hasAudio) {
                    val abr = f.optDouble("abr", 0.0).toInt()
                        .takeIf { it > 0 }
                        ?: f.optDouble("tbr", 0.0).toInt().coerceAtLeast(0)
                    rawAudios.add(
                        AudioStreamOption(
                            formatId = formatId,
                            bitrateKbps = abr,
                            codecLabel = friendlyCodec(acodec),
                            rawCodec = acodec,
                            ext = ext.ifBlank { "m4a" },
                            fileSizeBytes = size,
                        )
                    )
                }
            }
        }

        // Deduplicate & sort videos: highest resolution first, then H.264 preference, then higher FPS
        val videos = rawVideos
            .sortedWith(
                compareByDescending<VideoStreamOption> { it.height }
                    .thenByDescending { if (it.codecLabel == "H.264") 2 else if (it.codecLabel == "VP9") 1 else 0 }
                    .thenByDescending { it.fps ?: 0 }
                    .thenByDescending { it.fileSizeBytes ?: 0L }
            )
            .distinctBy { "${it.height}_${it.codecLabel}_${it.fps ?: 30}" }

        // Deduplicate & sort audios: highest bitrate first, prefer Opus / AAC
        val audios = rawAudios
            .sortedWith(
                compareByDescending<AudioStreamOption> { it.bitrateKbps }
                    .thenByDescending { if (it.codecLabel == "Opus") 2 else if (it.codecLabel == "AAC") 1 else 0 }
            )
            .distinctBy { "${it.bitrateKbps}_${it.codecLabel}" }

        return MediaInfo(
            sourceUrl = sourceUrl,
            title = root.optString("title", "").ifBlank { "Untitled Video" },
            uploader = root.optString("uploader", "").ifBlank { root.optString("channel", "").ifBlank { null } },
            thumbnailUrl = pickThumbnail(root),
            durationSeconds = root.optLong("duration", -1L).takeIf { it > 0L },
            isPlaylist = false,
            videoStreams = videos,
            audioStreams = audios,
        )
    }

    private fun pickThumbnail(obj: JSONObject): String? {
        val direct = obj.optString("thumbnail", "").trim()
        if (direct.startsWith("http")) return direct
        val arr = obj.optJSONArray("thumbnails") ?: return null
        for (i in arr.length() - 1 downTo 0) {
            val url = arr.optJSONObject(i)?.optString("url", "")?.trim().orEmpty()
            if (url.startsWith("http")) return url
        }
        return null
    }
}
