package com.example

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.example.config.ConfigStore
import com.example.data.AppDatabase
import com.example.data.TaskRepository
import com.example.engine.DownloadEngine
import com.example.engine.DownloadForegroundService
import com.example.features.BatchUrlExpander
import com.example.features.LinkProbeCoordinator
import com.example.models.DownloadCategory
import com.example.models.FormatUtils
import com.example.models.RemoteProbeResult
import com.example.models.TaskFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

data class CapturedDownloadIntent(
    val id: Long = System.nanoTime(),
    val url: String,
    val suggestedName: String? = null,
    val headers: Map<String, String> = emptyMap()
)

class GhostApplication : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    lateinit var configStore: ConfigStore
        private set
    lateinit var repository: TaskRepository
        private set
    lateinit var engine: DownloadEngine
        private set
    lateinit var probeCoordinator: LinkProbeCoordinator
        private set

    private val _pendingCapture = MutableStateFlow<CapturedDownloadIntent?>(null)
    val pendingCapture = _pendingCapture.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        installCrashRecorder()
        createNotificationChannels()
        configStore = ConfigStore(this)
        val db = AppDatabase.getInstance(this)
        repository = TaskRepository(db.taskDao())
        engine = DownloadEngine(this, repository, configStore)
        probeCoordinator = LinkProbeCoordinator(this)
    }

    fun emitCapturedIntent(captured: CapturedDownloadIntent) {
        _pendingCapture.value = captured
    }

    fun consumeCapturedIntent(id: Long) {
        if (_pendingCapture.value?.id == id) {
            _pendingCapture.value = null
        }
    }

    fun showToast(message: String) {
        mainHandler.post {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    fun enqueuePopupDownloadAsync(
        rawUrlInput: String,
        headers: Map<String, String>,
        fileNameInput: String,
        hasUserEditedName: Boolean = false,
        selectedCategory: DownloadCategory,
        subworkerCount: Int,
        existingProbe: RemoteProbeResult?,
        selectedM3u8StreamUrl: String?,
        selectableFiles: List<TaskFile>,
        batchUrls: List<String>
    ) {
        appScope.launch {
            runCatching {
                val safeHeaders = FormatUtils.sanitizeHeaders(headers)
                val currentSettings = configStore.settings.first()
                if (!currentSettings.oobeCompleted) {
                    configStore.update { it.copy(oobeCompleted = true) }
                }

                if (batchUrls.size > 1) {
                    showToast("Queueing ${batchUrls.size} downloads...")
                    batchUrls.forEach { batchUrl ->
                        val probe = probeCoordinator.probe(batchUrl, safeHeaders, currentSettings).getOrElse {
                            buildFallbackProbe(batchUrl, safeHeaders, null, currentSettings.defaultUserAgent)
                        }
                        val cat = DownloadCategory.classify(probe.fileName, probe.contentType)
                        engine.enqueueProbeResult(probe, probe.fileName, cat, subworkerCount, startImmediately = true)
                    }
                    return@launch
                }

                if (existingProbe != null) {
                    val finalProbe = existingProbe.copy(
                        resolvedUrl = selectedM3u8StreamUrl ?: existingProbe.resolvedUrl,
                        files = selectableFiles,
                        headers = FormatUtils.sanitizeHeaders(existingProbe.headers + safeHeaders)
                    )
                    val finalName = fileNameInput.ifBlank { finalProbe.fileName }
                    val finalCat = if (hasUserEditedName) {
                        DownloadCategory.classify(finalName, finalProbe.contentType)
                    } else {
                        selectedCategory
                    }
                    engine.enqueueProbeResult(
                        probe = finalProbe,
                        customName = finalName,
                        selectedCategory = finalCat,
                        subworkerOverride = subworkerCount,
                        startImmediately = true
                    )
                    showToast("Downloading $finalName")
                } else {
                    val cleanUrl = rawUrlInput.trim()
                    if (cleanUrl.isEmpty()) return@launch
                    showToast("Starting download...")
                    val probe = probeCoordinator.probe(cleanUrl, safeHeaders, currentSettings).getOrElse {
                        buildFallbackProbe(cleanUrl, safeHeaders, fileNameInput.ifBlank { null }, currentSettings.defaultUserAgent)
                    }
                    val inputExt = FormatUtils.extractExtension(fileNameInput)
                    val probeExt = FormatUtils.extractExtension(probe.fileName)
                    val preferProbe = fileNameInput.isBlank() ||
                        (!hasUserEditedName &&
                            (inputExt.isEmpty() || FormatUtils.isLikelyNonFileExtension(inputExt)) &&
                            probeExt.isNotEmpty() && !FormatUtils.isLikelyNonFileExtension(probeExt))
                    val finalName = if (preferProbe) probe.fileName else fileNameInput
                    val cat = DownloadCategory.classify(finalName, probe.contentType)
                    engine.enqueueProbeResult(
                        probe = probe,
                        customName = finalName,
                        selectedCategory = cat,
                        subworkerOverride = subworkerCount,
                        startImmediately = true
                    )
                    showToast("Downloading $finalName")
                }
            }.onFailure { err ->
                showToast("Download failed: ${err.cause?.message ?: err.message ?: "unknown error"}")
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

    fun readLastCrashLog(): String {
        val file = File(filesDir, CRASH_LOG_FILE)
        return if (file.exists()) runCatching { file.readText() }.getOrDefault("") else ""
    }

    fun clearLastCrashLog() {
        runCatching { File(filesDir, CRASH_LOG_FILE).delete() }
    }

    private fun installCrashRecorder() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val trace = throwable.stackTraceToString().take(4000)
                File(filesDir, CRASH_LOG_FILE).writeText("Thread: ${thread.name}\n$trace")
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val activeChannel = NotificationChannel(
                DownloadForegroundService.CHANNEL_ACTIVE,
                getString(R.string.notification_channel_active_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_active_desc)
                setShowBadge(false)
            }
            val completeChannel = NotificationChannel(
                DownloadForegroundService.CHANNEL_COMPLETE,
                getString(R.string.notification_channel_complete_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.notification_channel_complete_desc)
            }
            nm.createNotificationChannel(activeChannel)
            nm.createNotificationChannel(completeChannel)
        }
    }

    companion object {
        private const val CRASH_LOG_FILE = "last_crash.txt"
    }
}
