package com.example.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.example.config.AppSettings
import com.example.config.ConfigStore
import com.example.data.DownloadTaskEntity
import com.example.data.TaskRepository
import com.example.features.HttpClientFactory
import com.example.features.M3u8ManifestParser
import com.example.features.M3u8Segment
import com.example.models.ChunkBlock
import com.example.models.DownloadCategory
import com.example.models.FormatUtils
import com.example.models.HeaderJsonCodec
import com.example.models.RemoteProbeResult
import com.example.models.TaskFile
import com.example.models.TaskRuntimeMetrics
import com.example.models.TaskStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface EngineEvent {
    data class TaskCompleted(val taskName: String, val taskId: String) : EngineEvent
    data class TaskFailed(val taskName: String, val message: String) : EngineEvent
}

private data class TaskExecutionResult(
    val totalBytes: Long,
    val publicUri: String,
    val finalPath: String,
    val totalElapsedMs: Long,
    val avgSpeedBytesPerSec: Long
)

class DownloadEngine(
    private val context: Context,
    private val repository: TaskRepository,
    private val configStore: ConfigStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scheduleMutex = Mutex()
    private val limiter = GlobalBandwidthLimiter()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeTaskCalls = ConcurrentHashMap<String, CopyOnWriteArrayList<Call>>()
    private val taskCancelFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val taskLifecycleMutexes = ConcurrentHashMap<String, Mutex>()
    private val liveStopFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val taskSpeedMeters = ConcurrentHashMap<String, SpeedMeter>()

    private val _runtimeMetrics = MutableStateFlow<Map<String, TaskRuntimeMetrics>>(emptyMap())
    val runtimeMetrics: StateFlow<Map<String, TaskRuntimeMetrics>> = _runtimeMetrics.asStateFlow()

    private val _totalSpeedBytesPerSec = MutableStateFlow(0L)
    val totalSpeedBytesPerSec: StateFlow<Long> = _totalSpeedBytesPerSec.asStateFlow()

    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<EngineEvent> = _events.asSharedFlow()

    @Volatile
    private var currentSettings: AppSettings = AppSettings()

    init {
        scope.launch {
            configStore.settings.collect { settings ->
                currentSettings = settings
                limiter.enabled = settings.isSpeedLimitEnabled
                limiter.bytesPerSecond = settings.speedLimitationBytes
                scheduleNextWaiting()
            }
        }
        // Recover any tasks that were RUNNING when the process was killed
        scope.launch {
            val staleRunning = repository.getRunningTasks()
            staleRunning.forEach { task ->
                repository.updateStatus(task.taskId, TaskStatus.PAUSED, null)
            }
        }
    }

    private fun lifecycleMutexFor(taskId: String): Mutex {
        return taskLifecycleMutexes.getOrPut(taskId) { Mutex() }
    }

    suspend fun enqueueProbeResult(
        probe: RemoteProbeResult,
        customName: String,
        selectedCategory: DownloadCategory,
        subworkerOverride: Int,
        startImmediately: Boolean = true
    ): String {
        val taskId = "tsk_${UUID.randomUUID().toString().take(8)}"
        val sanitizedName = FormatUtils.sanitizeFileName(customName.ifBlank { probe.fileName })
        val stagingDir = FileExportHelper.taskStagingDir(context, taskId)
        val localFile = File(stagingDir, sanitizedName)
        val fallbackArr = JSONArray().apply { probe.fallbackUrls.forEach { put(it) } }

        val entity = DownloadTaskEntity(
            taskId = taskId,
            name = sanitizedName,
            url = probe.originalUrl,
            resolvedUrl = probe.resolvedUrl,
            packId = probe.packId,
            status = if (startImmediately) TaskStatus.WAITING.name else TaskStatus.PAUSED.name,
            createdAt = System.currentTimeMillis(),
            localPath = localFile.absolutePath,
            fileSize = probe.fileSize,
            downloadedBytes = 0L,
            category = selectedCategory.label,
            supportsRange = probe.supportsRange,
            subworkerCount = subworkerOverride.coerceIn(1, 64),
            headersJson = HeaderJsonCodec.encode(FormatUtils.sanitizeHeaders(probe.headers)),
            filesJson = TaskFile.encodeList(probe.files),
            fallbackUrlsJson = fallbackArr.toString(),
            badgeNote = probe.badgeNote,
            isM3u8Live = probe.isM3u8Live
        )
        repository.saveTask(entity)
        if (startImmediately) {
            scheduleNextWaiting()
        }
        return taskId
    }

    fun startOrResumeTask(taskId: String) {
        scope.launch {
            lifecycleMutexFor(taskId).withLock {
                val task = repository.getTask(taskId) ?: return@withLock
                if (task.taskStatus == TaskStatus.COMPLETED) return@withLock
                if (activeJobs.containsKey(taskId)) return@withLock
                taskCancelFlags[taskId]?.set(false)
                repository.updateStatus(taskId, TaskStatus.WAITING, null)
            }
            scheduleNextWaiting()
        }
    }

    fun pauseTask(taskId: String) {
        scope.launch {
            lifecycleMutexFor(taskId).withLock {
                abortActiveTaskJob(taskId)
                val task = repository.getTask(taskId)
                if (task != null && task.taskStatus != TaskStatus.COMPLETED) {
                    repository.updateStatus(taskId, TaskStatus.PAUSED, null)
                }
                refreshTotalSpeed()
            }
            scheduleNextWaiting()
        }
    }

    fun stopAndSaveLiveRecording(taskId: String) {
        liveStopFlags[taskId]?.set(true)
    }

    fun pauseAll() {
        scope.launch {
            val activeIds = activeJobs.keys.toList()
            activeIds.forEach { id ->
                lifecycleMutexFor(id).withLock {
                    abortActiveTaskJob(id)
                    val task = repository.getTask(id)
                    if (task != null && task.taskStatus != TaskStatus.COMPLETED) {
                        repository.updateStatus(id, TaskStatus.PAUSED, null)
                    }
                }
            }
            repository.getWaitingTasks().forEach { task ->
                repository.updateStatus(task.taskId, TaskStatus.PAUSED, null)
            }
            refreshTotalSpeed()
            updateForegroundServiceState()
        }
    }

    fun resumeAll() {
        scope.launch {
            val tasks = repository.tasks.first()
            tasks.filter { it.taskStatus == TaskStatus.PAUSED || it.taskStatus == TaskStatus.FAILED }
                .forEach { task ->
                    lifecycleMutexFor(task.taskId).withLock {
                        if (!activeJobs.containsKey(task.taskId)) {
                            taskCancelFlags[task.taskId]?.set(false)
                            repository.updateStatus(task.taskId, TaskStatus.WAITING, null)
                        }
                    }
                }
            scheduleNextWaiting()
        }
    }

    fun relinkTask(taskId: String, newUrl: String, headers: Map<String, String>) {
        scope.launch {
            val cleanUrl = newUrl.trim()
            if (cleanUrl.isEmpty()) return@launch
            lifecycleMutexFor(taskId).withLock {
                abortActiveTaskJob(taskId)
                repository.relinkTask(taskId, cleanUrl, HeaderJsonCodec.encode(headers))
                taskCancelFlags[taskId]?.set(false)
                repository.updateStatus(taskId, TaskStatus.WAITING, null)
            }
            scheduleNextWaiting()
        }
    }

    fun deleteTask(taskId: String, deleteLocalFiles: Boolean) {
        scope.launch {
            lifecycleMutexFor(taskId).withLock {
                abortActiveTaskJob(taskId)
                val task = repository.getTask(taskId)
                if (deleteLocalFiles) {
                    if (task != null) {
                        runCatching { FileExportHelper.taskStagingDir(context, taskId).deleteRecursively() }
                        if (task.publicUri.isNotBlank() && task.publicUri.startsWith("content://")) {
                            runCatching { context.contentResolver.delete(Uri.parse(task.publicUri), null, null) }
                        }
                    }
                } else {
                    runCatching { FileExportHelper.taskStagingDir(context, taskId).deleteRecursively() }
                }
                repository.deleteTask(taskId)
                taskLifecycleMutexes.remove(taskId)
                taskCancelFlags.remove(taskId)
                refreshTotalSpeed()
            }
            scheduleNextWaiting()
        }
    }

    fun clearCompleted() {
        scope.launch {
            repository.clearCompleted()
        }
    }

    private suspend fun abortActiveTaskJob(taskId: String) {
        taskCancelFlags[taskId]?.set(true)
        activeTaskCalls.remove(taskId)?.forEach { call ->
            runCatching { call.cancel() }
        }
        val job = activeJobs.remove(taskId)
        if (job != null) {
            job.cancel()
            withTimeoutOrNull(2000L) { job.join() }
        }
        liveStopFlags.remove(taskId)
        taskSpeedMeters.remove(taskId)
        updateMetric(taskId, null)
    }

    suspend fun scheduleNextWaiting() {
        scheduleMutex.withLock {
            val maxConcurrent = currentSettings.maxTaskNum.coerceIn(1, 10)
            val waiting = repository.getWaitingTasks()
            for (task in waiting) {
                if (activeJobs.size >= maxConcurrent) break
                if (!activeJobs.containsKey(task.taskId)) {
                    launchTaskWorker(task)
                }
            }
            updateForegroundServiceState()
        }
    }

    private fun launchTaskWorker(task: DownloadTaskEntity) {
        val meter = SpeedMeter()
        val cancelFlag = AtomicBoolean(false)
        taskCancelFlags[task.taskId] = cancelFlag
        taskSpeedMeters[task.taskId] = meter

        val job = scope.launch {
            val sessionStartMs = System.currentTimeMillis()
            val baseElapsedMs = task.elapsedActiveMs.coerceAtLeast(0L)
            try {
                repository.updateStatus(task.taskId, TaskStatus.RUNNING, null)

                val result = when {
                    task.resolvedUrl.startsWith("content://") || task.resolvedUrl.startsWith("file://") -> {
                        executeLocalUriCopy(task, meter, cancelFlag, sessionStartMs, baseElapsedMs)
                    }
                    task.packId == "m3u8" -> {
                        executeM3u8Download(task, meter, cancelFlag, sessionStartMs, baseElapsedMs)
                    }
                    TaskFile.decodeList(task.filesJson).any { it.selected } -> {
                        executeMultiFileDownload(task, meter, cancelFlag, sessionStartMs, baseElapsedMs)
                    }
                    else -> {
                        executeSingleHttpDownload(task, meter, cancelFlag, sessionStartMs, baseElapsedMs)
                    }
                }

                repository.markCompleted(
                    taskId = task.taskId,
                    downloaded = result.totalBytes,
                    fileSize = result.totalBytes,
                    publicUri = result.publicUri,
                    localPath = result.finalPath,
                    elapsedActiveMs = result.totalElapsedMs,
                    avgSpeedBytesPerSec = result.avgSpeedBytesPerSec
                )
                _events.tryEmit(EngineEvent.TaskCompleted(task.name, task.taskId))
            } catch (_: CancellationException) {
                // Paused or deleted cleanly; sidecar/progress already saved in NonCancellable finally
            } catch (e: Throwable) {
                if (!cancelFlag.get()) {
                    val msg = e.message?.takeIf { it.isNotBlank() } ?: "Download failed"
                    repository.updateStatus(task.taskId, TaskStatus.FAILED, msg)
                    _events.tryEmit(EngineEvent.TaskFailed(task.name, msg))
                }
            } finally {
                withContext(NonCancellable) {
                    activeTaskCalls.remove(task.taskId)?.forEach { call -> runCatching { call.cancel() } }
                    activeJobs.remove(task.taskId)
                    liveStopFlags.remove(task.taskId)
                    taskSpeedMeters.remove(task.taskId)
                    updateMetric(task.taskId, null)
                    refreshTotalSpeed()
                }
                scheduleNextWaiting()
            }
        }
        activeJobs[task.taskId] = job
    }

    private suspend fun <T> executeCancellableCall(
        taskId: String,
        cancelFlag: AtomicBoolean,
        client: OkHttpClient,
        request: Request,
        block: (Response) -> T
    ): T {
        if (cancelFlag.get()) throw CancellationException("Task cancelled")
        currentCoroutineContext().ensureActive()

        val call = client.newCall(request)
        val callList = activeTaskCalls.getOrPut(taskId) { CopyOnWriteArrayList() }
        callList.add(call)
        return try {
            suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation { call.cancel() }
                if (cancelFlag.get()) {
                    call.cancel()
                    if (cont.isActive) cont.resumeWithException(CancellationException("Task cancelled"))
                    return@suspendCancellableCoroutine
                }
                try {
                    call.execute().use { resp ->
                        val res = block(resp)
                        if (cont.isActive) cont.resume(res)
                    }
                } catch (t: Throwable) {
                    if (cancelFlag.get() || call.isCanceled()) {
                        if (cont.isActive) cont.resumeWithException(CancellationException("Task cancelled"))
                    } else if (cont.isActive) {
                        cont.resumeWithException(t)
                    }
                }
            }
        } finally {
            callList.remove(call)
        }
    }

    private fun computeCompletionMetrics(
        totalBytes: Long,
        sessionStartMs: Long,
        baseElapsedMs: Long
    ): Pair<Long, Long> {
        val totalElapsedMs = (baseElapsedMs + (System.currentTimeMillis() - sessionStartMs)).coerceAtLeast(100L)
        val avgSpeed = if (totalBytes > 0L) (totalBytes * 1000L) / totalElapsedMs else 0L
        return totalElapsedMs to avgSpeed
    }

    private suspend fun executeLocalUriCopy(
        task: DownloadTaskEntity,
        meter: SpeedMeter,
        cancelFlag: AtomicBoolean,
        sessionStartMs: Long,
        baseElapsedMs: Long
    ): TaskExecutionResult {
        val stagingFile = File(task.localPath).apply { parentFile?.mkdirs() }
        val uri = Uri.parse(task.resolvedUrl)
        var totalCopied = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(stagingFile).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (cancelFlag.get() || !currentCoroutineContext().isActive) {
                        throw CancellationException("Cancelled")
                    }
                    val read = input.read(buf)
                    if (read <= 0) break
                    limiter.acquire(read)
                    out.write(buf, 0, read)
                    totalCopied += read
                    meter.recordBytes(read.toLong())
                }
            }
        } ?: error("Unable to read source URI")

        val exportSubfolder = buildExportSubfolder(task)
        val (pubUri, finalPath) = FileExportHelper.exportToPublicDownloads(
            context, stagingFile, task.name, exportSubfolder, currentSettings.nameConflictPolicy
        )
        val (totalElapsed, avgSpeed) = computeCompletionMetrics(totalCopied, sessionStartMs, baseElapsedMs)
        return TaskExecutionResult(totalCopied, pubUri, finalPath, totalElapsed, avgSpeed)
    }

    private suspend fun executeSingleHttpDownload(
        task: DownloadTaskEntity,
        meter: SpeedMeter,
        cancelFlag: AtomicBoolean,
        sessionStartMs: Long,
        baseElapsedMs: Long
    ): TaskExecutionResult {
        val settings = currentSettings
        val standardClient = HttpClientFactory.buildClient(settings, multiTcpHttp11 = false)
        val multiTcpClient = if (settings.autoSpeedUp && task.subworkerCount > 1) {
            HttpClientFactory.buildClient(settings, multiTcpHttp11 = true)
        } else {
            standardClient
        }
        val headers = HeaderJsonCodec.decode(task.headersJson)
        val stagingFile = File(task.localPath).apply { parentFile?.mkdirs() }
        val sidecarFile = File("${task.localPath}.ghd")

        val fallbackList = buildList {
            add(task.resolvedUrl)
            runCatching {
                val arr = JSONArray(task.fallbackUrlsJson)
                for (i in 0 until arr.length()) add(arr.getString(i))
            }
        }.distinct()

        var lastError: Throwable? = null
        for (attemptUrl in fallbackList) {
            try {
                // Pre-resolve any HTTP redirect once so 32 workers connect straight to CDN edge
                val directTargetUrl = resolveFinalUrlOnce(
                    taskId = task.taskId,
                    cancelFlag = cancelFlag,
                    url = attemptUrl,
                    headers = headers,
                    client = standardClient
                )

                if (task.supportsRange && task.fileSize > 0L && task.subworkerCount > 1) {
                    try {
                        executeChunkedHttp(
                            task = task,
                            url = directTargetUrl,
                            headers = headers,
                            client = multiTcpClient,
                            stagingFile = stagingFile,
                            sidecarFile = sidecarFile,
                            meter = meter,
                            cancelFlag = cancelFlag,
                            sessionStartMs = sessionStartMs,
                            baseElapsedMs = baseElapsedMs
                        )
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: RangeNotHonoredException) {
                        val existingChunks = loadOrCreateChunks(sidecarFile, task.chunksJson, stagingFile, task.fileSize, task.subworkerCount)
                        val savedBytes = existingChunks.sumOf { it.downloadedBytes }
                        if (savedBytes == 0L) {
                            sidecarFile.delete()
                            executeSingleStreamHttp(
                                task = task,
                                url = directTargetUrl,
                                headers = headers,
                                client = standardClient,
                                stagingFile = stagingFile,
                                meter = meter,
                                cancelFlag = cancelFlag,
                                sessionStartMs = sessionStartMs,
                                baseElapsedMs = baseElapsedMs
                            )
                        } else {
                            error("Server rejected range resume — use Relink URL to preserve progress")
                        }
                    } catch (httpErr: HttpStatusException) {
                        val existingChunks = loadOrCreateChunks(sidecarFile, task.chunksJson, stagingFile, task.fileSize, task.subworkerCount)
                        val savedBytes = existingChunks.sumOf { it.downloadedBytes }
                        if (savedBytes == 0L && httpErr.code in setOf(403, 416, 429, 503)) {
                            sidecarFile.delete()
                            executeSingleStreamHttp(
                                task = task,
                                url = directTargetUrl,
                                headers = headers,
                                client = standardClient,
                                stagingFile = stagingFile,
                                meter = meter,
                                cancelFlag = cancelFlag,
                                sessionStartMs = sessionStartMs,
                                baseElapsedMs = baseElapsedMs
                            )
                        } else {
                            throw httpErr
                        }
                    }
                } else {
                    executeSingleStreamHttp(
                        task = task,
                        url = directTargetUrl,
                        headers = headers,
                        client = standardClient,
                        stagingFile = stagingFile,
                        meter = meter,
                        cancelFlag = cancelFlag,
                        sessionStartMs = sessionStartMs,
                        baseElapsedMs = baseElapsedMs
                    )
                }

                sidecarFile.delete()
                val actualSize = stagingFile.length()
                val (pubUri, finalPath) = FileExportHelper.exportToPublicDownloads(
                    context = context,
                    sourceFile = stagingFile,
                    fileName = task.name,
                    subfolderPath = buildExportSubfolder(task),
                    conflictPolicy = settings.nameConflictPolicy
                )
                val (totalElapsed, avgSpeed) = computeCompletionMetrics(actualSize, sessionStartMs, baseElapsedMs)
                return TaskExecutionResult(actualSize, pubUri, finalPath, totalElapsed, avgSpeed)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw lastError ?: IllegalStateException("Download failed")
    }

    private suspend fun resolveFinalUrlOnce(
        taskId: String,
        cancelFlag: AtomicBoolean,
        url: String,
        headers: Map<String, String>,
        client: OkHttpClient
    ): String {
        return runCatching {
            val req = Request.Builder().url(url).apply {
                FormatUtils.sanitizeHeaders(headers).forEach { (k, v) -> runCatching { header(k, v) } }
                header("Range", "bytes=0-0")
                header("Accept-Encoding", "identity")
            }.build()
            executeCancellableCall(taskId, cancelFlag, client, req) { resp ->
                if (resp.isSuccessful || resp.code == 206) resp.request.url.toString() else url
            }
        }.getOrDefault(url)
    }

    private suspend fun executeChunkedHttp(
        task: DownloadTaskEntity,
        url: String,
        headers: Map<String, String>,
        client: OkHttpClient,
        stagingFile: File,
        sidecarFile: File,
        meter: SpeedMeter,
        cancelFlag: AtomicBoolean,
        sessionStartMs: Long,
        baseElapsedMs: Long
    ) = coroutineScope {
        val totalSize = task.fileSize
        val chunks = loadOrCreateChunks(
            sidecarFile = sidecarFile,
            dbChunksJson = task.chunksJson,
            stagingFile = stagingFile,
            totalSize = totalSize,
            workers = task.subworkerCount
        ).toMutableList()

        RandomAccessFile(stagingFile, "rw").use { raf ->
            if (raf.length() != totalSize) raf.setLength(totalSize)
        }

        val chunkMutex = Mutex()
        val doneFlag = AtomicBoolean(false)

        // Fast UI metric ticker (350ms) + lower-frequency durable sidecar/DB flush (~1050ms)
        val tickerJob = launch(Dispatchers.IO) {
            var tickCount = 0
            while (!doneFlag.get() && !cancelFlag.get() && isActive) {
                delay(350L)
                if (doneFlag.get() || cancelFlag.get()) break
                tickCount++
                val snapshot = chunkMutex.withLock { chunks.map { it.copy() } }
                val speed = meter.sampleSpeedBytesPerSec()
                val downloaded = snapshot.sumOf { it.downloadedBytes }
                val remaining = (totalSize - downloaded).coerceAtLeast(0L)
                val eta = if (speed > 0L) remaining / speed else -1L
                val activeCount = snapshot.count { !it.isComplete }
                val elapsedNow = baseElapsedMs + (System.currentTimeMillis() - sessionStartMs)

                updateMetric(
                    task.taskId,
                    TaskRuntimeMetrics(
                        taskId = task.taskId,
                        speedBytesPerSec = speed,
                        etaSeconds = eta,
                        activeWorkers = activeCount,
                        chunks = snapshot,
                        elapsedMs = elapsedNow
                    )
                )
                refreshTotalSpeed()

                if (tickCount % 3 == 0) {
                    val encoded = ChunkBlock.encodeList(snapshot)
                    sidecarFile.writeText(encoded)
                    repository.updateProgress(task.taskId, downloaded, totalSize, encoded, elapsedNow)
                }
            }
        }

        try {
            val workerSlots = chunks.indices.toList()
            workerSlots.map { initialIdx ->
                async(Dispatchers.IO) {
                    var currentBlock: ChunkBlock? = chunks[initialIdx]
                    while (currentBlock != null && !cancelFlag.get() && isActive) {
                        val block = currentBlock
                        if (!block.isComplete) {
                            downloadBlockRange(
                                taskId = task.taskId,
                                cancelFlag = cancelFlag,
                                url = url,
                                headers = headers,
                                client = client,
                                stagingFile = stagingFile,
                                block = block,
                                chunkMutex = chunkMutex,
                                meter = meter
                            )
                        }
                        if (cancelFlag.get() || !isActive) break
                        // Work stealing: check if another active chunk has >= maxReassignSizeKb remaining
                        currentBlock = chunkMutex.withLock {
                            val minReassignBytes = currentSettings.maxReassignSizeKb.toLong() * 1024L
                            val donor = chunks
                                .filter { !it.isComplete && it.remainingBytes >= minReassignBytes }
                                .maxByOrNull { it.remainingBytes }
                            if (donor != null) {
                                val mid = donor.position + (donor.remainingBytes / 2L)
                                if (mid > donor.position && mid < donor.end) {
                                    val oldEnd = donor.end
                                    donor.end = mid
                                    val stolen = ChunkBlock(
                                        id = chunks.size,
                                        start = mid + 1L,
                                        position = mid + 1L,
                                        end = oldEnd
                                    )
                                    chunks.add(stolen)
                                    stolen
                                } else null
                            } else null
                        }
                    }
                }
            }.awaitAll()
        } finally {
            doneFlag.set(true)
            tickerJob.cancel()
            withContext(NonCancellable) {
                val finalSnapshot = chunkMutex.withLock { chunks.map { it.copy() } }
                val encoded = ChunkBlock.encodeList(finalSnapshot)
                val elapsedNow = baseElapsedMs + (System.currentTimeMillis() - sessionStartMs)
                if (stagingFile.exists()) sidecarFile.writeText(encoded)
                repository.updateProgress(
                    taskId = task.taskId,
                    downloaded = finalSnapshot.sumOf { it.downloadedBytes },
                    fileSize = totalSize,
                    chunksJson = encoded,
                    elapsedActiveMs = elapsedNow
                )
            }
        }
    }

    private suspend fun downloadBlockRange(
        taskId: String,
        cancelFlag: AtomicBoolean,
        url: String,
        headers: Map<String, String>,
        client: OkHttpClient,
        stagingFile: File,
        block: ChunkBlock,
        chunkMutex: Mutex,
        meter: SpeedMeter
    ) {
        var retries = 0
        while (!block.isComplete && !cancelFlag.get()) {
            currentCoroutineContext().ensureActive()
            val startPos = block.position
            val endPos = chunkMutex.withLock { block.end }
            if (startPos > endPos) break

            val req = Request.Builder().url(url).apply {
                FormatUtils.sanitizeHeaders(headers).forEach { (k, v) -> runCatching { header(k, v) } }
                header("Accept-Encoding", "identity")
                header("Range", "bytes=$startPos-$endPos")
            }.build()

            try {
                executeCancellableCall(taskId, cancelFlag, client, req) { resp ->
                    if (resp.code == 200 && startPos > 0L) {
                        throw RangeNotHonoredException()
                    }
                    if (resp.code == 200 && startPos == 0L && endPos > 0L) {
                        // Server ignored Range even from byte 0
                        val contentLen = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                        if (contentLen > (endPos + 1L)) {
                            throw RangeNotHonoredException()
                        }
                    }
                    if (resp.code == 416) {
                        // Requested range not satisfiable -> check if block already completed
                        if (block.position > block.end) return@executeCancellableCall
                        throw HttpStatusException(416, "HTTP 416 on chunk ${block.id}")
                    }
                    if (!resp.isSuccessful && resp.code != 206) {
                        throw HttpStatusException(resp.code, "HTTP ${resp.code} on chunk ${block.id}")
                    }
                    val body = resp.body ?: error("Empty body on chunk ${block.id}")
                    val readBuf = ByteArray(64 * 1024)
                    val writeBuf = ByteArray(256 * 1024)
                    var writeLen = 0
                    var writeOffset = startPos

                    RandomAccessFile(stagingFile, "rw").use { raf ->
                        raf.seek(startPos)

                        fun flushWriteBuf() {
                            if (writeLen > 0) {
                                raf.seek(writeOffset)
                                raf.write(writeBuf, 0, writeLen)
                                writeOffset += writeLen.toLong()
                                block.position = writeOffset
                                writeLen = 0
                            }
                        }

                        try {
                            body.byteStream().use { input ->
                                while (!cancelFlag.get()) {
                                    val currentEnd = block.end
                                    val pendingPos = writeOffset + writeLen.toLong()
                                    val remainingAllowed = (currentEnd - pendingPos + 1L)
                                    if (remainingAllowed <= 0L) break
                                    val toRead = minOf(readBuf.size.toLong(), remainingAllowed).toInt()
                                    val read = input.read(readBuf, 0, toRead)
                                    if (read <= 0) break
                                    limiter.acquire(read)

                                    // Flush if writeBuf wouldn't fit this chunk
                                    if (writeLen + read > writeBuf.size) {
                                        flushWriteBuf()
                                    }
                                    if (read >= writeBuf.size) {
                                        raf.seek(writeOffset)
                                        raf.write(readBuf, 0, read)
                                        writeOffset += read.toLong()
                                        block.position = writeOffset
                                    } else {
                                        System.arraycopy(readBuf, 0, writeBuf, writeLen, read)
                                        writeLen += read
                                    }
                                    meter.recordBytes(read.toLong())
                                }
                            }
                        } finally {
                            flushWriteBuf()
                        }
                    }
                }
                retries = 0
            } catch (c: CancellationException) {
                throw c
            } catch (r: RangeNotHonoredException) {
                throw r
            } catch (h: HttpStatusException) {
                if (h.code == 403 || h.code == 416) throw h
                retries++
                val maxRetries = if (h.code == 429 || h.code == 503) 6 else 4
                if (retries > maxRetries) throw h
                delay(700L * retries)
            } catch (t: Throwable) {
                if (cancelFlag.get()) throw CancellationException("Cancelled")
                retries++
                if (retries > 4) throw t
                delay(500L * retries)
            }
        }
    }

    private class RangeNotHonoredException : Exception()
    private class HttpStatusException(val code: Int, message: String) : Exception(message)

    private suspend fun executeSingleStreamHttp(
        task: DownloadTaskEntity,
        url: String,
        headers: Map<String, String>,
        client: OkHttpClient,
        stagingFile: File,
        meter: SpeedMeter,
        cancelFlag: AtomicBoolean,
        sessionStartMs: Long,
        baseElapsedMs: Long
    ) = coroutineScope {
        val cleanHeaders = FormatUtils.sanitizeHeaders(headers)
        var effectiveHeaders = cleanHeaders
        var existingBytes = if (stagingFile.exists()) stagingFile.length().coerceAtLeast(0L) else 0L
        var totalSize = task.fileSize

        if (totalSize > 0L && existingBytes == totalSize) {
            return@coroutineScope
        }
        if (totalSize > 0L && existingBytes > totalSize) {
            stagingFile.delete()
            existingBytes = 0L
        }

        var downloaded = existingBytes
        val doneFlag = AtomicBoolean(false)

        val tickerJob = launch(Dispatchers.IO) {
            var tickCount = 0
            while (!doneFlag.get() && !cancelFlag.get() && isActive) {
                delay(350L)
                if (doneFlag.get() || cancelFlag.get()) break
                tickCount++
                val speed = meter.sampleSpeedBytesPerSec()
                val eta = if (totalSize > 0L && speed > 0L) (totalSize - downloaded).coerceAtLeast(0L) / speed else -1L
                val elapsedNow = baseElapsedMs + (System.currentTimeMillis() - sessionStartMs)
                updateMetric(
                    task.taskId,
                    TaskRuntimeMetrics(
                        taskId = task.taskId,
                        speedBytesPerSec = speed,
                        etaSeconds = eta,
                        activeWorkers = 1,
                        elapsedMs = elapsedNow
                    )
                )
                refreshTotalSpeed()
                if (tickCount % 3 == 0) {
                    repository.updateProgress(task.taskId, downloaded, totalSize, "[]", elapsedNow)
                }
            }
        }

        try {
            fun buildReq(hdrs: Map<String, String>, resumeFrom: Long): Request {
                return Request.Builder().url(url).apply {
                    hdrs.forEach { (k, v) -> runCatching { header(k, v) } }
                    header("Accept-Encoding", "identity")
                    if (resumeFrom > 0L) {
                        header("Range", "bytes=$resumeFrom-")
                    }
                }.build()
            }

            var req = buildReq(effectiveHeaders, existingBytes)
            var isFirstPassDone = false

            suspend fun executeAttempt(requestToRun: Request): Boolean {
                return executeCancellableCall(task.taskId, cancelFlag, client, requestToRun) { r ->
                    if ((r.code == 403 || r.code == 401) && effectiveHeaders.keys.none { it.equals("Referer", true) } && !isFirstPassDone) {
                        return@executeCancellableCall false
                    }
                    if (!r.isSuccessful && r.code != 206) {
                        if (r.code == 416 && existingBytes > 0L && totalSize > 0L && existingBytes >= totalSize) {
                            return@executeCancellableCall true
                        }
                        error("HTTP ${r.code}: ${r.message}")
                    }
                    val ct = r.header("Content-Type")?.substringBefore(';')?.trim().orEmpty()
                    if (ct.contains("mpegurl", true) || ct.contains("m3u8", true)) {
                        val bodyStr = r.body?.string().orEmpty()
                        if (M3u8ManifestParser.isM3u8Content(bodyStr)) {
                            // Handle M3U8 outside response block after returning
                            throw M3u8RedirectException(r.request.url.toString(), bodyStr)
                        }
                    }

                    val isPartialAppend = r.code == 206 && existingBytes > 0L &&
                        (r.header("Content-Range")?.contains("bytes $existingBytes-") != false)

                    if (isPartialAppend) {
                        val rangeTotal = parseContentRangeTotal(r.header("Content-Range"))
                        if (rangeTotal > 0L) totalSize = rangeTotal
                        downloaded = existingBytes
                    } else {
                        val cl = r.header("Content-Length")?.toLongOrNull() ?: -1L
                        if (totalSize <= 0L && cl > 0L) totalSize = cl
                        downloaded = 0L
                    }

                    val body = r.body ?: error("Empty HTTP response body")
                    FileOutputStream(stagingFile, isPartialAppend).use { out ->
                        val buf = ByteArray(64 * 1024)
                        body.byteStream().use { input ->
                            while (!cancelFlag.get()) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                limiter.acquire(read)
                                out.write(buf, 0, read)
                                downloaded += read
                                meter.recordBytes(read.toLong())
                            }
                        }
                    }
                    true
                }
            }

            try {
                val ok = executeAttempt(req)
                if (!ok) {
                    isFirstPassDone = true
                    val parsedUri = runCatching { Uri.parse(url) }.getOrNull()
                    val s = parsedUri?.scheme
                    val h = parsedUri?.host
                    if (!s.isNullOrBlank() && !h.isNullOrBlank()) {
                        val origin = "$s://$h"
                        effectiveHeaders = FormatUtils.sanitizeHeaders(
                            effectiveHeaders + mapOf("Referer" to "$origin/", "Origin" to origin, "Accept" to "*/*")
                        )
                        req = buildReq(effectiveHeaders, existingBytes)
                        executeAttempt(req)
                    } else {
                        error("HTTP 403 Forbidden")
                    }
                }
            } catch (m3u8Redirect: M3u8RedirectException) {
                doneFlag.set(true)
                tickerJob.cancel()
                executeM3u8Body(
                    task = task,
                    initialPlaylistUrl = m3u8Redirect.finalUrl,
                    initialBody = m3u8Redirect.body,
                    headers = effectiveHeaders,
                    client = client,
                    stagingFile = stagingFile,
                    meter = meter,
                    cancelFlag = cancelFlag,
                    sessionStartMs = sessionStartMs,
                    baseElapsedMs = baseElapsedMs
                )
                return@coroutineScope
            }
        } finally {
            doneFlag.set(true)
            tickerJob.cancel()
            withContext(NonCancellable) {
                val elapsedNow = baseElapsedMs + (System.currentTimeMillis() - sessionStartMs)
                repository.updateProgress(task.taskId, downloaded, totalSize, "[]", elapsedNow)
            }
        }
    }

    private class M3u8RedirectException(val finalUrl: String, val body: String) : Exception()

    private fun parseContentRangeTotal(header: String?): Long {
        if (header.isNullOrBlank()) return -1L
        val totalPart = header.substringAfter('/', "").trim()
        return if (totalPart == "*") -1L else totalPart.toLongOrNull() ?: -1L
    }

    private suspend fun executeMultiFileDownload(
        task: DownloadTaskEntity,
        meter: SpeedMeter,
        cancelFlag: AtomicBoolean,
        sessionStartMs: Long,
        baseElapsedMs: Long
    ): TaskExecutionResult = coroutineScope {
        val client = HttpClientFactory.buildClient(currentSettings)
        val headers = HeaderJsonCodec.decode(task.headersJson)
        val files = TaskFile.decodeList(task.filesJson).toMutableList()
        val selectedIndices = files.indices.filter { files[it].selected }
        if (selectedIndices.isEmpty()) error("No files selected")

        var totalBytesWritten = files.filter { it.selected && it.completed }.sumOf { it.downloadedBytes }
        var lastPublicUri = ""
        var lastFinalPath = ""
        val doneFlag = AtomicBoolean(false)
        val currentTotalAtomic = AtomicLong(totalBytesWritten)

        val tickerJob = launch(Dispatchers.IO) {
            var tickCount = 0
            while (!doneFlag.get() && !cancelFlag.get() && isActive) {
                delay(350L)
                if (doneFlag.get() || cancelFlag.get()) break
                tickCount++
                val speed = meter.sampleSpeedBytesPerSec()
                val written = currentTotalAtomic.get()
                val eta = if (task.fileSize > 0L && speed > 0L) {
                    (task.fileSize - written).coerceAtLeast(0L) / speed
                } else -1L
                val elapsedNow = baseElapsedMs + (System.currentTimeMillis() - sessionStartMs)
                updateMetric(
                    task.taskId,
                    TaskRuntimeMetrics(
                        taskId = task.taskId,
                        speedBytesPerSec = speed,
                        etaSeconds = eta,
                        activeWorkers = 1,
                        statusNote = "${files.count { it.selected && it.completed }}/${selectedIndices.size} files",
                        elapsedMs = elapsedNow
                    )
                )
                refreshTotalSpeed()
                if (tickCount % 3 == 0) {
                    repository.updateFilesProgress(task.taskId, TaskFile.encodeList(files), written, elapsedNow)
                }
            }
        }

        try {
            val baseSubfolder = "${buildExportSubfolder(task)}/${FormatUtils.sanitizeFileName(task.name)}"
            for (idx in selectedIndices) {
                if (cancelFlag.get() || !isActive) throw CancellationException("Cancelled")
                val item = files[idx]
                if (item.completed) continue

                val fileName = FormatUtils.sanitizeFileName(item.name)
                val stagingFile = File(FileExportHelper.taskStagingDir(context, task.taskId), fileName)
                val existingLen = if (stagingFile.exists()) stagingFile.length().coerceAtLeast(0L) else 0L
                val req = Request.Builder().url(item.url).apply {
                    FormatUtils.sanitizeHeaders(headers).forEach { (k, v) -> runCatching { header(k, v) } }
                    header("Accept-Encoding", "identity")
                    if (existingLen > 0L && (item.size <= 0L || existingLen < item.size)) {
                        header("Range", "bytes=$existingLen-")
                    }
                }.build()

                var itemBytes = 0L
                executeCancellableCall(task.taskId, cancelFlag, client, req) { resp ->
                    if (!resp.isSuccessful && resp.code != 206) error("HTTP ${resp.code} downloading ${item.name}")
                    val appendMode = resp.code == 206 && existingLen > 0L
                    itemBytes = if (appendMode) existingLen else 0L
                    val body = resp.body ?: error("Empty body for ${item.name}")
                    FileOutputStream(stagingFile, appendMode).use { out ->
                        val buf = ByteArray(64 * 1024)
                        body.byteStream().use { input ->
                            while (!cancelFlag.get()) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                limiter.acquire(read)
                                out.write(buf, 0, read)
                                itemBytes += read
                                currentTotalAtomic.set(totalBytesWritten + itemBytes)
                                meter.recordBytes(read.toLong())
                            }
                        }
                    }
                }
                if (cancelFlag.get()) throw CancellationException("Cancelled")

                totalBytesWritten += itemBytes
                files[idx] = item.copy(downloadedBytes = itemBytes, completed = true)

                val relDir = item.relativePath.substringBeforeLast('/', "")
                val subPath = if (relDir.isNotBlank() && relDir != item.name) {
                    "$baseSubfolder/${FormatUtils.sanitizeFileName(relDir)}"
                } else baseSubfolder

                val (pubUri, finalPath) = FileExportHelper.exportToPublicDownloads(
                    context = context,
                    sourceFile = stagingFile,
                    fileName = fileName,
                    subfolderPath = subPath,
                    conflictPolicy = currentSettings.nameConflictPolicy
                )
                if (lastPublicUri.isBlank()) {
                    lastPublicUri = pubUri
                    lastFinalPath = finalPath
                }
            }
        } finally {
            doneFlag.set(true)
            tickerJob.cancel()
            withContext(NonCancellable) {
                val elapsedNow = baseElapsedMs + (System.currentTimeMillis() - sessionStartMs)
                repository.updateFilesProgress(
                    taskId = task.taskId,
                    filesJson = TaskFile.encodeList(files),
                    downloaded = currentTotalAtomic.get(),
                    elapsedActiveMs = elapsedNow
                )
            }
        }
        val (totalElapsed, avgSpeed) = computeCompletionMetrics(totalBytesWritten, sessionStartMs, baseElapsedMs)
        TaskExecutionResult(totalBytesWritten, lastPublicUri, lastFinalPath, totalElapsed, avgSpeed)
    }

    private suspend fun executeM3u8Download(
        task: DownloadTaskEntity,
        meter: SpeedMeter,
        cancelFlag: AtomicBoolean,
        sessionStartMs: Long,
        baseElapsedMs: Long
    ): TaskExecutionResult = coroutineScope {
        val client = HttpClientFactory.buildClient(currentSettings)
        val headers = HeaderJsonCodec.decode(task.headersJson)
        val stagingFile = File(task.localPath).apply { parentFile?.mkdirs() }
        val totalWritten = executeM3u8Body(
            task = task,
            initialPlaylistUrl = task.resolvedUrl,
            initialBody = null,
            headers = headers,
            client = client,
            stagingFile = stagingFile,
            meter = meter,
            cancelFlag = cancelFlag,
            sessionStartMs = sessionStartMs,
            baseElapsedMs = baseElapsedMs
        )
        File("${task.localPath}.m3u8.ghd").delete()
        val (pubUri, finalPath) = FileExportHelper.exportToPublicDownloads(
            context = context,
            sourceFile = stagingFile,
            fileName = task.name,
            subfolderPath = buildExportSubfolder(task),
            conflictPolicy = currentSettings.nameConflictPolicy
        )
        val (totalElapsed, avgSpeed) = computeCompletionMetrics(totalWritten, sessionStartMs, baseElapsedMs)
        TaskExecutionResult(totalWritten, pubUri, finalPath, totalElapsed, avgSpeed)
    }

    private suspend fun executeM3u8Body(
        task: DownloadTaskEntity,
        initialPlaylistUrl: String,
        initialBody: String?,
        headers: Map<String, String>,
        client: OkHttpClient,
        stagingFile: File,
        meter: SpeedMeter,
        cancelFlag: AtomicBoolean,
        sessionStartMs: Long,
        baseElapsedMs: Long
    ): Long = coroutineScope {
        val stopFlag = AtomicBoolean(false)
        liveStopFlags[task.taskId] = stopFlag

        val sidecar = File("${task.localPath}.m3u8.ghd")
        val keyCache = ConcurrentHashMap<String, ByteArray>()
        val seenSegmentUrls = LinkedHashSet<String>()
        var totalWritten = 0L
        var initDownloaded = false

        // Resume support for M3U8: restore completed segment keys if staging file exists
        if (stagingFile.exists() && sidecar.exists()) {
            runCatching {
                val obj = JSONObject(sidecar.readText())
                val savedWritten = obj.optLong("totalWritten", 0L)
                val savedInit = obj.optBoolean("initDownloaded", false)
                val arr = obj.optJSONArray("completedKeys")
                if (savedWritten > 0L && stagingFile.length() >= savedWritten && arr != null) {
                    for (i in 0 until arr.length()) {
                        seenSegmentUrls.add(arr.getString(i))
                    }
                    totalWritten = stagingFile.length()
                    initDownloaded = savedInit
                }
            }
        }

        fun persistM3u8State() {
            runCatching {
                val obj = JSONObject().apply {
                    put("totalWritten", totalWritten)
                    put("initDownloaded", initDownloaded)
                    put("completedKeys", JSONArray(seenSegmentUrls.toList()))
                }
                sidecar.writeText(obj.toString())
            }
        }

        var activePlaylistUrl = initialPlaylistUrl
        var preloadedBody = initialBody

        val firstBody = preloadedBody ?: fetchText(task.taskId, cancelFlag, client, activePlaylistUrl, headers)
        if (M3u8ManifestParser.isMasterPlaylist(firstBody)) {
            val best = M3u8ManifestParser.parseMasterStreams(activePlaylistUrl, firstBody).firstOrNull()
                ?: error("No playable streams in M3U8 master playlist")
            activePlaylistUrl = best.url
            preloadedBody = null
        } else {
            preloadedBody = firstBody
        }

        val appendToExisting = initDownloaded || totalWritten > 0L
        try {
            FileOutputStream(stagingFile, appendToExisting).use { out ->
                while (!cancelFlag.get() && isActive) {
                    val manifestBody = preloadedBody ?: fetchText(task.taskId, cancelFlag, client, activePlaylistUrl, headers)
                    preloadedBody = null
                    val parsed = M3u8ManifestParser.parseMediaPlaylist(activePlaylistUrl, manifestBody)
                    if (parsed.hasDrm) {
                        error("Stream uses unsupported DRM encryption")
                    }

                    if (!initDownloaded && parsed.initSegmentUrl != null) {
                        val initBytes = fetchBytes(task.taskId, cancelFlag, client, parsed.initSegmentUrl, headers, meter)
                        out.write(initBytes)
                        totalWritten += initBytes.size
                        initDownloaded = true
                        persistM3u8State()
                    }

                    val pendingSegments = parsed.segments.filter { seg ->
                        val uniqueKey = segmentUniqueKey(seg)
                        !seenSegmentUrls.contains(uniqueKey)
                    }

                    // Parallel batch fetch for VOD streams (great speed boost), sequential for live
                    val batchConcurrency = if (!parsed.isLive && task.subworkerCount > 1) {
                        task.subworkerCount.coerceIn(2, 8)
                    } else 1

                    if (batchConcurrency > 1 && pendingSegments.size > 1) {
                        var completedCount = seenSegmentUrls.size
                        val totalSegments = parsed.segments.size.coerceAtLeast(1)
                        val chunkedBatches = pendingSegments.chunked(batchConcurrency)
                        for (batch in chunkedBatches) {
                            if (stopFlag.get() || cancelFlag.get() || !isActive) break
                            val downloadedSegments = batch.map { seg ->
                                async(Dispatchers.IO) {
                                    var data = fetchBytes(task.taskId, cancelFlag, client, seg.url, headers, meter, seg.byteRange)
                                    val keyInfo = seg.keyInfo
                                    if (keyInfo != null && keyInfo.method == "AES-128" && !keyInfo.keyUri.isNullOrBlank()) {
                                        val keyBytes = keyCache[keyInfo.keyUri] ?: fetchBytes(
                                            task.taskId, cancelFlag, client, keyInfo.keyUri, headers, meter
                                        ).also { keyCache[keyInfo.keyUri] = it }
                                        data = decryptAes128(data, keyBytes, keyInfo.ivHex, seg.index)
                                    }
                                    seg to data
                                }
                            }.awaitAll()

                            for ((seg, data) in downloadedSegments) {
                                out.write(data)
                                totalWritten += data.size
                                seenSegmentUrls.add(segmentUniqueKey(seg))
                                completedCount++
                            }
                            out.flush()
                            persistM3u8State()

                            val speed = meter.sampleSpeedBytesPerSec()
                            val elapsedNow = baseElapsedMs + (System.currentTimeMillis() - sessionStartMs)
                            val syntheticTotal = (totalWritten * totalSegments) / completedCount.coerceAtLeast(1)
                            val eta = if (speed > 0L && syntheticTotal > totalWritten) {
                                (syntheticTotal - totalWritten) / speed
                            } else -1L
                            repository.updateProgress(task.taskId, totalWritten, syntheticTotal, "[]", elapsedNow)
                            updateMetric(
                                task.taskId,
                                TaskRuntimeMetrics(
                                    taskId = task.taskId,
                                    speedBytesPerSec = speed,
                                    etaSeconds = eta,
                                    activeWorkers = batchConcurrency,
                                    statusNote = "Segment $completedCount/$totalSegments",
                                    elapsedMs = elapsedNow
                                )
                            )
                            refreshTotalSpeed()
                        }
                    } else {
                        for ((idx, seg) in pendingSegments.withIndex()) {
                            if (stopFlag.get() || cancelFlag.get() || !isActive) break
                            var data = fetchBytes(task.taskId, cancelFlag, client, seg.url, headers, meter, seg.byteRange)
                            val keyInfo = seg.keyInfo
                            if (keyInfo != null && keyInfo.method == "AES-128" && !keyInfo.keyUri.isNullOrBlank()) {
                                val keyBytes = keyCache[keyInfo.keyUri] ?: fetchBytes(
                                    task.taskId, cancelFlag, client, keyInfo.keyUri, headers, meter
                                ).also { keyCache[keyInfo.keyUri] = it }
                                data = decryptAes128(data, keyBytes, keyInfo.ivHex, seg.index)
                            }
                            out.write(data)
                            totalWritten += data.size
                            seenSegmentUrls.add(segmentUniqueKey(seg))
                            if (idx % 4 == 0) persistM3u8State()

                            val speed = meter.sampleSpeedBytesPerSec()
                            val elapsedNow = baseElapsedMs + (System.currentTimeMillis() - sessionStartMs)
                            val statusNote = if (parsed.isLive) {
                                "LIVE recorded · ${seenSegmentUrls.size} segs"
                            } else {
                                "Segment ${seenSegmentUrls.size}/${parsed.segments.size}"
                            }
                            val syntheticTotal = if (!parsed.isLive && parsed.segments.isNotEmpty()) {
                                (totalWritten * parsed.segments.size) / seenSegmentUrls.size.coerceAtLeast(1)
                            } else -1L
                            repository.updateProgress(task.taskId, totalWritten, syntheticTotal, "[]", elapsedNow)
                            updateMetric(
                                task.taskId,
                                TaskRuntimeMetrics(
                                    taskId = task.taskId,
                                    speedBytesPerSec = speed,
                                    etaSeconds = if (!parsed.isLive && speed > 0L && syntheticTotal > totalWritten) {
                                        (syntheticTotal - totalWritten) / speed
                                    } else -1L,
                                    activeWorkers = 1,
                                    statusNote = statusNote,
                                    elapsedMs = elapsedNow
                                )
                            )
                            refreshTotalSpeed()
                        }
                    }

                    if (!parsed.isLive || stopFlag.get() || cancelFlag.get()) break
                    delay((parsed.targetDurationSec * 1000.0).toLong().coerceIn(1500L, 6000L))
                }
            }
        } finally {
            withContext(NonCancellable) {
                persistM3u8State()
                val elapsedNow = baseElapsedMs + (System.currentTimeMillis() - sessionStartMs)
                repository.updateProgress(task.taskId, totalWritten, task.fileSize, "[]", elapsedNow)
            }
        }
        totalWritten
    }

    private fun segmentUniqueKey(seg: M3u8Segment): String {
        return if (seg.byteRange != null) {
            "${seg.url}#${seg.byteRange.first}-${seg.byteRange.second}"
        } else seg.url
    }

    private suspend fun fetchText(
        taskId: String,
        cancelFlag: AtomicBoolean,
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>
    ): String {
        val req = Request.Builder().url(url).apply {
            FormatUtils.sanitizeHeaders(headers).forEach { (k, v) -> runCatching { header(k, v) } }
        }.build()
        return executeCancellableCall(taskId, cancelFlag, client, req) { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} fetching playlist")
            resp.body?.string().orEmpty()
        }
    }

    private suspend fun fetchBytes(
        taskId: String,
        cancelFlag: AtomicBoolean,
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        meter: SpeedMeter,
        byteRange: Pair<Long, Long>? = null
    ): ByteArray {
        val req = Request.Builder().url(url).apply {
            FormatUtils.sanitizeHeaders(headers).forEach { (k, v) -> runCatching { header(k, v) } }
            header("Accept-Encoding", "identity")
            if (byteRange != null) {
                header("Range", "bytes=${byteRange.first}-${byteRange.second}")
            }
        }.build()
        return executeCancellableCall(taskId, cancelFlag, client, req) { resp ->
            if (!resp.isSuccessful && resp.code != 206) error("HTTP ${resp.code} fetching segment")
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            limiter.acquire(bytes.size)
            meter.recordBytes(bytes.size.toLong())
            bytes
        }
    }

    private fun decryptAes128(data: ByteArray, keyBytes: ByteArray, ivHex: String?, seqIndex: Int): ByteArray {
        val iv = if (!ivHex.isNullOrBlank()) {
            val clean = ivHex.removePrefix("0x").removePrefix("0X").padStart(32, '0')
            ByteArray(16) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        } else {
            ByteArray(16).apply {
                val seq = seqIndex.toLong()
                for (i in 0..7) {
                    this[15 - i] = ((seq shr (i * 8)) and 0xFF).toByte()
                }
            }
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun loadOrCreateChunks(
        sidecarFile: File,
        dbChunksJson: String,
        stagingFile: File,
        totalSize: Long,
        workers: Int
    ): List<ChunkBlock> {
        if (stagingFile.exists()) {
            val saved = when {
                sidecarFile.exists() -> ChunkBlock.decodeList(runCatching { sidecarFile.readText() }.getOrDefault(""))
                else -> ChunkBlock.decodeList(dbChunksJson)
            }
            if (saved.isNotEmpty()) {
                return saved.map { block ->
                    block.copy(position = block.position.coerceIn(block.start, block.end + 1L))
                }
            }
        }

        val count = workers.coerceIn(1, 64)
        val step = totalSize / count
        if (step < 64L * 1024L) {
            return listOf(ChunkBlock(0, 0L, 0L, totalSize - 1L))
        }
        return List(count) { idx ->
            val start = idx * step
            val end = if (idx == count - 1) totalSize - 1L else ((idx + 1) * step - 1L)
            ChunkBlock(id = idx, start = start, position = start, end = end)
        }
    }

    private fun buildExportSubfolder(task: DownloadTaskEntity): String {
        val root = currentSettings.downloadSubfolder.ifBlank { "GhostDownloader" }
        return if (currentSettings.categoryAutoSort) "$root/${task.category}" else root
    }

    private fun updateMetric(taskId: String, metric: TaskRuntimeMetrics?) {
        val map = _runtimeMetrics.value.toMutableMap()
        if (metric == null) map.remove(taskId) else map[taskId] = metric
        _runtimeMetrics.value = map
    }

    private fun refreshTotalSpeed() {
        _totalSpeedBytesPerSec.value = _runtimeMetrics.value.values.sumOf { it.speedBytesPerSec }
    }

    private fun updateForegroundServiceState() {
        val hasActive = activeJobs.isNotEmpty()
        val intent = Intent(context, DownloadForegroundService::class.java).apply {
            action = if (hasActive) DownloadForegroundService.ACTION_START else DownloadForegroundService.ACTION_STOP
        }
        if (hasActive) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { context.startForegroundService(intent) }
            } else {
                runCatching { context.startService(intent) }
            }
        } else {
            runCatching { context.stopService(intent) }
        }
    }
}
