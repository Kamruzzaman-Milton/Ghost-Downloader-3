package com.example.models

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class TaskStatus(val label: String) {
    WAITING("Waiting"),
    RUNNING("Downloading"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    FAILED("Failed")
}

enum class DownloadCategory(val label: String, val extensions: Set<String>) {
    VIDEO("Video", setOf("mp4", "mkv", "webm", "avi", "mov", "flv", "ts", "m4v", "3gp", "3g2", "mpg", "mpeg", "wmv", "vob", "m3u8", "mpd")),
    AUDIO("Audio", setOf("mp3", "flac", "aac", "wav", "ogg", "m4a", "opus", "wma")),
    IMAGES("Images", setOf("jpg", "jpeg", "png", "webp", "gif", "svg", "bmp", "avif", "heic")),
    SUBTITLES("Subtitles", setOf("srt", "ass", "vtt", "sub", "ssa", "lrc")),
    DOCUMENTS("Documents", setOf("pdf", "epub", "docx", "doc", "xlsx", "pptx", "txt", "md", "csv", "bib", "json")),
    ARCHIVES("Archives", setOf("zip", "7z", "rar", "tar", "gz", "bz2", "xz", "tgz", "zst")),
    PROGRAMS("Programs", setOf("apk", "apks", "xapk", "exe", "msi", "dmg", "pkg", "deb", "rpm", "appimage")),
    OTHER("Other", emptySet());

    companion object {
        fun classify(fileName: String, contentType: String? = null): DownloadCategory {
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
            if (ext.isNotEmpty()) {
                entries.firstOrNull { it != OTHER && ext in it.extensions }?.let { return it }
            }
            val mime = contentType?.lowercase(Locale.US).orEmpty()
            return when {
                mime.startsWith("video/") -> VIDEO
                mime.startsWith("audio/") -> AUDIO
                mime.startsWith("image/") -> IMAGES
                mime.contains("android.package-archive") -> PROGRAMS
                mime.contains("pdf") || mime.startsWith("text/") -> DOCUMENTS
                mime.contains("zip") || mime.contains("gzip") || mime.contains("tar") || mime.contains("7z") -> ARCHIVES
                else -> OTHER
            }
        }
    }
}

data class ChunkBlock(
    val id: Int,
    val start: Long,
    @Volatile var position: Long,
    @Volatile var end: Long
) {
    val totalBytes: Long get() = (end - start + 1L).coerceAtLeast(0L)
    val downloadedBytes: Long get() = (position - start).coerceIn(0L, totalBytes)
    val remainingBytes: Long get() = (end - position + 1L).coerceAtLeast(0L)
    val isComplete: Boolean get() = position > end

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("start", start)
        put("position", position)
        put("end", end)
    }

    companion object {
        fun fromJson(obj: JSONObject): ChunkBlock = ChunkBlock(
            id = obj.optInt("id", 0),
            start = obj.optLong("start", 0L),
            position = obj.optLong("position", 0L),
            end = obj.optLong("end", -1L)
        )

        fun encodeList(chunks: List<ChunkBlock>): String {
            val arr = JSONArray()
            chunks.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        fun decodeList(raw: String): List<ChunkBlock> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        add(fromJson(arr.getJSONObject(i)))
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

data class TaskFile(
    val fileId: String,
    val name: String,
    val relativePath: String,
    val size: Long,
    val url: String,
    val selected: Boolean = true,
    val downloadedBytes: Long = 0L,
    val completed: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("fileId", fileId)
        put("name", name)
        put("relativePath", relativePath)
        put("size", size)
        put("url", url)
        put("selected", selected)
        put("downloadedBytes", downloadedBytes)
        put("completed", completed)
    }

    companion object {
        fun fromJson(obj: JSONObject): TaskFile = TaskFile(
            fileId = obj.optString("fileId"),
            name = obj.optString("name"),
            relativePath = obj.optString("relativePath"),
            size = obj.optLong("size", -1L),
            url = obj.optString("url"),
            selected = obj.optBoolean("selected", true),
            downloadedBytes = obj.optLong("downloadedBytes", 0L),
            completed = obj.optBoolean("completed", false)
        )

        fun encodeList(files: List<TaskFile>): String {
            val arr = JSONArray()
            files.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        fun decodeList(raw: String): List<TaskFile> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        add(fromJson(arr.getJSONObject(i)))
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

data class M3u8StreamOption(
    val id: String,
    val label: String,
    val url: String,
    val bandwidth: Long = 0L,
    val resolution: String = "",
    val codecs: String = "",
    val isLive: Boolean = false,
    val hasDrm: Boolean = false,
    val durationSec: Double = 0.0,
    val segmentCount: Int = 0
)

data class RemoteProbeResult(
    val packId: String,
    val packLabel: String,
    val originalUrl: String,
    val resolvedUrl: String,
    val fileName: String,
    val fileSize: Long,
    val supportsRange: Boolean,
    val contentType: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val files: List<TaskFile> = emptyList(),
    val m3u8Streams: List<M3u8StreamOption> = emptyList(),
    val isM3u8Live: Boolean = false,
    val hasDrmWarning: Boolean = false,
    val badgeNote: String? = null,
    val fallbackUrls: List<String> = emptyList()
)

data class TaskRuntimeMetrics(
    val taskId: String,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val activeWorkers: Int = 0,
    val chunks: List<ChunkBlock> = emptyList(),
    val statusNote: String? = null,
    val elapsedMs: Long = 0L
)

object HeaderJsonCodec {
    fun encode(headers: Map<String, String>): String {
        val obj = JSONObject()
        headers.forEach { (k, v) -> obj.put(k, v) }
        return obj.toString()
    }

    fun decode(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                obj.keys().forEach { key ->
                    put(key, obj.optString(key))
                }
            }
        }.getOrDefault(emptyMap())
    }
}

object FormatUtils {
    val VIDEO_EXTENSION_PRESETS = listOf("mp4", "mkv", "3gp", "webm", "mov", "avi", "ts")
    val GENERAL_EXTENSION_PRESETS = listOf("mp3", "m4a", "apk", "zip", "pdf")

    private val NON_FILE_TLDS = setOf(
        "com", "net", "org", "io", "co", "in", "bd", "uk", "us", "info", "biz",
        "php", "html", "htm", "asp", "aspx", "jsp", "cgi", "do", "action"
    )

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "Unknown"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 B/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatEta(seconds: Long): String {
        if (seconds < 0L) return "--:--"
        val hrs = seconds / 3600L
        val mins = (seconds % 3600L) / 60L
        val secs = seconds % 60L
        return if (hrs > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun formatEtaHuman(seconds: Long): String {
        if (seconds < 0L) return "Calculating..."
        if (seconds < 60L) return "${seconds}s left"
        val hrs = seconds / 3600L
        val mins = (seconds % 3600L) / 60L
        val secs = seconds % 60L
        return when {
            hrs > 0L -> "${hrs}h ${mins}m left"
            secs > 0L -> "${mins}m ${secs}s left"
            else -> "${mins}m left"
        }
    }

    fun formatDuration(durationMs: Long): String {
        if (durationMs <= 0L) return "< 1s"
        val totalSec = (durationMs / 1000L).coerceAtLeast(1L)
        val hrs = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return when {
            hrs > 0L -> "${hrs}h ${mins}m ${secs}s"
            mins > 0L -> if (secs > 0L) "${mins}m ${secs}s" else "${mins}m"
            else -> "${secs}s"
        }
    }

    fun extractExtension(fileName: String): String {
        val trimmed = fileName.trim()
        val dot = trimmed.lastIndexOf('.')
        if (dot <= 0 || dot >= trimmed.length - 1) return ""
        val ext = trimmed.substring(dot + 1).lowercase(Locale.US)
        return if (ext.length <= 10 && ext.all { it.isLetterOrDigit() }) ext else ""
    }

    fun splitFileName(fileName: String): Pair<String, String> {
        val ext = extractExtension(fileName)
        if (ext.isEmpty()) return fileName to ""
        val dot = fileName.lastIndexOf('.')
        return fileName.substring(0, dot) to ext
    }

    fun replaceExtension(fileName: String, newExtRaw: String): String {
        val cleanExt = newExtRaw.trim().trimStart('.').replace(Regex("[^A-Za-z0-9]"), "").lowercase(Locale.US)
        val (stem, _) = splitFileName(fileName)
        val safeStem = stem.trimEnd('.').ifBlank { "download" }
        return if (cleanExt.isEmpty()) safeStem else "$safeStem.$cleanExt"
    }

    fun isLikelyNonFileExtension(ext: String): Boolean {
        return ext.lowercase(Locale.US) in NON_FILE_TLDS
    }

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
            .trim()
            .trim('.')
        val nonEmpty = cleaned.ifBlank { "download_${System.currentTimeMillis()}" }
        if (nonEmpty.length <= 120) return nonEmpty
        val dot = nonEmpty.lastIndexOf('.')
        return if (dot in 1 until (nonEmpty.length - 1) && (nonEmpty.length - dot) <= 12) {
            val ext = nonEmpty.substring(dot)
            nonEmpty.substring(0, (120 - ext.length).coerceAtLeast(1)) + ext
        } else {
            nonEmpty.take(120)
        }
    }

    fun sanitizeHeaders(raw: Map<String, String>): Map<String, String> {
        return buildMap {
            raw.forEach { (k, v) ->
                val cleanK = k.replace(Regex("[\\r\\n\\u0000-\\u001F\\u007F]"), "").trim()
                val cleanV = v.replace(Regex("[\\r\\n\\u0000-\\u001F\\u007F]"), "").trim()
                if (cleanK.isNotEmpty() && cleanV.isNotEmpty()) {
                    put(cleanK, cleanV)
                }
            }
        }
    }
}
