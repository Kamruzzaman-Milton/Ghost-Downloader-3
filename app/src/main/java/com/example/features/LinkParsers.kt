package com.example.features

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import com.example.config.AppSettings
import com.example.models.FormatUtils
import com.example.models.RemoteProbeResult
import com.example.models.TaskFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URLDecoder
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object HttpClientFactory {
    private data class ClientKey(
        val proxyEnabled: Boolean,
        val proxyHost: String,
        val proxyPort: Int,
        val connectTimeoutSec: Long,
        val multiTcpHttp11: Boolean
    )

    private val clientCache = ConcurrentHashMap<ClientKey, OkHttpClient>()

    fun buildClient(
        settings: AppSettings,
        connectTimeoutSec: Long = 15L,
        multiTcpHttp11: Boolean = false
    ): OkHttpClient {
        val cleanHost = if (settings.proxyEnabled) settings.proxyHost.trim() else ""
        val cleanPort = if (settings.proxyEnabled) settings.proxyPort else 0
        val key = ClientKey(
            proxyEnabled = settings.proxyEnabled && cleanHost.isNotBlank(),
            proxyHost = cleanHost,
            proxyPort = cleanPort,
            connectTimeoutSec = connectTimeoutSec,
            multiTcpHttp11 = multiTcpHttp11
        )
        return clientCache.getOrPut(key) {
            val dispatcher = Dispatcher().apply {
                maxRequests = 128
                maxRequestsPerHost = 64
            }
            val pool = ConnectionPool(
                if (multiTcpHttp11) 64 else 16,
                45L,
                TimeUnit.SECONDS
            )
            val builder = OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(pool)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
                .readTimeout(30L, TimeUnit.SECONDS)
                .writeTimeout(30L, TimeUnit.SECONDS)

            if (multiTcpHttp11) {
                builder.protocols(listOf(Protocol.HTTP_1_1))
            }
            if (key.proxyEnabled) {
                builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(cleanHost, cleanPort)))
            }
            builder.build()
        }
    }
}

class LinkProbeCoordinator(private val context: Context) {

    suspend fun probe(
        rawUrl: String,
        customHeaders: Map<String, String>,
        settings: AppSettings
    ): Result<RemoteProbeResult> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = rawUrl.trim()
            require(trimmed.isNotEmpty()) { "URL cannot be empty" }

            // Handle local content:// or file:// URIs forwarded from browsers or file managers
            if (trimmed.startsWith("content://") || trimmed.startsWith("file://")) {
                return@runCatching probeLocalUri(trimmed, customHeaders)
            }

            // Priority 10: Wrapped links (thunder://, flashget://, qqdl://)
            val unwrapped = unwrapSpecialScheme(trimmed)
            val targetUrl = unwrapped?.first ?: normalizeBareInput(trimmed)
            val wrappedBadge = unwrapped?.second

            val mergedHeaders = FormatUtils.sanitizeHeaders(
                buildMap {
                    put("User-Agent", settings.defaultUserAgent)
                    customHeaders.forEach { (k, v) ->
                        if (k.isNotBlank() && v.isNotBlank()) put(k.trim(), v.trim())
                    }
                }
            )
            val client = HttpClientFactory.buildClient(settings)

            // Priority 80: ArXiv / AlphaXiv / HF Papers
            parseArxivId(targetUrl)?.let { arxivId ->
                return@runCatching probeArxiv(arxivId, targetUrl, mergedHeaders, client)
            }

            // Priority 85: HuggingFace repository/dataset/space
            parseHuggingFaceRepo(targetUrl)?.let { hfTarget ->
                return@runCatching probeHuggingFace(hfTarget, targetUrl, mergedHeaders, settings, client)
            }

            // Priority 75: GitHub asset / archive / release with mirror latency racing
            if (isGitHubDownloadUrl(targetUrl)) {
                return@runCatching probeGitHub(targetUrl, mergedHeaders, settings, client, wrappedBadge)
            }

            // Priority 90: M3U8 / HLS stream check
            if (looksLikeM3u8Url(targetUrl)) {
                probeM3u8(targetUrl, mergedHeaders, client, wrappedBadge)?.let { return@runCatching it }
            }

