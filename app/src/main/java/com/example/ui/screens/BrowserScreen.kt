package com.example.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.models.FormatUtils
import com.example.ui.components.BadgePill
import org.json.JSONArray
import java.util.Locale

data class SniffedMedia(
    val url: String,
    val mimeHint: String,
    val titleHint: String,
    val headers: Map<String, String>,
    val isSegment: Boolean = false,
    val capturedAt: Long = System.currentTimeMillis()
)

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    currentUrl: String,
    pendingNavigateUrl: String?,
    webViewState: Bundle,
    sniffedMedia: List<SniffedMedia>,
    onConsumePendingNavigate: () -> Unit,
    onUrlUpdated: (String) -> Unit,
    onMediaSniffed: (SniffedMedia) -> Unit,
    onClearSniffedMedia: () -> Unit,
    onDownloadSniffed: (SniffedMedia, Boolean) -> Unit,
    onCapturedExternalLink: (url: String, suggestedName: String?, headers: Map<String, String>) -> Unit,
    onNavigateBackToTasks: () -> Unit,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    var addressInput by remember(currentUrl) { mutableStateOf(currentUrl) }
    var pageTitle by remember { mutableStateOf("") }
    var loadProgress by remember { mutableIntStateOf(100) }
    var isLoading by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var showMediaSheet by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val latestPageUrlRef = remember { java.util.concurrent.atomic.AtomicReference(currentUrl) }

    val primaryCount = remember(sniffedMedia) { sniffedMedia.count { !it.isSegment } }
    val displayCount = if (primaryCount > 0) primaryCount else sniffedMedia.size

    fun navigateTo(raw: String) {
        focusManager.clearFocus()
        val normalized = normalizeBrowserInput(raw)
        addressInput = normalized
        latestPageUrlRef.set(normalized)
        onUrlUpdated(normalized)
        webViewRef?.loadUrl(normalized)
    }

    LaunchedEffect(pendingNavigateUrl) {
        if (!pendingNavigateUrl.isNullOrBlank()) {
            navigateTo(pendingNavigateUrl)
            onConsumePendingNavigate()
        }
    }

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onNavigateBackToTasks()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                runCatching { wv.saveState(webViewState) }
                wv.stopLoading()
                wv.destroy()
            }
            webViewRef = null
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Compact Browser Address & Control Bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 2.dp
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    IconButton(
                        onClick = { webViewRef?.goBack() },
                        enabled = canGoBack,
                        modifier = Modifier.size(40.dp).testTag("browser_back_btn")
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                    IconButton(
                        onClick = { webViewRef?.goForward() },
                        enabled = canGoForward,
                        modifier = Modifier.size(40.dp).testTag("browser_forward_btn")
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = "Forward")
                    }
                    OutlinedTextField(
                        value = addressInput,
                        onValueChange = { addressInput = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium,
                        placeholder = { Text("Enter URL or search...") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { navigateTo(addressInput) }),
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("browser_url_input")
                    )
                    IconButton(
                        onClick = {
                            if (isLoading) webViewRef?.stopLoading() else webViewRef?.reload()
                        },
                        modifier = Modifier.size(40.dp).testTag("browser_reload_btn")
                    ) {
                        Icon(
                            if (isLoading) Icons.Outlined.Close else Icons.Outlined.Refresh,
                            contentDescription = if (isLoading) "Stop" else "Reload"
                        )
                    }
                    IconButton(
                        onClick = {
                            webViewRef?.let { scanDomForMedia(it, pageTitle, onMediaSniffed) }
                            showMediaSheet = true
                        },
                        modifier = Modifier.size(40.dp).testTag("browser_sniffer_btn")
                    ) {
                        BadgedBox(
                            badge = {
                                if (displayCount > 0) {
                                    Badge { Text(displayCount.coerceAtMost(99).toString()) }
                                }
                            }
                        ) {
                            Icon(Icons.Outlined.VideoLibrary, contentDescription = "Grabbed Media")
                        }
                    }
                }
                if (isLoading && loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier.fillMaxWidth().height(2.dp)
                    )
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = true
                            mediaPlaybackRequiresUserGesture = false
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            builtInZoomControls = true
                            displayZoomControls = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        }
                        val cookieMgr = CookieManager.getInstance()
                        cookieMgr.setAcceptCookie(true)
                        cookieMgr.setAcceptThirdPartyCookies(this, true)

                        val wvUserAgent = settings.userAgentString.orEmpty()

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                                isLoading = newProgress < 100
                            }

                            override fun onReceivedTitle(view: WebView?, title: String?) {
                                if (!title.isNullOrBlank()) pageTitle = title
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                isLoading = true
                                if (!url.isNullOrBlank()) {
                                    addressInput = url
                                    latestPageUrlRef.set(url)
                                    onUrlUpdated(url)
                                }
                                canGoBack = view?.canGoBack() == true
                                canGoForward = view?.canGoForward() == true
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                isLoading = false
                                if (!url.isNullOrBlank()) {
                                    addressInput = url
                                    latestPageUrlRef.set(url)
                                    onUrlUpdated(url)
                                }
                                canGoBack = view?.canGoBack() == true
                                canGoForward = view?.canGoForward() == true
                                if (view != null) {
                                    scanDomForMedia(view, pageTitle, onMediaSniffed)
                                }
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val reqUrl = request?.url?.toString().orEmpty()
                                val scheme = request?.url?.scheme?.lowercase(Locale.US).orEmpty()
                                if (scheme == "http" || scheme == "https") return false
                                if (scheme in setOf("thunder", "flashget", "qqdl")) {
                                    val headers = buildHeaderMap(reqUrl, view?.url, wvUserAgent, request?.requestHeaders)
                                    onCapturedExternalLink(reqUrl, null, headers)
                                    return true
                                }
                                if (scheme == "intent") {
                                    runCatching {
                                        val parsed = Intent.parseUri(reqUrl, Intent.URI_INTENT_SCHEME)
                                        val fallback = parsed.getStringExtra("browser_fallback_url")
                                        if (!fallback.isNullOrBlank()) view?.loadUrl(fallback)
                                    }
                                    return true
                                }
                                return true
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val reqUrl = request?.url?.toString().orEmpty()
                                if (reqUrl.startsWith("http", ignoreCase = true)) {
                                    val classification = classifySniffedMediaUrl(reqUrl)
                                    if (classification != null) {
                                        val pageUrl = latestPageUrlRef.get()
                                        val headers = buildHeaderMap(
                                            streamUrl = reqUrl,
                                            pageUrl = pageUrl,
                                            fallbackUa = wvUserAgent,
                                            reqHeaders = request?.requestHeaders
                                        )
                                        val item = SniffedMedia(
                                            url = reqUrl,
                                            mimeHint = classification.first,
                                            titleHint = pageTitle,
                                            headers = headers,
                                            isSegment = classification.second
                                        )
                                        view?.post { onMediaSniffed(item) }
                                    }
                                }
                                // Return null so WebView loads and plays media natively without interference
                                return null
                            }
                        }

                        setDownloadListener { dlUrl, userAgent, contentDisposition, mimetype, _ ->
                            if (dlUrl.isNullOrBlank()) return@setDownloadListener
                            val guessedName = runCatching {
                                URLUtil.guessFileName(dlUrl, contentDisposition, mimetype)
                            }.getOrNull()
                            val headers = buildHeaderMap(
                                streamUrl = dlUrl,
                                pageUrl = url ?: addressInput,
                                fallbackUa = userAgent.ifBlank { wvUserAgent },
                                reqHeaders = null
                            )
                            onCapturedExternalLink(dlUrl, guessedName, headers)
                        }

                        if (!webViewState.isEmpty) {
                            restoreState(webViewState)
                        } else {
                            loadUrl(currentUrl)
                        }
                        webViewRef = this
                    }
                }
            )

            if (displayCount > 0) {
                ExtendedFloatingActionButton(
                    onClick = { showMediaSheet = true },
                    icon = { Icon(Icons.Outlined.VideoLibrary, contentDescription = null) },
                    text = { Text("Grab Media ($displayCount)") },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                        .testTag("fab_grab_media")
                )
            }
        }
    }

    if (showMediaSheet) {
        ModalBottomSheet(
            onDismissRequest = { showMediaSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Detected Media Streams", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Captured with page Cookies, Referer & User-Agent",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (sniffedMedia.isNotEmpty()) {
                        IconButton(onClick = onClearSniffedMedia) {
                            Icon(Icons.Outlined.DeleteSweep, contentDescription = "Clear detected media")
                        }
                    }
                }

                if (sniffedMedia.isEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Outlined.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("No streams grabbed yet", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Press Play on the video in the page above so the player requests the stream, then tap Grab Media.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = { webViewRef?.let { scanDomForMedia(it, pageTitle, onMediaSniffed) } }
                            ) {
                                Text("Scan Page Again")
                            }
                        }
                    }
                } else {
                    val sorted = remember(sniffedMedia) {
                        sniffedMedia.sortedWith(compareBy<SniffedMedia> { it.isSegment }.thenByDescending { it.capturedAt })
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(sorted, key = { it.url }) { item ->
                            SniffedMediaCard(
                                item = item,
                                onDownloadNow = {
                                    showMediaSheet = false
                                    onDownloadSniffed(item, true)
                                },
                                onOpenOptions = {
                                    showMediaSheet = false
                                    onDownloadSniffed(item, false)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SniffedMediaCard(
    item: SniffedMedia,
    onDownloadNow: () -> Unit,
    onOpenOptions: () -> Unit
) {
    val uri = remember(item.url) { runCatching { Uri.parse(item.url) }.getOrNull() }
    val host = uri?.host.orEmpty()
    val hasCookie = item.headers.keys.any { it.equals("Cookie", ignoreCase = true) }
    val hasReferer = item.headers.keys.any { it.equals("Referer", ignoreCase = true) }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                BadgePill(
                    text = item.mimeHint,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
                if (hasCookie) {
                    BadgePill(
                        text = "Cookie",
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
                if (hasReferer) {
                    BadgePill(
                        text = "Referer",
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                }
                Spacer(Modifier.weight(1f))
                if (host.isNotBlank()) {
                    Text(
                        host,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (item.titleHint.isNotBlank()) {
                Text(
                    text = item.titleHint,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = item.url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onDownloadNow,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Download")
                }
                OutlinedButton(onClick = onOpenOptions) {
                    Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Options")
                }
            }
        }
    }
}

private fun scanDomForMedia(
    webView: WebView,
    pageTitle: String,
    onMediaSniffed: (SniffedMedia) -> Unit
) {
    val pageUrl = webView.url.orEmpty()
    val ua = webView.settings.userAgentString.orEmpty()
    val js = """
        (function() {
            var urls = [];
            var nodes = document.querySelectorAll('video, audio, source');
            for (var i = 0; i < nodes.length; i++) {
                var u = nodes[i].currentSrc || nodes[i].src || nodes[i].getAttribute('src');
                if (u && u.indexOf('http') === 0) urls.push(u);
            }
            return JSON.stringify(urls);
        })();
    """.trimIndent()
    webView.evaluateJavascript(js) { raw ->
        runCatching {
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.isEmpty() || cleaned == "null") return@runCatching
            val unquoted = if (cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
                org.json.JSONTokener(cleaned).nextValue().toString()
            } else cleaned
            val arr = JSONArray(unquoted)
            for (i in 0 until arr.length()) {
                val u = arr.optString(i).trim()
                if (u.startsWith("http", ignoreCase = true)) {
                    val hint = classifySniffedMediaUrl(u)?.first ?: "VIDEO"
                    val headers = buildHeaderMap(u, pageUrl, ua, null)
                    onMediaSniffed(
                        SniffedMedia(
                            url = u,
                            mimeHint = hint,
                            titleHint = pageTitle,
                            headers = headers,
                            isSegment = false
                        )
                    )
                }
            }
        }
    }
}

private fun buildHeaderMap(
    streamUrl: String,
    pageUrl: String?,
    fallbackUa: String,
    reqHeaders: Map<String, String>?
): Map<String, String> {
    val raw = linkedMapOf<String, String>()
    if (fallbackUa.isNotBlank()) raw["User-Agent"] = fallbackUa
    reqHeaders?.forEach { (k, v) ->
        if (k.isNotBlank() && v.isNotBlank()) raw[k] = v
    }
    if (!raw.keys.any { it.equals("Referer", ignoreCase = true) } && !pageUrl.isNullOrBlank() && pageUrl.startsWith("http", true)) {
        raw["Referer"] = pageUrl
        val pUri = runCatching { Uri.parse(pageUrl) }.getOrNull()
        if (!pUri?.scheme.isNullOrBlank() && !pUri?.host.isNullOrBlank()) {
            raw.putIfAbsent("Origin", "${pUri!!.scheme}://${pUri.host}")
        }
    }
    val cookieMgr = CookieManager.getInstance()
    val cStream = runCatching { cookieMgr.getCookie(streamUrl) }.getOrNull().orEmpty()
    val cPage = if (!pageUrl.isNullOrBlank()) runCatching { cookieMgr.getCookie(pageUrl) }.getOrNull().orEmpty() else ""
    val mergedCookie = listOf(cStream, cPage)
        .filter { it.isNotBlank() }
        .flatMap { it.split(';') }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .joinToString("; ")
    if (mergedCookie.isNotBlank()) {
        raw["Cookie"] = mergedCookie
    }
    return FormatUtils.sanitizeHeaders(raw)
}

private fun normalizeBrowserInput(raw: String): String {
    val t = raw.trim()
    if (t.isEmpty()) return "https://www.google.com"
    if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
    if (!t.contains(' ') && t.contains('.')) return "https://$t"
    return "https://www.google.com/search?q=${Uri.encode(t)}"
}

private fun classifySniffedMediaUrl(url: String): Pair<String, Boolean>? {
    val cleanPath = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
    val lowerFull = url.lowercase(Locale.US)

    val ignoredExt = setOf(".js", ".css", ".png", ".jpg", ".jpeg", ".webp", ".svg", ".gif", ".ico", ".woff", ".woff2", ".ttf", ".json", ".vtt", ".srt")
    if (ignoredExt.any { cleanPath.endsWith(it) }) return null

    return when {
        cleanPath.endsWith(".m3u8") || cleanPath.endsWith(".m3u") || lowerFull.contains(".m3u8?") || lowerFull.contains("playlist.m3u8") || lowerFull.contains("master.m3u8") ->
            "HLS/M3U8" to false
        cleanPath.endsWith(".mpd") || lowerFull.contains(".mpd?") ->
            "DASH/MPD" to false
        cleanPath.endsWith(".mp4") || cleanPath.endsWith(".m4v") || lowerFull.contains(".mp4?") ->
            "MP4" to false
        cleanPath.endsWith(".webm") || lowerFull.contains(".webm?") ->
            "WEBM" to false
        cleanPath.endsWith(".mkv") || cleanPath.endsWith(".mov") || cleanPath.endsWith(".flv") || cleanPath.endsWith(".avi") ->
            cleanPath.substringAfterLast('.').uppercase(Locale.US) to false
        cleanPath.endsWith(".mp3") || cleanPath.endsWith(".m4a") || cleanPath.endsWith(".aac") || cleanPath.endsWith(".ogg") || cleanPath.endsWith(".flac") || cleanPath.endsWith(".wav") ->
            "AUDIO" to false
        lowerFull.contains("videoplayback") || lowerFull.contains("mime=video") || lowerFull.contains("mime=audio") || lowerFull.contains("type=video") ->
            "STREAM" to false
        cleanPath.endsWith(".ts") || cleanPath.endsWith(".m4s") ->
            "SEGMENT" to true
        else -> null
    }
}
