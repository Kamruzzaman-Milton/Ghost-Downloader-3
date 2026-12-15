package com.example.features

import com.example.models.M3u8StreamOption
import java.net.URI

data class M3u8KeyInfo(
    val method: String,
    val keyUri: String? = null,
    val ivHex: String? = null
)

data class M3u8Segment(
    val index: Int,
    val url: String,
    val durationSec: Double,
    val keyInfo: M3u8KeyInfo? = null,
    val byteRange: Pair<Long, Long>? = null
)

data class M3u8MediaPlaylist(
    val segments: List<M3u8Segment>,
    val initSegmentUrl: String?,
    val isLive: Boolean,
    val totalDurationSec: Double,
    val targetDurationSec: Double,
    val hasDrm: Boolean
)

object M3u8ManifestParser {

    fun isM3u8Content(body: String): Boolean {
        val trimmed = body.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return trimmed.startsWith("#EXTM3U")
    }

    fun isMasterPlaylist(body: String): Boolean {
        return body.contains("#EXT-X-STREAM-INF")
    }

    fun parseMasterStreams(baseUrl: String, body: String): List<M3u8StreamOption> {
        val lines = body.lines()
        val streams = mutableListOf<M3u8StreamOption>()
        var pendingAttrs: Map<String, String>? = null
        var idx = 0

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pendingAttrs = parseAttributeList(line.removePrefix("#EXT-X-STREAM-INF:"))
            } else if (!line.startsWith("#") && pendingAttrs != null) {
                val resolvedUrl = resolveUrl(baseUrl, line)
                val bw = pendingAttrs["BANDWIDTH"]?.toLongOrNull() ?: 0L
                val resolution = pendingAttrs["RESOLUTION"].orEmpty()
                val codecs = pendingAttrs["CODECS"].orEmpty().trim('"')
                val labelParts = buildList {
                    if (resolution.isNotEmpty()) add(resolution)
                    if (bw > 0L) add("${bw / 1000} kbps")
                    if (isEmpty()) add("Stream #${idx + 1}")
                }
                streams.add(
                    M3u8StreamOption(
                        id = "variant_$idx",
                        label = labelParts.joinToString(" · "),
                        url = resolvedUrl,
                        bandwidth = bw,
                        resolution = resolution,
                        codecs = codecs
                    )
                )
                idx++
                pendingAttrs = null
            }
        }
        return streams.sortedByDescending { it.bandwidth }
    }

    fun parseMediaPlaylist(baseUrl: String, body: String): M3u8MediaPlaylist {
        val lines = body.lines()
        val segments = mutableListOf<M3u8Segment>()
        var initSegmentUrl: String? = null
        var currentKey: M3u8KeyInfo? = null
        var hasDrm = false
        var hasEndList = false
        var isVodType = false
        var targetDuration = 5.0
        var totalDuration = 0.0
        var pendingDuration = 0.0
        var pendingByteRange: Pair<Long, Long>? = null
        var lastByteRangeEnd = -1L
        var index = 0

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line == "#EXT-X-ENDLIST" -> hasEndList = true
                line.startsWith("#EXT-X-PLAYLIST-TYPE:") -> {
                    val type = line.removePrefix("#EXT-X-PLAYLIST-TYPE:").trim().uppercase()
                    if (type == "VOD") isVodType = true
                }
                line.startsWith("#EXT-X-TARGETDURATION:") -> {
                    targetDuration = line.removePrefix("#EXT-X-TARGETDURATION:").toDoubleOrNull() ?: 5.0
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributeList(line.removePrefix("#EXT-X-MAP:"))
                    val uri = attrs["URI"]?.trim('"')
                    if (!uri.isNullOrBlank()) {
                        initSegmentUrl = resolveUrl(baseUrl, uri)
                    }
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributeList(line.removePrefix("#EXT-X-KEY:"))
                    val method = attrs["METHOD"]?.trim('"')?.uppercase() ?: "NONE"
                    when (method) {
                        "NONE" -> currentKey = null
                        "AES-128" -> {
                            val keyUri = attrs["URI"]?.trim('"')?.let { resolveUrl(baseUrl, it) }
                            val iv = attrs["IV"]?.trim('"')
                            currentKey = M3u8KeyInfo(method = method, keyUri = keyUri, ivHex = iv)
                        }
                        else -> {
                            hasDrm = true
                            currentKey = M3u8KeyInfo(method = method)
                        }
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val spec = line.removePrefix("#EXT-X-BYTERANGE:").trim()
                    val lenPart = spec.substringBefore('@').toLongOrNull()
                    val offsetPart = if (spec.contains('@')) spec.substringAfter('@').toLongOrNull() else (lastByteRangeEnd + 1L)
                    if (lenPart != null && lenPart > 0L && offsetPart != null && offsetPart >= 0L) {
                        val end = offsetPart + lenPart - 1L
                        pendingByteRange = offsetPart to end
                        lastByteRangeEnd = end
                    }
                }
                line.startsWith("#EXTINF:") -> {
                    val durPart = line.removePrefix("#EXTINF:").substringBefore(',').trim()
                    pendingDuration = durPart.toDoubleOrNull() ?: 0.0
                }
                !line.startsWith("#") -> {
                    val segUrl = resolveUrl(baseUrl, line)
                    segments.add(
                        M3u8Segment(
                            index = index++,
                            url = segUrl,
                            durationSec = pendingDuration,
                            keyInfo = currentKey,
                            byteRange = pendingByteRange
                        )
                    )
                    totalDuration += pendingDuration
                    pendingDuration = 0.0
                    pendingByteRange = null
                }
            }
        }

        val isLive = !hasEndList && !isVodType
        return M3u8MediaPlaylist(
            segments = segments,
            initSegmentUrl = initSegmentUrl,
            isLive = isLive,
            totalDurationSec = totalDuration,
            targetDurationSec = targetDuration,
            hasDrm = hasDrm
        )
    }

    fun resolveUrl(baseUrl: String, relative: String): String {
        return runCatching {
            URI(baseUrl).resolve(relative).toString()
        }.getOrDefault(relative)
    }

    private fun parseAttributeList(raw: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val sb = StringBuilder()
        var inQuotes = false
        val tokens = mutableListOf<String>()
        for (ch in raw) {
            when {
                ch == '"' -> {
                    inQuotes = !inQuotes
                    sb.append(ch)
                }
                ch == ',' && !inQuotes -> {
                    tokens.add(sb.toString())
                    sb.clear()
                }
                else -> sb.append(ch)
            }
        }
        if (sb.isNotEmpty()) tokens.add(sb.toString())
        for (token in tokens) {
            val eq = token.indexOf('=')
            if (eq > 0) {
                val k = token.substring(0, eq).trim().uppercase()
                val v = token.substring(eq + 1).trim()
                result[k] = v
            }
        }
        return result
    }
}