            // Priority 100: Standard HTTP/HTTPS/FTP probe
            probeHttpDirect(
                url = targetUrl,
                originalUrl = trimmed,
                headers = mergedHeaders,
                client = client,
                packId = if (targetUrl.startsWith("ftp", ignoreCase = true)) "ftp" else "http",
                packLabel = if (targetUrl.startsWith("ftp", ignoreCase = true)) "FTP" else "HTTP",
                badgeNote = wrappedBadge,
                fallbackUrls = emptyList()
            )
        }
    }

    private fun probeLocalUri(uriString: String, headers: Map<String, String>): RemoteProbeResult {
        val uri = Uri.parse(uriString)
        var name = "captured_file"
        var size = -1L
        if (uriString.startsWith("content://")) {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        } else {
            name = uri.lastPathSegment?.substringAfterLast('/') ?: name
        }
        return RemoteProbeResult(
            packId = "local_uri",
            packLabel = "Browser URI",
            originalUrl = uriString,
            resolvedUrl = uriString,
            fileName = FormatUtils.sanitizeFileName(name),
            fileSize = size,
            supportsRange = false,
            contentType = context.contentResolver.getType(uri),
            headers = headers,
            badgeNote = "Captured from ${uri.scheme?.uppercase() ?: "URI"}"
        )
    }

    private fun normalizeBareInput(input: String): String {
        if (input.startsWith("arxiv:", ignoreCase = true)) return input
        if (input.contains("://")) return input
        return "https://$input"
    }

    // Priority 10: Thunder / FlashGet / QQDL decoding
    private fun unwrapSpecialScheme(url: String): Pair<String, String>? {
        return when {
            url.startsWith("thunder://", ignoreCase = true) -> {
                val payload = url.substring("thunder://".length).trim()
                val decoded = decodeBase64Flexible(payload)
                val inner = decoded.removePrefix("AA").removeSuffix("ZZ")
                inner to "Thunder Decoded"
            }
            url.startsWith("flashget://", ignoreCase = true) -> {
                val payload = url.substring("flashget://".length).substringBefore('&').trim()
                val decoded = decodeBase64Flexible(payload)
                val inner = decoded.removePrefix("[FLASHGET]").removeSuffix("[/FLASHGET]")
                inner to "FlashGet Decoded"
            }
            url.startsWith("qqdl://", ignoreCase = true) -> {
                val payload = url.substring("qqdl://".length).trim()
                val decoded = decodeBase64Flexible(payload)
                decoded to "QQDL Decoded"
            }
            else -> null
        }
    }

    private fun decodeBase64Flexible(encoded: String): String {
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        val utf8 = String(bytes, Charsets.UTF_8)
        return if (!utf8.contains('\uFFFD')) utf8
        else runCatching { String(bytes, Charset.forName("GBK")) }.getOrDefault(utf8)
    }

    // Priority 75: GitHub mirror acceleration
    private fun isGitHubDownloadUrl(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        if (host in setOf(
                "raw.githubusercontent.com",
                "codeload.github.com",
                "objects.githubusercontent.com",
                "gist.githubusercontent.com",
                "github-releases.githubusercontent.com"
            )
        ) return true
        if (host == "github.com") {
            val path = uri.path.orEmpty()
            return path.contains("/releases/download/") ||
                path.contains("/releases/latest/download/") ||
                path.contains("/archive/") ||
                path.contains("/raw/") ||
                path.contains("/blob/")
        }
        return false
    }

    private suspend fun probeGitHub(
        url: String,
        headers: Map<String, String>,
        settings: AppSettings,
        client: OkHttpClient,
        wrappedBadge: String?
    ): RemoteProbeResult {
        val directUrl = url.replace("/blob/", "/raw/")
        if (!settings.githubMirrorEnabled) {
            return probeHttpDirect(
                url = directUrl,
                originalUrl = url,
                headers = headers,
                client = client,
                packId = "github",
                packLabel = "GitHub",
                badgeNote = wrappedBadge ?: "Direct GitHub",
                fallbackUrls = emptyList()
            )
        }

        val candidates = listOf(
            "ghfast.top" to "https://ghfast.top/$directUrl",
            "gh-proxy" to "https://gh-proxy.com/$directUrl",
            "direct" to directUrl
        )
        val timed = coroutineScope {
            candidates.map { (name, candidateUrl) ->
                async(Dispatchers.IO) {
                    val start = System.currentTimeMillis()
                    val ok = runCatching {
                        val req = Request.Builder().url(candidateUrl).apply {
                            headers.forEach { (k, v) -> header(k, v) }
                            header("Range", "bytes=0-0")
                        }.build()
                        val call = client.newCall(req)
                        executeCancellable(call) { resp ->
                            val success = resp.isSuccessful || resp.code == 206
                            call.cancel()
                            success
                        }
                    }.getOrDefault(false)
                    Triple(name, candidateUrl, if (ok) System.currentTimeMillis() - start else Long.MAX_VALUE)
                }
            }.awaitAll()
        }
        val winner = timed.filter { it.third < Long.MAX_VALUE }.minByOrNull { it.third }
        val chosenUrl = winner?.second ?: directUrl
        val note = if (winner != null) {
            "${winner.first} (${winner.third} ms)"
        } else {
            "Direct fallback"
        }

        return probeHttpDirect(
            url = chosenUrl,
            originalUrl = url,
            headers = headers,
            client = client,
            packId = "github",
            packLabel = "GitHub",
            badgeNote = note,
            fallbackUrls = listOf(directUrl).filter { it != chosenUrl }
        )
    }

    // Priority 80: ArXiv / AlphaXiv / HF Papers
    private fun parseArxivId(url: String): String? {
        if (url.startsWith("arxiv:", ignoreCase = true)) {
            return url.substringAfter(':').trim().takeIf { it.isNotEmpty() }
        }
        val regex = Regex("""(?:arxiv\.org/(?:abs|pdf|html)/|alphaxiv\.org/(?:abs|pdf)/|huggingface\.co/papers/)([0-9]{4}\.[0-9]{4,5}(?:v\d+)?|[a-z-]+/\d{7})""", RegexOption.IGNORE_CASE)
        return regex.find(url)?.groupValues?.getOrNull(1)?.removeSuffix(".pdf")
    }

    private suspend fun probeArxiv(
        arxivId: String,
        originalUrl: String,
        headers: Map<String, String>,
        client: OkHttpClient
    ): RemoteProbeResult {
        val absUrl = "https://arxiv.org/abs/$arxivId"
        val pdfUrl = "https://arxiv.org/pdf/$arxivId.pdf"
        val srcUrl = "https://arxiv.org/src/$arxivId"
        val bibUrl = "https://arxiv.org/bibtex/$arxivId"

        var paperTitle = "arXiv_$arxivId"
        runCatching {
            val req = Request.Builder().url(absUrl).apply {
                headers.forEach { (k, v) -> header(k, v) }
            }.build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val html = resp.body?.string().orEmpty()
                    val metaRegex = Regex("""<meta\s+name=["']citation_title["']\s+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    metaRegex.find(html)?.groupValues?.getOrNull(1)?.let { title ->
                        paperTitle = FormatUtils.sanitizeFileName(unescapeHtml(title))
                    }
                }
            }
        }

        val pdfProbe = runCatching {
            probeHttpDirect(pdfUrl, originalUrl, headers, client, "arxiv", "ArXiv", "arXiv:$arxivId", emptyList())
        }.getOrNull()

        val pdfSize = pdfProbe?.fileSize ?: -1L
        val files = listOf(
            TaskFile(
                fileId = "pdf",
                name = "$paperTitle.pdf",
                relativePath = "$paperTitle.pdf",
                size = pdfSize,
                url = pdfUrl,
                selected = true
            ),
            TaskFile(
                fileId = "src",
                name = "${paperTitle}_latex_src.tar.gz",
                relativePath = "${paperTitle}_latex_src.tar.gz",
                size = -1L,
                url = srcUrl,
                selected = false
            ),
            TaskFile(
                fileId = "bib",
                name = "$paperTitle.bib",
                relativePath = "$paperTitle.bib",
                size = -1L,
                url = bibUrl,
                selected = false
            )
        )

        return RemoteProbeResult(
            packId = "arxiv",
            packLabel = "ArXiv",
            originalUrl = originalUrl,
            resolvedUrl = pdfUrl,
            fileName = "$paperTitle.pdf",
            fileSize = pdfSize,
            supportsRange = pdfProbe?.supportsRange ?: true,
            contentType = "application/pdf",
            headers = headers,
            files = files,
            badgeNote = "arXiv:$arxivId · PDF + TeX + BibTeX"
        )
    }

    // Priority 85: HuggingFace Repo / Dataset / Space
    private data class HfTarget(val type: String, val org: String, val repo: String, val host: String)

    private fun parseHuggingFaceRepo(url: String): HfTarget? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.US) ?: return null
        if (host != "huggingface.co" && host != "hf-mirror.com") return null
        val segments = uri.pathSegments.filter { it.isNotBlank() }
        if (segments.size < 2) return null
        // Skip direct file links (/resolve/ or /blob/) -> let HttpDirect handle single file downloads
        if (segments.contains("resolve") || segments.contains("blob") || segments[0] == "papers") return null
        return when (segments[0]) {
            "datasets" -> if (segments.size >= 3) HfTarget("datasets", segments[1], segments[2], host) else null
            "spaces" -> if (segments.size >= 3) HfTarget("spaces", segments[1], segments[2], host) else null
            else -> HfTarget("models", segments[0], segments[1], host)
        }
    }

    private fun probeHuggingFace(
        target: HfTarget,
        originalUrl: String,
        headers: Map<String, String>,
        settings: AppSettings,
        client: OkHttpClient
    ): RemoteProbeResult {
        val mirrorBase = settings.huggingFaceMirrorHost.trim().trimEnd('/').ifBlank { "https://${target.host}" }
        val apiType = target.type
        val apiUrl = "$mirrorBase/api/$apiType/${target.org}/${target.repo}?blobs=true"
        val reqBuilder = Request.Builder().url(apiUrl).apply {
            headers.forEach { (k, v) -> header(k, v) }
            if (settings.huggingFaceToken.isNotBlank()) {
                header("Authorization", "Bearer ${settings.huggingFaceToken.trim()}")
            }
        }
        val reqHeaders = buildMap {
            putAll(headers)
            if (settings.huggingFaceToken.isNotBlank()) {
                put("Authorization", "Bearer ${settings.huggingFaceToken.trim()}")
            }
        }

        val respJson = client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HuggingFace API returned HTTP ${resp.code}")
            resp.body?.string() ?: error("Empty HuggingFace response")
        }
        val root = JSONObject(respJson)
        val sha = root.optString("sha", "main").take(8)
        val siblings = root.optJSONArray("siblings") ?: error("No files found in HuggingFace repository")
        val pathPrefix = if (target.type == "models") "" else "${target.type}/"
        val files = buildList {
            for (i in 0 until siblings.length()) {
                val item = siblings.getJSONObject(i)
                val rfilename = item.optString("rfilename")
                if (rfilename.isNotBlank()) {
                    val lfsSize = item.optJSONObject("lfs")?.optLong("size", -1L) ?: -1L
                    val directSize = item.optLong("size", -1L)
                    val fileSize = if (lfsSize > 0L) lfsSize else directSize
                    val downloadUrl = "$mirrorBase/$pathPrefix${target.org}/${target.repo}/resolve/main/$rfilename"
                    add(
                        TaskFile(
                            fileId = "hf_$i",
                            name = rfilename.substringAfterLast('/'),
                            relativePath = rfilename,
                            size = fileSize,
                            url = downloadUrl,
                            selected = !rfilename.startsWith(".")
                        )
                    )
                }
            }
        }
        val totalSelected = files.filter { it.selected && it.size > 0L }.sumOf { it.size }
        return RemoteProbeResult(
            packId = "huggingface",
            packLabel = "HuggingFace",
            originalUrl = originalUrl,
            resolvedUrl = originalUrl,
            fileName = "${target.org}_${target.repo}",
            fileSize = if (totalSelected > 0L) totalSelected else -1L,
            supportsRange = true,
            headers = reqHeaders,
            files = files,
            badgeNote = "${files.size} files · rev $sha"
        )
    }

    // Priority 90: HLS / M3U8 Manifest
    private fun looksLikeM3u8Url(url: String): Boolean {
        val clean = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return clean.endsWith(".m3u8") || clean.endsWith(".m3u")
    }

    private fun probeM3u8(
        url: String,
        headers: Map<String, String>,
        client: OkHttpClient,
        wrappedBadge: String?
    ): RemoteProbeResult? {
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
        }.build()
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string().orEmpty()
        }
        if (!M3u8ManifestParser.isM3u8Content(body)) return null

        val baseName = FormatUtils.sanitizeFileName(
            Uri.parse(url).lastPathSegment?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "stream_${System.currentTimeMillis()}"
        ) + ".ts"

        if (M3u8ManifestParser.isMasterPlaylist(body)) {
            val streams = M3u8ManifestParser.parseMasterStreams(url, body)
            val firstMedia = streams.firstOrNull()?.let { first ->
                runCatching {
                    val mReq = Request.Builder().url(first.url).apply {
                        headers.forEach { (k, v) -> header(k, v) }
                    }.build()
                    client.newCall(mReq).execute().use { r ->
                        if (r.isSuccessful) M3u8ManifestParser.parseMediaPlaylist(first.url, r.body?.string().orEmpty()) else null
                    }
                }.getOrNull()
            }
            return RemoteProbeResult(
                packId = "m3u8",
                packLabel = "HLS/M3U8",
                originalUrl = url,
                resolvedUrl = streams.firstOrNull()?.url ?: url,
                fileName = baseName,
                fileSize = -1L,
                supportsRange = false,
                contentType = "video/mp2t",
                headers = headers,
                m3u8Streams = streams,
                isM3u8Live = firstMedia?.isLive ?: false,
                hasDrmWarning = firstMedia?.hasDrm ?: false,
                badgeNote = wrappedBadge ?: "${streams.size} stream qualities"
            )
        } else {
            val parsed = M3u8ManifestParser.parseMediaPlaylist(url, body)
            val note = buildString {
                if (parsed.isLive) append("LIVE stream") else append("VOD · ${parsed.segments.size} segments")
                if (parsed.totalDurationSec > 0) {
                    append(" · ${FormatUtils.formatEta(parsed.totalDurationSec.toLong())}")
                }
            }
            return RemoteProbeResult(
                packId = "m3u8",
                packLabel = if (parsed.isLive) "HLS LIVE" else "HLS/M3U8",
                originalUrl = url,
                resolvedUrl = url,
                fileName = baseName,
                fileSize = -1L,
                supportsRange = false,
                contentType = "video/mp2t",
                headers = headers,
                isM3u8Live = parsed.isLive,
                hasDrmWarning = parsed.hasDrm,
                badgeNote = note
            )
        }
    }

    private suspend fun <T> executeCancellable(call: Call, block: (Response) -> T): T {
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            try {
                call.execute().use { resp ->
                    val res = block(resp)
                    if (cont.isActive) cont.resume(res)
                }
            } catch (t: Throwable) {
                if (cont.isActive) cont.resumeWithException(t)
            }
        }
    }

    // Priority 100: Range: bytes=1-1 probe + M3U8 auto-detection + 403 Referer fallback
    private suspend fun probeHttpDirect(
        url: String,
        originalUrl: String,
        headers: Map<String, String>,
        client: OkHttpClient,
        packId: String,
        packLabel: String,
        badgeNote: String?,
        fallbackUrls: List<String>
    ): RemoteProbeResult {
        val firstPass = runCatching {
            probeHttpOnce(url, originalUrl, headers, client, packId, packLabel, badgeNote, fallbackUrls)
        }
        firstPass.getOrNull()?.let { return it }

        val err = firstPass.exceptionOrNull()
        val hasReferer = headers.keys.any { it.equals("Referer", ignoreCase = true) }
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        val scheme = uri?.scheme
        val host = uri?.host
        if (!hasReferer && !scheme.isNullOrBlank() && !host.isNullOrBlank()) {
            val origin = "$scheme://$host"
            val retryHeaders = FormatUtils.sanitizeHeaders(
                headers + mapOf(
                    "Referer" to "$origin/",
                    "Origin" to origin,
                    "Accept" to "*/*"
                )
            )
            val retryResult = runCatching {
                probeHttpOnce(url, originalUrl, retryHeaders, client, packId, packLabel, badgeNote, fallbackUrls)
            }.getOrNull()
            if (retryResult != null) return retryResult
        }
        throw err ?: IllegalStateException("Probe failed")
    }

    private suspend fun probeHttpOnce(
        url: String,
        originalUrl: String,
        headers: Map<String, String>,
        client: OkHttpClient,
        packId: String,
        packLabel: String,
        badgeNote: String?,
        fallbackUrls: List<String>
    ): RemoteProbeResult {
        val req1 = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
            header("Range", "bytes=1-1")
        }.build()

        val call1 = client.newCall(req1)
        val firstOutcome = executeCancellable(call1) { resp ->
            val contentType = resp.header("Content-Type")?.substringBefore(';')?.trim()
            if (isM3u8Response(resp, contentType)) {
                val finalUrl = resp.request.url.toString()
                call1.cancel()
                return@executeCancellable Pair<RemoteProbeResult?, String?>(null, finalUrl)
            }

            if (resp.code == 206) {
                val totalSize = parseContentRangeTotal(resp.header("Content-Range"))
                val finalUrl = resp.request.url.toString()
                val fileName = resolveFileName(resp, finalUrl, contentType)
                call1.cancel()
                return@executeCancellable Pair(
                    RemoteProbeResult(
                        packId = packId,
                        packLabel = packLabel,
                        originalUrl = originalUrl,
                        resolvedUrl = finalUrl,
                        fileName = fileName,
                        fileSize = totalSize,
                        supportsRange = totalSize > 0L,
                        contentType = contentType,
                        headers = headers,
                        badgeNote = badgeNote,
                        fallbackUrls = fallbackUrls
                    ),
                    null
                )
            }

            if (resp.isSuccessful) {
                val cl = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                val acceptRanges = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                val finalUrl = resp.request.url.toString()
                val fileName = resolveFileName(resp, finalUrl, contentType)
                call1.cancel()
                return@executeCancellable Pair(
                    RemoteProbeResult(
                        packId = packId,
                        packLabel = packLabel,
                        originalUrl = originalUrl,
                        resolvedUrl = finalUrl,
                        fileName = fileName,
                        fileSize = cl,
                        supportsRange = acceptRanges && cl > 0L,
                        contentType = contentType,
                        headers = headers,
                        badgeNote = badgeNote,
                        fallbackUrls = fallbackUrls
                    ),
                    null
                )
            }
            call1.cancel()
            Pair(null, null)
        }

        firstOutcome.first?.let { return it }
        firstOutcome.second?.let { m3u8Url ->
            probeM3u8(m3u8Url, headers, client, badgeNote)?.let { return it }
        }

        // Fallback 2: Range bytes=0-0 if server rejected 1-1
        val req0 = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
            header("Range", "bytes=0-0")
        }.build()
        val call0 = client.newCall(req0)
        val zeroOutcome = executeCancellable(call0) { resp0 ->
            if (resp0.isSuccessful || resp0.code == 206) {
                val ct0 = resp0.header("Content-Type")?.substringBefore(';')?.trim()
                val finalUrl = resp0.request.url.toString()
                if (isM3u8Response(resp0, ct0)) {
                    call0.cancel()
                    return@executeCancellable Pair<RemoteProbeResult?, String?>(null, finalUrl)
                }
                val total0 = if (resp0.code == 206) {
                    parseContentRangeTotal(resp0.header("Content-Range"))
                } else {
                    resp0.header("Content-Length")?.toLongOrNull() ?: -1L
                }
                val fileName = resolveFileName(resp0, finalUrl, ct0)
                call0.cancel()
                Pair(
                    RemoteProbeResult(
                        packId = packId,
                        packLabel = packLabel,
                        originalUrl = originalUrl,
                        resolvedUrl = finalUrl,
                        fileName = fileName,
                        fileSize = total0,
                        supportsRange = resp0.code == 206 && total0 > 0L,
                        contentType = ct0,
                        headers = headers,
                        badgeNote = badgeNote,
                        fallbackUrls = fallbackUrls
                    ),
                    null
                )
            } else {
                call0.cancel()
                Pair(null, null)
            }
        }
        zeroOutcome.first?.let { return it }
        zeroOutcome.second?.let { m3u8Url ->
            probeM3u8(m3u8Url, headers, client, badgeNote)?.let { return it }
        }

        // Fallback 3: Plain GET without Range header for CDNs/signed URLs rejecting Range probes
        val reqPlain = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
        }.build()
        val callPlain = client.newCall(reqPlain)
        val plainOutcome = executeCancellable(callPlain) { respPlain ->
            if (!respPlain.isSuccessful) {
                val code = respPlain.code
                val msg = respPlain.message.ifBlank { "Request failed" }
                callPlain.cancel()
                error("HTTP $code: $msg")
            }
            val ctPlain = respPlain.header("Content-Type")?.substringBefore(';')?.trim()
            val finalUrl = respPlain.request.url.toString()
            if (isM3u8Response(respPlain, ctPlain)) {
                callPlain.cancel()
                return@executeCancellable Pair<RemoteProbeResult?, String?>(null, finalUrl)
            }
            val clPlain = respPlain.header("Content-Length")?.toLongOrNull() ?: -1L
            val acceptRanges = respPlain.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
            val fileName = resolveFileName(respPlain, finalUrl, ctPlain)
            callPlain.cancel()
            Pair(
                RemoteProbeResult(
                    packId = packId,
                    packLabel = packLabel,
                    originalUrl = originalUrl,
                    resolvedUrl = finalUrl,
                    fileName = fileName,
                    fileSize = clPlain,
                    supportsRange = acceptRanges && clPlain > 0L,
                    contentType = ctPlain,
                    headers = headers,
                    badgeNote = badgeNote,
                    fallbackUrls = fallbackUrls
                ),
                null
            )
        }
        plainOutcome.first?.let { return it }
        plainOutcome.second?.let { m3u8Url ->
            probeM3u8(m3u8Url, headers, client, badgeNote)?.let { return it }
        }
        error("Probe failed")
    }

    private fun isM3u8Response(resp: Response, contentType: String?): Boolean {
        if (contentType != null && (contentType.contains("mpegurl", true) || contentType.contains("m3u8", true))) {
            return true
        }
        val cl = resp.header("Content-Length")?.toLongOrNull() ?: -1L
        val looksSmallText = (cl in 1L..524_288L) || contentType.orEmpty().startsWith("text/", true)
        if (resp.isSuccessful && looksSmallText) {
            val head = runCatching { resp.peekBody(32L).string() }.getOrDefault("")
            if (M3u8ManifestParser.isM3u8Content(head)) return true
        }
        return false
    }

    private fun parseContentRangeTotal(header: String?): Long {
        if (header.isNullOrBlank()) return -1L
        val totalPart = header.substringAfter('/', "").trim()
        return if (totalPart == "*") -1L else totalPart.toLongOrNull() ?: -1L
    }

    private fun resolveFileName(resp: Response, finalUrl: String, contentType: String?): String {
        // 1. Content-Disposition header
        parseContentDisposition(resp.header("Content-Disposition"))?.let {
            return FormatUtils.sanitizeFileName(it)
        }
        // 2. response-content-disposition query param (S3/OSS signed links)
        val uri = runCatching { Uri.parse(finalUrl) }.getOrNull()
        uri?.getQueryParameter("response-content-disposition")?.let { rcd ->
            parseContentDisposition(rcd)?.let { return FormatUtils.sanitizeFileName(it) }
        }
        // 2b. Common query parameter filename hints
        listOf("filename", "file", "name", "title").forEach { param ->
            uri?.getQueryParameter(param)?.takeIf { it.isNotBlank() && it.contains('.') }?.let {
                return FormatUtils.sanitizeFileName(decodeUrlComponent(it))
            }
        }
        // 3. Content-Location header
        resp.header("Content-Location")?.substringAfterLast('/')?.substringBefore('?')?.takeIf { it.isNotBlank() }?.let {
            return FormatUtils.sanitizeFileName(decodeUrlComponent(it))
        }
        // 4. URL last path segment
        val urlSegment = uri?.lastPathSegment?.takeIf { it.isNotBlank() }
        if (urlSegment != null) {
            val decoded = FormatUtils.sanitizeFileName(decodeUrlComponent(urlSegment))
            if (decoded.contains('.')) return decoded
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(contentType)
            return if (!ext.isNullOrBlank()) "$decoded.$ext" else decoded
        }
        // 5. Fallback MIME extension
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(contentType) ?: "bin"
        return "download_${System.currentTimeMillis()}.$ext"
    }

    private fun parseContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val starRegex = Regex("""filename\*\s*=\s*(?:UTF-8''|utf-8''|[^']*')?([^;]+)""")
        starRegex.find(header)?.groupValues?.getOrNull(1)?.trim()?.trim('"')?.let {
            return decodeUrlComponent(it)
        }
        val plainRegex = Regex("""filename\s*=\s*"?([^";]+)"?""")
        plainRegex.find(header)?.groupValues?.getOrNull(1)?.trim()?.let {
            return decodeUrlComponent(it)
        }
        return null
    }

    private fun decodeUrlComponent(raw: String): String {
        return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }

    private fun unescapeHtml(raw: String): String {
        return raw.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .trim()
    }
}
