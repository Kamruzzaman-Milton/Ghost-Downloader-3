package com.example.ui

import android.app.Application
import android.os.Bundle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.GhostApplication
import com.example.capture.ExternalDownloaderCheck
import com.example.capture.ExternalDownloaderDiagnostics
import com.example.ui.screens.SniffedMedia
import com.example.config.AppSettings
import com.example.data.DownloadTaskEntity
import com.example.engine.ChecksumAlgorithm
import com.example.engine.ChecksumCalculator
import com.example.features.BatchUrlExpander
import com.example.models.DownloadCategory
import com.example.models.FormatUtils
import com.example.models.RemoteProbeResult
import com.example.models.TaskFile
import com.example.models.TaskRuntimeMetrics
import com.example.models.TaskStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class TaskFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    PAUSED("Paused"),
    COMPLETED("Done"),
    FAILED("Failed")
}

data class AddDraftUiState(
    val isOpen: Boolean = false,
    val rawUrlInput: String = "",
    val customHeadersText: String = "",
    val isProbing: Boolean = false,
    val probeError: String? = null,
    val probeResult: RemoteProbeResult? = null,
    val fileNameInput: String = "",
    val hasUserEditedName: Boolean = false,
    val selectedCategory: DownloadCategory = DownloadCategory.OTHER,
    val subworkerCount: Int = 8,
    val selectedM3u8StreamUrl: String? = null,
    val selectableFiles: List<TaskFile> = emptyList(),
    val batchExpandedUrls: List<String> = emptyList()
)

