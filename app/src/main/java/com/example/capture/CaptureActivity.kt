package com.example.capture

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.CapturedDownloadIntent
import com.example.GhostApplication
import com.example.MainActivity
import com.example.config.AppSettings
import com.example.features.BatchUrlExpander
import com.example.models.DownloadCategory
import com.example.models.FormatUtils
import com.example.ui.AddDraftUiState
import com.example.ui.theme.GhostDownloaderTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONObject

object IntentCaptureExtractor {
    const val EXTRA_CAPTURED_URL = "ghost_captured_url"
    private val urlRegex = Regex("""(?:https?|ftp|ftps|thunder|flashget|qqdl)://\S+""", RegexOption.IGNORE_CASE)

    fun extract(context: Context, intent: Intent?): CapturedDownloadIntent? {
        if (intent == null) return null
        val action = intent.action
        val dataUri = runCatching { intent.data }.getOrNull()
        val isGhostScheme = dataUri?.scheme.equals("ghostdownloader", ignoreCase = true)
        val isCaptureAction = action == Intent.ACTION_VIEW ||
            action == Intent.ACTION_SEND ||
            isGhostScheme ||
            runCatching { intent.hasExtra(EXTRA_CAPTURED_URL) }.getOrDefault(false)
        if (!isCaptureAction) return null

        if (isGhostScheme && dataUri != null) {
            extractFromGhostUri(dataUri)?.let { return it }
        }

        val extractedUrl = extractUrl(context, intent) ?: return null
        val headers = linkedMapOf<String, String>()

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                @Suppress("DEPRECATION")
                val refUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_REFERRER, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_REFERRER)
                }
                refUri?.toString()?.takeIf { it.isNotBlank() }?.let { headers["Referer"] = it }
            }
            intent.getStringExtra(Intent.EXTRA_REFERRER_NAME)?.takeIf { it.isNotBlank() }?.let {
                headers.putIfAbsent("Referer", it)
            }

            val extras = intent.extras
            if (extras != null) {
                for (key in extras.keySet()) {
                    runCatching {
                        @Suppress("DEPRECATION")
                        val raw = extras.get(key)
                        val lowerKey = key.lowercase()
                        when (raw) {
                            is Bundle -> {
                                for (bKey in raw.keySet()) {
                                    @Suppress("DEPRECATION")
                                    val bVal = raw.get(bKey)?.toString()?.trim()
                                    if (!bVal.isNullOrEmpty()) headers[bKey] = bVal
                                }
                            }
                            is String -> {
                                val trimmed = raw.trim()
                                if (trimmed.isNotEmpty()) {
                                    when {
                                        lowerKey in setOf("user-agent", "user_agent", "useragent") ->
                                            headers["User-Agent"] = trimmed
                                        lowerKey in setOf("referer", "referrer", "extra_referer") ->
                                            headers["Referer"] = trimmed
                                        lowerKey in setOf("cookie", "cookies") ->
                                            headers["Cookie"] = trimmed
                                        lowerKey == "origin" ->
                                            headers["Origin"] = trimmed
                                        lowerKey == "authorization" ->
                                            headers["Authorization"] = trimmed
                                        (lowerKey == "headers" || lowerKey == "extra_headers") && trimmed.startsWith("{") -> {
                                            runCatching {
                                                val json = JSONObject(trimmed)
                                                json.keys().forEach { jk ->
                                                    val jv = json.optString(jk).trim()
                                                    if (jv.isNotEmpty()) headers[jk] = jv
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val suggestedName = runCatching {
            intent.getStringExtra("filename")
                ?: intent.getStringExtra("title")?.takeIf { it.contains('.') }
                ?: intent.getStringExtra(Intent.EXTRA_TITLE)?.takeIf { it.contains('.') }
                ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.contains('.') }
        }.getOrNull()

        return CapturedDownloadIntent(
            url = extractedUrl,
            suggestedName = suggestedName,
            headers = headers
        )
    }

    private fun extractFromGhostUri(uri: Uri): CapturedDownloadIntent? {
        val headers = linkedMapOf<String, String>()
        var url: String? = null
        var suggestedName: String? = null

        runCatching {
            val dataJson = uri.getQueryParameter("data")?.trim()
            if (!dataJson.isNullOrEmpty() && dataJson.startsWith("{")) {
                val obj = JSONObject(dataJson)
                url = obj.optString("url").trim().takeIf { it.isNotEmpty() }
                suggestedName = obj.optString("filename").trim().takeIf { it.isNotEmpty() }
                val headersObj = obj.optJSONObject("headers")
                if (headersObj != null) {
                    headersObj.keys().forEach { k ->
                        val v = headersObj.optString(k).trim()
                        if (k.isNotBlank() && v.isNotBlank()) headers[k] = v
                    }
                }
            }
        }

        if (url.isNullOrBlank()) {
            url = uri.getQueryParameter("url")?.trim()?.takeIf { it.isNotEmpty() }
        }
        if (suggestedName.isNullOrBlank()) {
            suggestedName = (uri.getQueryParameter("filename") ?: uri.getQueryParameter("title"))
                ?.trim()?.takeIf { it.isNotEmpty() }
        }
        uri.getQueryParameter("referer")?.trim()?.takeIf { it.isNotEmpty() }?.let { headers["Referer"] = it }
        uri.getQueryParameter("origin")?.trim()?.takeIf { it.isNotEmpty() }?.let { headers["Origin"] = it }
        (uri.getQueryParameter("ua") ?: uri.getQueryParameter("user_agent"))
            ?.trim()?.takeIf { it.isNotEmpty() }?.let { headers["User-Agent"] = it }
        uri.getQueryParameter("cookie")?.trim()?.takeIf { it.isNotEmpty() }?.let { headers["Cookie"] = it }
        uri.getQueryParameter("headers")?.trim()?.takeIf { it.startsWith("{") }?.let { rawHdrs ->
            runCatching {
                val obj = JSONObject(rawHdrs)
                obj.keys().forEach { k ->
                    val v = obj.optString(k).trim()
                    if (k.isNotBlank() && v.isNotBlank()) headers[k] = v
                }
            }
        }

        val cleanUrl = url ?: return null
        return CapturedDownloadIntent(
            url = cleanUrl,
            suggestedName = suggestedName,
            headers = FormatUtils.sanitizeHeaders(headers)
        )
    }

    private fun extractUrl(context: Context, intent: Intent): String? {
        runCatching {
            intent.getStringExtra(EXTRA_CAPTURED_URL)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        runCatching {
            val raw = intent.dataString?.trim()
            if (!raw.isNullOrEmpty() && !raw.startsWith("ghostdownloader:", ignoreCase = true)) {
                return raw
            }
        }
        runCatching {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() }?.let { text ->
                return urlRegex.find(text)?.value ?: text
            }
        }
        runCatching {
            @Suppress("DEPRECATION")
            val extraStream: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            extraStream?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        runCatching {
            intent.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) {
                    val item = clip.getItemAt(i)
                    item.uri?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
                    val text = item.coerceToText(context)?.toString()?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        return urlRegex.find(text)?.value ?: text
                    }
                }
            }
        }
        runCatching {
            intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.takeIf { it.isNotEmpty() }?.let { subj ->
                urlRegex.find(subj)?.value?.let { return it }
            }
        }
        return null
    }
}

class CapturePopupViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as GhostApplication
    private val configStore = app.configStore
    private val probeCoordinator = app.probeCoordinator

    val settings: StateFlow<AppSettings> = configStore.settings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        AppSettings()
    )

    private val _state = MutableStateFlow(AddDraftUiState(isOpen = true))
    val state: StateFlow<AddDraftUiState> = _state.asStateFlow()

    private var activeProbeJob: Job? = null

    fun loadCaptured(captured: CapturedDownloadIntent) {
        activeProbeJob?.cancel()
        val unpacked = tryUnpackGhostBundle(captured.url)
        val finalUrl = unpacked?.first ?: captured.url
        val safeHeaders = FormatUtils.sanitizeHeaders(
            if (unpacked != null && unpacked.second.isNotEmpty()) unpacked.second else captured.headers
        )
        val headersText = safeHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" }
        val fileName = unpacked?.third ?: captured.suggestedName.orEmpty()
        val isBatch = BatchUrlExpander.hasPattern(finalUrl) || finalUrl.lines().count { it.isNotBlank() } > 1

        viewModelScope.launch {
            val currentSettings = configStore.settings.first()
            _state.value = AddDraftUiState(
                isOpen = true,
                rawUrlInput = finalUrl,
                customHeadersText = headersText,
                fileNameInput = fileName,
                selectedCategory = DownloadCategory.classify(fileName, null),
                subworkerCount = currentSettings.subworkerCount,
                batchExpandedUrls = if (isBatch) BatchUrlExpander.expandAll(finalUrl) else emptyList()
            )
            if (!isBatch && finalUrl.isNotBlank()) {
                probe()
            }
        }
    }

    fun updateUrl(url: String) {
        activeProbeJob?.cancel()
        val unpacked = tryUnpackGhostBundle(url)
        if (unpacked != null) {
            applyUnpacked(unpacked)
            return
        }
        val isBatch = BatchUrlExpander.hasPattern(url) || url.lines().count { it.isNotBlank() } > 1
        _state.value = _state.value.copy(
            rawUrlInput = url,
            isProbing = false,
            probeError = null,
            probeResult = null,
            batchExpandedUrls = if (isBatch) BatchUrlExpander.expandAll(url) else emptyList()
        )
    }

    fun replaceFromClipboard(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            app.showToast("Clipboard is empty")
            return
        }
        activeProbeJob?.cancel()
        val unpacked = tryUnpackGhostBundle(trimmed)
        if (unpacked != null) {
            applyUnpacked(unpacked)
            return
        }
        val isBatch = BatchUrlExpander.hasPattern(trimmed) || trimmed.lines().count { it.isNotBlank() } > 1
        _state.value = _state.value.copy(
            rawUrlInput = trimmed,
            isProbing = false,
            probeError = null,
            probeResult = null,
            batchExpandedUrls = if (isBatch) BatchUrlExpander.expandAll(trimmed) else emptyList()
        )
        if (!isBatch && trimmed.lines().count { it.isNotBlank() } == 1) {
            probe()
        }
    }

    private fun applyUnpacked(unpacked: Triple<String, Map<String, String>, String?>) {
        val (cleanUrl, headerMap, suggestedName) = unpacked
        val headersText = if (headerMap.isNotEmpty()) {
            headerMap.entries.joinToString("\n") { "${it.key}: ${it.value}" }
        } else {
            _state.value.customHeadersText
        }
        val nextName = suggestedName.orEmpty().ifBlank { _state.value.fileNameInput }
        val isBatch = BatchUrlExpander.hasPattern(cleanUrl) || cleanUrl.lines().count { it.isNotBlank() } > 1
        _state.value = _state.value.copy(
            rawUrlInput = cleanUrl,
            customHeadersText = headersText,
            fileNameInput = nextName,
            selectedCategory = DownloadCategory.classify(nextName, null),
            isProbing = false,
            probeError = null,
            probeResult = null,
            batchExpandedUrls = if (isBatch) BatchUrlExpander.expandAll(cleanUrl) else emptyList()
        )
        if (!isBatch && cleanUrl.lines().count { it.isNotBlank() } == 1) {
            probe()
        }
    }

    private fun tryUnpackGhostBundle(raw: String): Triple<String, Map<String, String>, String?>? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{") || !trimmed.contains("ghost_bundle")) return null
        return runCatching {
            val obj = JSONObject(trimmed)
            val bundleUrl = obj.optString("url").trim()
            if (bundleUrl.isEmpty()) return null
            val headersObj = obj.optJSONObject("headers")
            val headersMap = buildMap {
                if (headersObj != null) {
                    headersObj.keys().forEach { key ->
                        val v = headersObj.optString(key).trim()
                        if (key.isNotBlank() && v.isNotBlank()) put(key, v)
                    }
                }
            }
            val safeHeaders = FormatUtils.sanitizeHeaders(headersMap)
            val filename = obj.optString("filename").trim().takeIf { it.isNotEmpty() }
            Triple(bundleUrl, safeHeaders, filename)
        }.getOrNull()
    }

    fun updateHeaders(raw: String) {
        _state.value = _state.value.copy(customHeadersText = raw)
    }

    fun updateFileName(name: String) {
        val cat = DownloadCategory.classify(name, _state.value.probeResult?.contentType)
        _state.value = _state.value.copy(
            fileNameInput = name,
            hasUserEditedName = true,
            selectedCategory = cat
        )
    }

    fun updateCategory(category: DownloadCategory) {
        _state.value = _state.value.copy(selectedCategory = category)
    }

    fun updateThreads(count: Int) {
        _state.value = _state.value.copy(subworkerCount = count.coerceIn(1, 64))
    }

    fun selectM3u8Stream(streamUrl: String) {
        _state.value = _state.value.copy(selectedM3u8StreamUrl = streamUrl)
    }

    fun toggleFile(fileId: String) {
        val updated = _state.value.selectableFiles.map {
            if (it.fileId == fileId) it.copy(selected = !it.selected) else it
        }
        _state.value = _state.value.copy(selectableFiles = updated)
    }

    fun selectAllFiles(select: Boolean) {
        val updated = _state.value.selectableFiles.map { it.copy(selected = select) }
        _state.value = _state.value.copy(selectableFiles = updated)
    }

    fun probe() {
        val current = _state.value
        val firstUrl = current.rawUrlInput.lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (firstUrl.isEmpty()) {
            _state.value = current.copy(probeError = "Enter or paste a valid download link")
            return
        }
        activeProbeJob?.cancel()
        activeProbeJob = viewModelScope.launch {
            _state.value = _state.value.copy(isProbing = true, probeError = null)
            val parsedHeaders = parseHeadersInput(current.customHeadersText)
            val currentSettings = configStore.settings.first()
            val res = probeCoordinator.probe(firstUrl, parsedHeaders, currentSettings)
            res.fold(
                onSuccess = { probe ->
                    val currentName = _state.value.fileNameInput
                    val currentExt = FormatUtils.extractExtension(currentName)
                    val probeExt = FormatUtils.extractExtension(probe.fileName)
                    val shouldPreferProbe = currentName.isBlank() ||
                        (!_state.value.hasUserEditedName &&
                            (currentExt.isEmpty() || FormatUtils.isLikelyNonFileExtension(currentExt)) &&
                            probeExt.isNotEmpty() && !FormatUtils.isLikelyNonFileExtension(probeExt))
                    val chosenName = if (shouldPreferProbe) probe.fileName else currentName
                    val category = DownloadCategory.classify(chosenName, probe.contentType)
                    _state.value = _state.value.copy(
                        isProbing = false,
                        probeResult = probe,
                        fileNameInput = chosenName,
                        selectedCategory = category,
                        selectedM3u8StreamUrl = probe.m3u8Streams.firstOrNull()?.url,
                        selectableFiles = probe.files,
                        probeError = null
                    )
                },
                onFailure = { err ->
                    _state.value = _state.value.copy(
                        isProbing = false,
                        probeError = err.message ?: "Preview failed — tap Start Download or Replace Link"
                    )
                }
            )
        }
    }

    fun startDownload() {
        val current = _state.value
        val parsedHeaders = parseHeadersInput(current.customHeadersText)
        app.enqueuePopupDownloadAsync(
            rawUrlInput = current.rawUrlInput,
            headers = parsedHeaders,
            fileNameInput = current.fileNameInput,
            hasUserEditedName = current.hasUserEditedName,
            selectedCategory = current.selectedCategory,
            subworkerCount = current.subworkerCount,
            existingProbe = current.probeResult,
            selectedM3u8StreamUrl = current.selectedM3u8StreamUrl,
            selectableFiles = current.selectableFiles,
            batchUrls = current.batchExpandedUrls
        )
    }

    private fun parseHeadersInput(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val parsed = buildMap {
            raw.lines().forEach { line ->
                val idx = line.indexOf(':')
                if (idx > 0) {
                    val key = line.substring(0, idx).trim()
                    val value = line.substring(idx + 1).trim()
                    if (key.isNotEmpty() && value.isNotEmpty()) put(key, value)
                }
            }
        }
        return FormatUtils.sanitizeHeaders(parsed)
    }
}

class CaptureActivity : ComponentActivity() {

    private val viewModel: CapturePopupViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        disableWindowTransition(open = true)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)

        val captured = IntentCaptureExtractor.extract(this, intent)
        if (captured == null) {
            (application as? GhostApplication)?.showToast("No downloadable link received")
            finishNoAnim()
            return
        }
        viewModel.loadCaptured(captured)

        setContent {
            val draftState by viewModel.state.collectAsStateWithLifecycle()
            val settings by viewModel.settings.collectAsStateWithLifecycle()

            BackHandler {
                finishNoAnim()
            }

            GhostDownloaderTheme(themeMode = settings.themeMode) {
                CapturePopupOverlay(
                    state = draftState,
                    onClose = { finishNoAnim() },
                    onOpenMainApp = {
                        val openMain = Intent(this@CaptureActivity, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                        }
                        runCatching { startActivity(openMain) }
                        finishNoAnim()
                    },
                    onUrlChange = viewModel::updateUrl,
                    onReplaceFromClipboard = viewModel::replaceFromClipboard,
                    onHeadersChange = viewModel::updateHeaders,
                    onFileNameChange = viewModel::updateFileName,
                    onCategoryChange = viewModel::updateCategory,
                    onThreadsChange = viewModel::updateThreads,
                    onSelectM3u8Stream = viewModel::selectM3u8Stream,
                    onToggleFile = viewModel::toggleFile,
                    onSelectAllFiles = viewModel::selectAllFiles,
                    onProbe = viewModel::probe,
                    onStartDownload = {
                        viewModel.startDownload()
                        finishNoAnim()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val captured = IntentCaptureExtractor.extract(this, intent) ?: return
        viewModel.loadCaptured(captured)
    }

    private fun finishNoAnim() {
        disableWindowTransition(open = false)
        finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun disableWindowTransition(open: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                if (open) Activity.OVERRIDE_TRANSITION_OPEN else Activity.OVERRIDE_TRANSITION_CLOSE,
                0,
                0
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}

data class ExternalDownloaderDiagnostics(
    val quettaCompatible: Boolean,
    val resolvedComponent: String,
    val filterPriority: Int,
    val hasHostWildcard: Boolean,
    val supportsHttp: Boolean,
    val supportsHttps: Boolean,
    val flaggedAsBrowser: Boolean
)

object ExternalDownloaderCheck {
    fun inspect(context: Context): ExternalDownloaderDiagnostics {
        val probeIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse("https://example.com/test.bin"), "*/*")
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
            setPackage(context.packageName)
        }
        val browserProbeIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/")).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
            setPackage(context.packageName)
        }
        @Suppress("DEPRECATION")
        val matches = context.packageManager.queryIntentActivities(
            probeIntent,
            PackageManager.GET_RESOLVED_FILTER
        )
        @Suppress("DEPRECATION")
        val browserMatches = context.packageManager.queryIntentActivities(
            browserProbeIntent,
            PackageManager.GET_RESOLVED_FILTER
        )
        val resolveInfo = matches.firstOrNull()
        val filter = resolveInfo?.filter
        val hasHttp = filter?.hasDataScheme("http") == true
        val hasHttps = filter?.hasDataScheme("https") == true
        val hasHost = (filter?.countDataAuthorities() ?: 0) > 0
        val priority = filter?.priority ?: 0
        val component = resolveInfo?.activityInfo?.name ?: "Not resolved"
        val flaggedAsBrowser = browserMatches.isNotEmpty()
        return ExternalDownloaderDiagnostics(
            quettaCompatible = hasHttp && hasHttps && hasHost && !flaggedAsBrowser,
            resolvedComponent = component.substringAfterLast('.'),
            filterPriority = priority,
            hasHostWildcard = hasHost,
            supportsHttp = hasHttp,
            supportsHttps = hasHttps,
            flaggedAsBrowser = flaggedAsBrowser
        )
    }
}