data class ChecksumUiState(
    val isComputing: Boolean = false,
    val progress: Float = 0f,
    val algorithm: ChecksumAlgorithm = ChecksumAlgorithm.SHA256,
    val expectedHash: String = "",
    val computedHash: String = "",
    val error: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as GhostApplication
    private val configStore = app.configStore
    private val repository = app.repository
    private val engine = app.engine
    private val probeCoordinator = app.probeCoordinator

    val settings: StateFlow<AppSettings> = configStore.settings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        AppSettings()
    )

    val allTasks: StateFlow<List<DownloadTaskEntity>> = repository.tasks.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    val runtimeMetrics: StateFlow<Map<String, TaskRuntimeMetrics>> = engine.runtimeMetrics
    val totalSpeed: StateFlow<Long> = engine.totalSpeedBytesPerSec

    private val _selectedFilter = MutableStateFlow(TaskFilter.ALL)
    val selectedFilter: StateFlow<TaskFilter> = _selectedFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val filteredTasks: StateFlow<List<DownloadTaskEntity>> = combine(
        allTasks,
        selectedFilter,
        searchQuery
    ) { tasks, filter, query ->
        tasks.filter { task ->
            val matchesFilter = when (filter) {
                TaskFilter.ALL -> true
                TaskFilter.ACTIVE -> task.taskStatus == TaskStatus.RUNNING || task.taskStatus == TaskStatus.WAITING
                TaskFilter.PAUSED -> task.taskStatus == TaskStatus.PAUSED
                TaskFilter.COMPLETED -> task.taskStatus == TaskStatus.COMPLETED
                TaskFilter.FAILED -> task.taskStatus == TaskStatus.FAILED
            }
            val q = query.trim()
            val matchesQuery = q.isEmpty() ||
                task.name.contains(q, ignoreCase = true) ||
                task.url.contains(q, ignoreCase = true) ||
                task.packId.contains(q, ignoreCase = true)
            matchesFilter && matchesQuery
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _draftState = MutableStateFlow(AddDraftUiState())
    val draftState: StateFlow<AddDraftUiState> = _draftState.asStateFlow()

    private val _inspectedTaskId = MutableStateFlow<String?>(null)
    val inspectedTaskId: StateFlow<String?> = _inspectedTaskId.asStateFlow()

    private val _checksumState = MutableStateFlow(ChecksumUiState())
    val checksumState: StateFlow<ChecksumUiState> = _checksumState.asStateFlow()

    private val _diagnostics = MutableStateFlow(ExternalDownloaderCheck.inspect(application))
    val diagnostics: StateFlow<ExternalDownloaderDiagnostics> = _diagnostics.asStateFlow()

    private val _lastCrashLog = MutableStateFlow(app.readLastCrashLog())
    val lastCrashLog: StateFlow<String> = _lastCrashLog.asStateFlow()

    private val _browserUrl = MutableStateFlow("https://www.google.com")
    val browserUrl: StateFlow<String> = _browserUrl.asStateFlow()

    private val _pendingBrowserNavigateUrl = MutableStateFlow<String?>(null)
    val pendingBrowserNavigateUrl: StateFlow<String?> = _pendingBrowserNavigateUrl.asStateFlow()

    private val _sniffedMedia = MutableStateFlow<List<SniffedMedia>>(emptyList())
    val sniffedMedia: StateFlow<List<SniffedMedia>> = _sniffedMedia.asStateFlow()

    val browserWebViewState = Bundle()

    private var activeProbeJob: Job? = null

    private val _toastMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toastMessages: SharedFlow<String> = _toastMessages.asSharedFlow()

    init {
        viewModelScope.launch {
            app.pendingCapture.collect { captured ->
                if (captured != null) {
                    app.consumeCapturedIntent(captured.id)
                    handleCapturedFromBrowser(
                        url = captured.url,
                        headersMap = captured.headers,
                        suggestedName = captured.suggestedName
                    )
                }
            }
        }
    }

    private fun handleCapturedFromBrowser(
        url: String,
        headersMap: Map<String, String>,
        suggestedName: String?
    ) {
        viewModelScope.launch {
            runCatching {
                val safeHeaders = FormatUtils.sanitizeHeaders(headersMap)
                val currentSettings = configStore.settings.first()
                if (!currentSettings.oobeCompleted) {
                    configStore.update { it.copy(oobeCompleted = true) }
                }
                val isBatch = BatchUrlExpander.hasPattern(url) || url.lines().count { it.isNotBlank() } > 1
                if (currentSettings.autoStartBrowserDownloads && !isBatch) {
                    _toastMessages.tryEmit("Starting download...")
                    val probe = probeCoordinator.probe(url, safeHeaders, currentSettings).getOrElse {
                        buildFallbackProbe(url, safeHeaders, suggestedName, currentSettings.defaultUserAgent)
                    }
                    if (probe.m3u8Streams.size > 1 || probe.files.size > 1) {
                        val chosenName = suggestedName?.takeIf { it.isNotBlank() } ?: probe.fileName
                        _draftState.value = AddDraftUiState(
                            isOpen = true,
                            rawUrlInput = url,
                            customHeadersText = safeHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" },
                            probeResult = probe,
                            fileNameInput = chosenName,
                            selectedCategory = DownloadCategory.classify(chosenName, probe.contentType),
                            subworkerCount = currentSettings.subworkerCount,
                            selectedM3u8StreamUrl = probe.m3u8Streams.firstOrNull()?.url,
                            selectableFiles = probe.files
                        )
                    } else {
                        val finalName = suggestedName?.takeIf { it.isNotBlank() } ?: probe.fileName
                        val category = DownloadCategory.classify(finalName, probe.contentType)
                        engine.enqueueProbeResult(
                            probe = probe,
                            customName = finalName,
                            selectedCategory = category,
                            subworkerOverride = currentSettings.subworkerCount,
                            startImmediately = true
                        )
                        _toastMessages.tryEmit("Downloading $finalName")
                    }
                } else {
                    openDraftWithUrl(
                        url = url,
                        headersMap = safeHeaders,
                        suggestedName = suggestedName,
                        autoProbe = true
                    )
                }
            }.onFailure { err ->
                val reason = err.cause?.message ?: err.message ?: err.javaClass.simpleName
                _toastMessages.tryEmit("Download failed to start: $reason")
            }
        }
    }

    private fun buildFallbackProbe(
        url: String,
        headersMap: Map<String, String>,
        suggestedName: String?,
        defaultUa: String
    ): RemoteProbeResult {
        val rawSegment = url.substringAfterLast('/').substringBefore('?').substringBefore('#')
        val fallbackName = FormatUtils.sanitizeFileName(
            suggestedName?.takeIf { it.isNotBlank() }
                ?: rawSegment.takeIf { it.isNotBlank() }
                ?: "download_${System.currentTimeMillis()}.bin"
        )
        val merged = FormatUtils.sanitizeHeaders(
            buildMap {
                put("User-Agent", defaultUa)
                putAll(headersMap)
            }
        )
        return RemoteProbeResult(
            packId = "http",
            packLabel = "HTTP",
            originalUrl = url,
            resolvedUrl = url,
            fileName = fallbackName,
            fileSize = -1L,
            supportsRange = false,
            headers = merged
        )
    }

    fun refreshDiagnostics() {
        _diagnostics.value = ExternalDownloaderCheck.inspect(app)
        _lastCrashLog.value = app.readLastCrashLog()
    }

    fun clearLastCrashLog() {
        app.clearLastCrashLog()
        _lastCrashLog.value = ""
    }

    fun updateBrowserUrl(url: String) {
        _browserUrl.value = url
    }

    fun openUrlInBrowser(url: String) {
        _pendingBrowserNavigateUrl.value = url
    }

    fun consumePendingBrowserNavigate() {
        _pendingBrowserNavigateUrl.value = null
    }

    fun recordSniffedMedia(item: SniffedMedia) {
        val current = _sniffedMedia.value
        val existingIdx = current.indexOfFirst { it.url == item.url }
        _sniffedMedia.value = if (existingIdx >= 0) {
            current.toMutableList().apply { set(existingIdx, item) }
        } else {
            (listOf(item) + current).take(40)
        }
    }

    fun clearSniffedMedia() {
        _sniffedMedia.value = emptyList()
    }

    fun downloadFromBrowser(
        url: String,
        suggestedName: String?,
        headers: Map<String, String>,
        autoStart: Boolean
    ) {
        if (autoStart) {
            handleCapturedFromBrowser(url = url, headersMap = headers, suggestedName = suggestedName)
        } else {
            openDraftWithUrl(
                url = url,
                headersMap = headers,
                suggestedName = suggestedName,
                autoProbe = true
            )
        }
    }

    fun setFilter(filter: TaskFilter) {
        _selectedFilter.value = filter
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun openEmptyDraft() {
        _draftState.value = AddDraftUiState(
            isOpen = true,
            subworkerCount = settings.value.subworkerCount
        )
    }

    fun openDraftWithUrl(
        url: String,
        headersMap: Map<String, String> = emptyMap(),
        suggestedName: String? = null,
        autoProbe: Boolean = true
    ) {
        activeProbeJob?.cancel()
        val headersText = headersMap.entries.joinToString("\n") { "${it.key}: ${it.value}" }
        _draftState.value = AddDraftUiState(
            isOpen = true,
            rawUrlInput = url,
            customHeadersText = headersText,
            fileNameInput = suggestedName.orEmpty(),
            subworkerCount = settings.value.subworkerCount,
            batchExpandedUrls = if (BatchUrlExpander.hasPattern(url) || url.lines().count { it.isNotBlank() } > 1) {
                BatchUrlExpander.expandAll(url)
            } else emptyList()
        )
        if (autoProbe && !BatchUrlExpander.hasPattern(url) && url.lines().count { it.isNotBlank() } == 1) {
            probeDraftUrl()
        }
    }

    fun closeDraft() {
        activeProbeJob?.cancel()
        _draftState.value = AddDraftUiState(isOpen = false)
    }

    fun updateDraftInput(url: String) {
        activeProbeJob?.cancel()
        val unpacked = tryUnpackGhostBundle(url)
        if (unpacked != null) {
            applyUnpackedBundle(unpacked)
            return
        }
        val isMulti = BatchUrlExpander.hasPattern(url) || url.lines().count { it.isNotBlank() } > 1
        _draftState.value = _draftState.value.copy(
            rawUrlInput = url,
            isProbing = false,
            probeError = null,
            probeResult = null,
            batchExpandedUrls = if (isMulti) BatchUrlExpander.expandAll(url) else emptyList()
        )
    }

    fun replaceDraftFromClipboard(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        activeProbeJob?.cancel()
        val unpacked = tryUnpackGhostBundle(trimmed)
        if (unpacked != null) {
            applyUnpackedBundle(unpacked)
            return
        }
        val isMulti = BatchUrlExpander.hasPattern(trimmed) || trimmed.lines().count { it.isNotBlank() } > 1
        _draftState.value = _draftState.value.copy(
            rawUrlInput = trimmed,
            isProbing = false,
            probeError = null,
            probeResult = null,
            batchExpandedUrls = if (isMulti) BatchUrlExpander.expandAll(trimmed) else emptyList()
        )
        if (!isMulti && trimmed.lines().count { it.isNotBlank() } == 1) {
            probeDraftUrl()
        }
    }

    private fun applyUnpackedBundle(unpacked: Triple<String, String, String?>) {
        val (cleanUrl, headersText, suggestedName) = unpacked
        val isMulti = BatchUrlExpander.hasPattern(cleanUrl) || cleanUrl.lines().count { it.isNotBlank() } > 1
        _draftState.value = _draftState.value.copy(
            rawUrlInput = cleanUrl,
            customHeadersText = headersText.ifBlank { _draftState.value.customHeadersText },
            fileNameInput = suggestedName.orEmpty().ifBlank { _draftState.value.fileNameInput },
            isProbing = false,
            probeError = null,
            probeResult = null,
            batchExpandedUrls = if (isMulti) BatchUrlExpander.expandAll(cleanUrl) else emptyList()
        )
        if (!isMulti && cleanUrl.lines().count { it.isNotBlank() } == 1) {
            probeDraftUrl()
        }
    }

    private fun tryUnpackGhostBundle(raw: String): Triple<String, String, String?>? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{") || !trimmed.contains("ghost_bundle")) return null
        return runCatching {
            val obj = org.json.JSONObject(trimmed)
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
            val headersText = safeHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" }
            val filename = obj.optString("filename").trim().takeIf { it.isNotEmpty() }
            Triple(bundleUrl, headersText, filename)
        }.getOrNull()
    }

    fun updateDraftHeaders(raw: String) {
        _draftState.value = _draftState.value.copy(customHeadersText = raw)
    }

    fun updateDraftFileName(name: String) {
        val cat = DownloadCategory.classify(name, _draftState.value.probeResult?.contentType)
        _draftState.value = _draftState.value.copy(
            fileNameInput = name,
            hasUserEditedName = true,
            selectedCategory = cat
        )
    }

    fun updateDraftCategory(category: DownloadCategory) {
        _draftState.value = _draftState.value.copy(selectedCategory = category)
    }

    fun updateDraftThreads(count: Int) {
        _draftState.value = _draftState.value.copy(subworkerCount = count.coerceIn(1, 64))
    }

    fun selectM3u8Stream(streamUrl: String) {
        _draftState.value = _draftState.value.copy(selectedM3u8StreamUrl = streamUrl)
    }

    fun toggleDraftFileSelection(fileId: String) {
        val updated = _draftState.value.selectableFiles.map {
            if (it.fileId == fileId) it.copy(selected = !it.selected) else it
        }
        _draftState.value = _draftState.value.copy(selectableFiles = updated)
    }

    fun selectAllDraftFiles(select: Boolean) {
        val updated = _draftState.value.selectableFiles.map { it.copy(selected = select) }
        _draftState.value = _draftState.value.copy(selectableFiles = updated)
    }

    fun probeDraftUrl() {
        val state = _draftState.value
        val firstUrl = state.rawUrlInput.lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (firstUrl.isEmpty()) {
            _draftState.value = state.copy(probeError = "Enter a valid download link")
            return
        }
        activeProbeJob?.cancel()
        activeProbeJob = viewModelScope.launch {
            _draftState.value = _draftState.value.copy(isProbing = true, probeError = null)
            val parsedHeaders = parseHeadersInput(state.customHeadersText)
            val res = probeCoordinator.probe(firstUrl, parsedHeaders, settings.value)
            res.fold(
                onSuccess = { probe ->
                    val currentName = _draftState.value.fileNameInput
                    val currentExt = FormatUtils.extractExtension(currentName)
                    val probeExt = FormatUtils.extractExtension(probe.fileName)
                    val shouldPreferProbe = currentName.isBlank() ||
                        (!_draftState.value.hasUserEditedName &&
                            (currentExt.isEmpty() || FormatUtils.isLikelyNonFileExtension(currentExt)) &&
                            probeExt.isNotEmpty() && !FormatUtils.isLikelyNonFileExtension(probeExt))
                    val chosenName = if (shouldPreferProbe) probe.fileName else currentName
                    val category = DownloadCategory.classify(chosenName, probe.contentType)
                    _draftState.value = _draftState.value.copy(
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
                    _draftState.value = _draftState.value.copy(
                        isProbing = false,
                        probeError = err.message ?: "Failed to parse link"
                    )
                }
            )
        }
    }

    fun startDraftDownload() {
        val state = _draftState.value
        val headers = parseHeadersInput(state.customHeadersText)
        viewModelScope.launch {
            val batchUrls = state.batchExpandedUrls
            if (batchUrls.size > 1) {
                closeDraft()
                batchUrls.forEach { url ->
                    val probeRes = probeCoordinator.probe(url, headers, settings.value)
                    val probe = probeRes.getOrElse {
                        val fallbackName = FormatUtils.sanitizeFileName(url.substringAfterLast('/').substringBefore('?'))
                        RemoteProbeResult(
                            packId = "http",
                            packLabel = "HTTP",
                            originalUrl = url,
                            resolvedUrl = url,
                            fileName = fallbackName,
                            fileSize = -1L,
                            supportsRange = false,
                            headers = headers
                        )
                    }
                    val cat = DownloadCategory.classify(probe.fileName, probe.contentType)
                    engine.enqueueProbeResult(probe, probe.fileName, cat, state.subworkerCount)
                }
                return@launch
            }

            val existingProbe = state.probeResult
            if (existingProbe != null) {
                val finalProbe = existingProbe.copy(
                    resolvedUrl = state.selectedM3u8StreamUrl ?: existingProbe.resolvedUrl,
                    files = state.selectableFiles,
                    headers = existingProbe.headers + headers
                )
                engine.enqueueProbeResult(
                    probe = finalProbe,
                    customName = state.fileNameInput.ifBlank { finalProbe.fileName },
                    selectedCategory = state.selectedCategory,
                    subworkerOverride = state.subworkerCount
                )
                closeDraft()
            } else {
                val url = state.rawUrlInput.trim()
                if (url.isEmpty()) return@launch
                closeDraft()
                val currentSettings = settings.value
                val probe = probeCoordinator.probe(url, headers, currentSettings).getOrElse {
                    buildFallbackProbe(url, headers, state.fileNameInput, currentSettings.defaultUserAgent)
                }
                val finalName = state.fileNameInput.ifBlank { probe.fileName }
                val cat = DownloadCategory.classify(finalName, probe.contentType)
                engine.enqueueProbeResult(probe, finalName, cat, state.subworkerCount)
            }
        }
    }

    fun openTaskDetail(taskId: String) {
        _inspectedTaskId.value = taskId
        val task = allTasks.value.firstOrNull { it.taskId == taskId }
        _checksumState.value = ChecksumUiState(
            algorithm = runCatching {
                ChecksumAlgorithm.valueOf(task?.checksumType?.ifBlank { ChecksumAlgorithm.SHA256.name } ?: ChecksumAlgorithm.SHA256.name)
            }.getOrDefault(ChecksumAlgorithm.SHA256),
            expectedHash = task?.checksumExpected.orEmpty(),
            computedHash = task?.checksumActual.orEmpty()
        )
    }

    fun closeTaskDetail() {
        _inspectedTaskId.value = null
    }

    fun updateChecksumAlgorithm(algo: ChecksumAlgorithm) {
        _checksumState.value = _checksumState.value.copy(algorithm = algo, error = null)
    }

    fun updateExpectedChecksum(hash: String) {
        _checksumState.value = _checksumState.value.copy(expectedHash = hash.trim())
    }

    fun computeTaskChecksum(task: DownloadTaskEntity) {
        val state = _checksumState.value
        viewModelScope.launch {
            _checksumState.value = state.copy(isComputing = true, progress = 0f, error = null)
            val result = ChecksumCalculator.compute(
                context = app,
                localPath = task.localPath,
                publicUri = task.publicUri,
                algorithm = state.algorithm,
                onProgress = { pct ->
                    _checksumState.value = _checksumState.value.copy(progress = pct)
                }
            )
            result.fold(
                onSuccess = { hash ->
                    repository.updateChecksum(task.taskId, state.algorithm.name, state.expectedHash, hash)
                    _checksumState.value = _checksumState.value.copy(
                        isComputing = false,
                        progress = 1f,
                        computedHash = hash
                    )
                },
                onFailure = { err ->
                    _checksumState.value = _checksumState.value.copy(
                        isComputing = false,
                        error = err.message ?: "Checksum failed"
                    )
                }
            )
        }
    }

    fun pauseTask(taskId: String) = engine.pauseTask(taskId)
    fun resumeTask(taskId: String) = engine.startOrResumeTask(taskId)
    fun stopLiveRecording(taskId: String) = engine.stopAndSaveLiveRecording(taskId)
    fun pauseAll() = engine.pauseAll()
    fun resumeAll() = engine.resumeAll()
    fun relinkTask(taskId: String, newUrl: String, headersText: String) {
        engine.relinkTask(taskId, newUrl, parseHeadersInput(headersText))
    }
    fun deleteTask(taskId: String, deleteFiles: Boolean) {
        if (_inspectedTaskId.value == taskId) _inspectedTaskId.value = null
        engine.deleteTask(taskId, deleteFiles)
    }
    fun clearCompleted() = engine.clearCompleted()

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch { configStore.update(transform) }
    }

    fun completeOobe(threads: Int, maxTasks: Int, categorySort: Boolean) {
        viewModelScope.launch {
            configStore.update {
                it.copy(
                    subworkerCount = threads.coerceIn(1, 64),
                    maxTaskNum = maxTasks.coerceIn(1, 10),
                    categoryAutoSort = categorySort,
                    oobeCompleted = true
                )
            }
        }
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
