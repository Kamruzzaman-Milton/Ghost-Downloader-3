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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

sealed interface EngineEvent {
    data class TaskCompleted(val taskName: String, val taskId: String) : EngineEvent
    data class TaskFailed(val taskName: String, val message: String) : EngineEvent
}

class DownloadEngine(
    private val context: Context,
    private val repository: TaskRepository,
    private val configStore: ConfigStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scheduleMutex = Mutex()
    private val limiter = GlobalBandwidthLimiter()
    private val activeJobs = ConcurrentHashMap<String, Job>()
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
            val task = repository.getTask(taskId) ?: return@launch
            if (task.taskStatus == TaskStatus.COMPLETED) return@launch
            if (activeJobs.containsKey(taskId)) return@launch
            repository.updateStatus(taskId, TaskStatus.WAITING, null)
            scheduleNextWaiting()
        }
    }

    fun pauseTask(taskId: String) {
        scope.launch {
            activeJobs.remove(taskId)?.cancel()
            taskSpeedMeters.remove(taskId)
            updateMetric(taskId, null)
            val task = repository.getTask(taskId)
            if (task != null && task.taskStatus != TaskStatus.COMPLETED) {
                repository.updateStatus(taskId, TaskStatus.PAUSED, null)
            }
            refreshTotalSpeed()
            scheduleNextWaiting()
        }
    }

    fun stopAndSaveLiveRecording(taskId: String) {
        liveStopFlags[taskId]?.set(true)
    }

    fun pauseAll() {
        scope.launch {
            activeJobs.keys.toList().forEach { id ->
                activeJobs.remove(id)?.cancel()
                taskSpeedMeters.remove(id)
                updateMetric(id, null)
                repository.updateStatus(id, TaskStatus.PAUSED, null)
            }
            repository.getWaitingTasks().forEach { task ->
                repository.updateStatus(task.taskId, TaskStatus.PAUSED, null)
            }
            refreshTotalSpeed()
        }
    }

    fun resumeAll() {
        scope.launch {
            val tasks = repository.tasks.first()
            tasks.filter { it.taskStatus == TaskStatus.PAUSED || it.taskStatus == TaskStatus.FAILED }
                .forEach { repository.updateStatus(it.taskId, TaskStatus.WAITING, null) }
            scheduleNextWaiting()
        }
    }

    fun relinkTask(taskId: String, newUrl: String, headers: Map<String, String>) {
        scope.launch {
            val cleanUrl = newUrl.trim()
            if (cleanUrl.isEmpty()) return@launch
            repository.relinkTask(taskId, cleanUrl, HeaderJsonCodec.encode(headers))
            startOrResumeTask(taskId)
        }
    }

    fun deleteTask(taskId: String, deleteLocalFiles: Boolean) {
        scope.launch {
            activeJobs.remove(taskId)?.cancel()
            taskSpeedMeters.remove(taskId)
            updateMetric(taskId, null)
            if (deleteLocalFiles) {
                val task = repository.getTask(taskId)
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
            refreshTotalSpeed()
            scheduleNextWaiting()
        }
    }

    fun clearCompleted() {
        scope.launch {
            repository.clearCompleted()
        }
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
        taskSpeedMeters[task.taskId] = meter
        val job = scope.launch {
            try {
                repository.updateStatus(task.taskId, TaskStatus.RUNNING, null)

                val result = when {
                    task.resolvedUrl.startsWith("content://") || task.resolvedUrl.startsWith("file://") -> {
                        executeLocalUriCopy(task, meter)
                    }
                    task.packId == "m3u8" -> {
                        executeM3u8Download(task, meter)
                    }
                    TaskFile.decodeList(task.filesJson).any { it.selected } -> {
                        executeMultiFileDownload(task, meter)
                    }
                    else -> {
                        executeSingleHttpDownload(task, meter)
                    }
                }

                repository.markCompleted(
                    taskId = task.taskId,
                    downloaded = result.first,
                    fileSize = result.first,
                    publicUri = result.second,
                    localPath = result.third
                )
                _events.tryEmit(EngineEvent.TaskCompleted(task.name, task.taskId))
            } catch (_: CancellationException) {
                // Paused or deleted cleanly; status already updated by caller
            } catch (e: Throwable) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "Download failed"
                repository.updateStatus(task.taskId, TaskStatus.FAILED, msg)
                _events.tryEmit(EngineEvent.TaskFailed(task.name, msg))
            } finally {
                activeJobs.remove(task.taskId)
                liveStopFlags.remove(task.taskId)
                taskSpeedMeters.remove(task.taskId)
                updateMetric(task.taskId, null)
                refreshTotalSpeed()
                scheduleNextWaiting()
            }
        }
        activeJobs[task.taskId] = job
    }

    private suspend fun executeLocalUriCopy(task: DownloadTaskEntity, meter: SpeedMeter): Triple<Long, String, String> {
        val stagingFile = File(task.localPath).apply { parentFile?.mkdirs() }
        val uri = Uri.parse(task.resolvedUrl)
        var totalCopied = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(stagingFile).use { out ->
                val buf = ByteArray(32 * 1024)
                while (true) {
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
        return Triple(totalCopied, pubUri, finalPath)
    }

    private suspend fun executeSingleHttpDownload(
        task: DownloadTaskEntity,
        meter: SpeedMeter
    ): Triple<Long, String, String> {
        val settings = currentSettings
        val client = HttpClientFactory.buildClient(settings)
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
                if (task.supportsRange && task.fileSize > 0L && task.subworkerCount > 1) {
                    try {
                        executeChunkedHttp(task, attemptUrl, headers, client, stagingFile, sidecarFile, meter)
                    } catch (_: RangeNotHonoredException) {
                        sidecarFile.delete()
                        executeSingleStreamHttp(task, attemptUrl, headers, client, stagingFile, meter)
                    } catch (httpErr: HttpStatusException) {
                        if (httpErr.code in setOf(403, 416, 429, 503)) {
                            sidecarFile.delete()
                            executeSingleStreamHttp(task, attemptUrl, headers, client, stagingFile, meter)
                        } else {
                            throw httpErr
                        }
                    }
                } else {
                    executeSingleStreamHttp(task, attemptUrl, headers, client, stagingFile, meter)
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
                return Triple(actualSize, pubUri, finalPath)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw lastError ?: IllegalStateException("Download failed")
    }

    private suspend fun executeChunkedHttp(
        task: DownloadTaskEntity,
        url: String,
        headers: Map<String, String>,
        client: OkHttpClient,
        stagingFile: File,
        sidecarFile: File,
        meter: SpeedMeter
    ) = coroutineScope {
        val totalSize = task.fileSize
        val chunks = loadOrCreateChunks(sidecarFile, task.chunksJson, totalSize, task.subworkerCount).toMutableList()
        RandomAccessFile(stagingFile, "rw").use { raf ->
            if (raf.length() != totalSize) raf.setLength(totalSize)
        }

        val chunkMutex = Mutex()
        val downloadedAtomic = AtomicLong(chunks.sumOf { it.downloadedBytes })
        val doneFlag = AtomicBoolean(false)

        // Progress ticker job: persists .ghd sidecar + updates Room + emits live speed & chunk bars
        val tickerJob = launch(Dispatchers.IO) {
            while (!doneFlag.get()) {
                delay(400L)
                val snapshot = chunkMutex.withLock {
                    chunks.map { it.copy() }
                }
                val speed = meter.sampleSpeedBytesPerSec()
                val downloaded = snapshot.sumOf { it.downloadedBytes }
                downloadedAtomic.set(downloaded)
                val remaining = (totalSize - downloaded).coerceAtLeast(0L)
                val eta = if (speed > 0L) remaining / speed else -1L
                val activeCount = snapshot.count { !it.isComplete }
                val encoded = ChunkBlock.encodeList(snapshot)
                sidecarFile.writeText(encoded)
                repository.updateProgress(task.taskId, downloaded, totalSize, encoded)
                updateMetric(
                    task.taskId,
                    TaskRuntimeMetrics(
                        taskId = task.taskId,
                        speedBytesPerSec = speed,
                        etaSeconds = eta,
                        activeWorkers = activeCount,
                        chunks = snapshot
                    )
                )
                refreshTotalSpeed()
            }
        }

        try {
            val workerSlots = chunks.indices.toList()
            workerSlots.map { initialIdx ->
                async(Dispatchers.IO) {
                    var currentBlock: ChunkBlock? = chunks[initialIdx]
                    while (currentBlock != null) {
                        val block = currentBlock
                        if (!block.isComplete) {
                            downloadBlockRange(url, headers, client, stagingFile, block, chunkMutex, meter)
                        }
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
            val finalSnapshot = chunkMutex.withLock { chunks.map { it.copy() } }
            val encoded = ChunkBlock.encodeList(finalSnapshot)
            if (stagingFile.exists()) sidecarFile.writeText(encoded)
            repository.updateProgress(task.taskId, finalSnapshot.sumOf { it.downloadedBytes }, totalSize, encoded)
        }
    }

    private suspend fun downloadBlockRange(
        url: String,
        headers: Map<String, String>,
        client: OkHttpClient,
        stagingFile: File,
        block: ChunkBlock,
        chunkMutex: Mutex,
        meter: SpeedMeter
    ) {
        var retries = 0
        while (!block.isComplete) {
            val startPos = block.position
            val endPos = chunkMutex.withLock { block.end }
            if (startPos > endPos) break

            val req = Request.Builder().url(url).apply {
                FormatUtils.sanitizeHeaders(headers).forEach { (k, v) -> runCatching { header(k, v) } }
                header("Range", "bytes=$startPos-$endPos")
            }.build()

            try {
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 200 && startPos > 0L) {
                        throw RangeNotHonoredException()
                    }
                    if (!resp.isSuccessful && resp.code != 206) {
                        throw HttpStatusException(resp.code, "HTTP ${resp.code} on chunk ${block.id}")
                    }
                    val body = resp.body ?: error("Empty body on chunk ${block.id}")
                    val buf = ByteArray(16 * 1024)
                    RandomAccessFile(stagingFile, "rw").use { raf ->
                        raf.seek(startPos)
                        body.byteStream().use { input ->
                            while (true) {
                                val currentEnd = block.end
                                val remainingAllowed = (currentEnd - block.position + 1L)
                                if (remainingAllowed <= 0L) break
                                val toRead = minOf(buf.size.toLong(), remainingAllowed).toInt()
                                val read = input.read(buf, 0, toRead)
                                if (read <= 0) break
                                limiter.acquire(read)
                                raf.write(buf, 0, read)
                                block.position += read.toLong()
                                meter.recordBytes(read.toLong())
                            }
                        }
                    }
                }
                retries = 0
            } catch (c: CancellationException) {
                throw c
            } catch (r: RangeNotHonoredException) {
                throw r
            } catch (h: HttpStatusException) {
                if (h.code in setOf(403, 416, 429, 503)) throw h
                retries++
                if (retries > 4) throw h
                delay(500L * retries)
            } catch (t: Throwable) {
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
        meter: SpeedMeter
    ) = coroutineScope {
        val cleanHeaders = FormatUtils.sanitizeHeaders(headers)
        var effectiveHeaders = cleanHeaders
        var downloaded = 0L
        var totalSize = task.fileSize
        val doneFlag = AtomicBoolean(false)

        val tickerJob = launch(Dispatchers.IO) {
            while (!doneFlag.get()) {
                delay(400L)
                val speed = meter.sampleSpeedBytesPerSec()
                val eta = if (totalSize > 0L && speed > 0L) (totalSize - downloaded).coerceAtLeast(0L) / speed else -1L
                repository.updateProgress(task.taskId, downloaded, totalSize, "[]")
                updateMetric(
                    task.taskId,
                    TaskRuntimeMetrics(
                        taskId = task.taskId,
                        speedBytesPerSec = speed,
                        etaSeconds = eta,
                        activeWorkers = 1
                    )
                )
                refreshTotalSpeed()
            }
        }

        try {
            var req = Request.Builder().url(url).apply {
                effectiveHeaders.forEach { (k, v) -> runCatching { header(k, v) } }
            }.build()

            var resp = client.newCall(req).execute()
            if ((resp.code == 403 || resp.code == 401) && effectiveHeaders.keys.none { it.equals("Referer", true) }) {
                resp.close()
                val parsedUri = runCatching { Uri.parse(url) }.getOrNull()
                val s = parsedUri?.scheme
                val h = parsedUri?.host
                if (!s.isNullOrBlank() && !h.isNullOrBlank()) {
                    val origin = "$s://$h"
                    effectiveHeaders = FormatUtils.sanitizeHeaders(
                        effectiveHeaders + mapOf("Referer" to "$origin/", "Origin" to origin, "Accept" to "*/*")
                    )
                    req = Request.Builder().url(url).apply {
                        effectiveHeaders.forEach { (k, v) -> runCatching { header(k, v) } }
                    }.build()
                    resp = client.newCall(req).execute()
                }
            }

            resp.use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}: ${r.message}")
                val ct = r.header("Content-Type")?.substringBefore(';')?.trim().orEmpty()
                if (ct.contains("mpegurl", true) || ct.contains("m3u8", true)) {
                    val bodyStr = r.body?.string().orEmpty()
                    if (M3u8ManifestParser.isM3u8Content(bodyStr)) {
                        doneFlag.set(true)
                        tickerJob.cancel()
                        executeM3u8Body(task, r.request.url.toString(), bodyStr, effectiveHeaders, client, stagingFile, meter)
                        return@coroutineScope
                    }
                }
                val cl = r.header("Content-Length")?.toLongOrNull() ?: -1L
                if (totalSize <= 0L && cl > 0L) totalSize = cl
                val body = r.body ?: error("Empty HTTP response body")
                FileOutputStream(stagingFile).use { out ->
                    val buf = ByteArray(16 * 1024)
                    body.byteStream().use { input ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            limiter.acquire(read)
                            out.write(buf, 0, read)
                            downloaded += read
                            meter.recordBytes(read.toLong())
                        }
                    }
                }
            }
        } finally {
            doneFlag.set(true)
            tickerJob.cancel()
            repository.updateProgress(task.taskId, downloaded, totalSize, "[]")
        }
    }

    private suspend fun executeMultiFileDownload(
        task: DownloadTaskEntity,
        meter: SpeedMeter
    ): Triple<Long, String, String> = coroutineScope {
        val client = HttpClientFactory.buildClient(currentSettings)
        val headers = HeaderJsonCodec.decode(task.headersJson)
        val files = TaskFile.decodeList(task.filesJson).toMutableList()
        val selectedIndices = files.indices.filter { files[it].selected }
        if (selectedIndices.isEmpty()) error("No files selected")

        var totalBytesWritten = 0L
        var lastPublicUri = ""
        var lastFinalPath = ""
        val doneFlag = AtomicBoolean(false)
        val currentTotalAtomic = AtomicLong(0L)

        val tickerJob = launch(Dispatchers.IO) {
            while (!doneFlag.get()) {
                delay(450L)
                val speed = meter.sampleSpeedBytesPerSec()
                val written = currentTotalAtomic.get()
                val eta = if (task.fileSize > 0L && speed > 0L) {
                    (task.fileSize - written).coerceAtLeast(0L) / speed
                } else -1L
                repository.updateFilesProgress(task.taskId, TaskFile.encodeList(files), written)
                updateMetric(
                    task.taskId,
                    TaskRuntimeMetrics(
                        taskId = task.taskId,
                        speedBytesPerSec = speed,
                        etaSeconds = eta,
                        activeWorkers = 1,
                        statusNote = "${files.count { it.selected && it.completed }}/${selectedIndices.size} files"
                    )
                )
                refreshTotalSpeed()
            }
        }

        try {
            val baseSubfolder = "${buildExportSubfolder(task)}/${FormatUtils.sanitizeFileName(task.name)}"
            for (idx in selectedIndices) {
                val item = files[idx]
                if (item.completed) {
                    totalBytesWritten += item.downloadedBytes
                    currentTotalAtomic.set(totalBytesWritten)
                    continue
                }
                val fileName = FormatUtils.sanitizeFileName(item.name)
                val stagingFile = File(FileExportHelper.taskStagingDir(context, task.taskId), fileName)
                val req = Request.Builder().url(item.url).apply {
                    FormatUtils.sanitizeHeaders(headers).forEach { (k, v) -> runCatching { header(k, v) } }
                }.build()

                var itemBytes = 0L
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code} downloading ${item.name}")
                    val body = resp.body ?: error("Empty body for ${item.name}")
                    FileOutputStream(stagingFile).use { out ->
                        val buf = ByteArray(16 * 1024)
                        body.byteStream().use { input ->
                            while (true) {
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
            repository.updateFilesProgress(task.taskId, TaskFile.encodeList(files), totalBytesWritten)
        }
        return@coroutineScope Triple(totalBytesWritten, lastPublicUri, lastFinalPath)
    }

    private suspend fun executeM3u8Download(
        task: DownloadTaskEntity,
        meter: SpeedMeter
    ): Triple<Long, String, String> = coroutineScope {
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
            meter = meter
        )
        val (pubUri, finalPath) = FileExportHelper.exportToPublicDownloads(
            context = context,
            sourceFile = stagingFile,
            fileName = task.name,
            subfolderPath = buildExportSubfolder(task),
            conflictPolicy = currentSettings.nameConflictPolicy
        )
        Triple(totalWritten, pubUri, finalPath)
    }

    private suspend fun executeM3u8Body(
        task: DownloadTaskEntity,
        initialPlaylistUrl: String,
        initialBody: String?,
        headers: Map<String, String>,
        client: OkHttpClient,
        stagingFile: File,
        meter: SpeedMeter
    ): Long {
        val stopFlag = AtomicBoolean(false)
        liveStopFlags[task.taskId] = stopFlag

        val keyCache = HashMap<String, ByteArray>()
        val seenSegmentUrls = LinkedHashSet<String>()
        var totalWritten = 0L
        var initDownloaded = false

        var activePlaylistUrl = initialPlaylistUrl
        var preloadedBody = initialBody

        // Auto-resolve master playlist if needed
        val firstBody = preloadedBody ?: fetchText(client, activePlaylistUrl, headers)
        if (M3u8ManifestParser.isMasterPlaylist(firstBody)) {
            val best = M3u8ManifestParser.parseMasterStreams(activePlaylistUrl, firstBody).firstOrNull()
                ?: error("No playable streams in M3U8 master playlist")
            activePlaylistUrl = best.url
            preloadedBody = null
        } else {
            preloadedBody = firstBody
        }

        FileOutputStream(stagingFile, false).use { out ->
            while (true) {
                val manifestBody = preloadedBody ?: fetchText(client, activePlaylistUrl, headers)
                preloadedBody = null
                val parsed = M3u8ManifestParser.parseMediaPlaylist(activePlaylistUrl, manifestBody)
                if (parsed.hasDrm) {
                    error("Stream uses unsupported DRM encryption")
                }

                if (!initDownloaded && parsed.initSegmentUrl != null) {
                    val initBytes = fetchBytes(client, parsed.initSegmentUrl, headers, meter)
                    out.write(initBytes)
                    totalWritten += initBytes.size
                    initDownloaded = true
                }

                val pendingSegments = parsed.segments.filter { seg ->
                    val uniqueKey = if (seg.byteRange != null) "${seg.url}#${seg.byteRange.first}-${seg.byteRange.second}" else seg.url
                    seenSegmentUrls.add(uniqueKey)
                }
                for ((idx, seg) in pendingSegments.withIndex()) {
                    if (stopFlag.get()) break
                    var data = fetchBytes(client, seg.url, headers, meter, seg.byteRange)
                    val keyInfo = seg.keyInfo
                    if (keyInfo != null && keyInfo.method == "AES-128" && !keyInfo.keyUri.isNullOrBlank()) {
                        val keyBytes = keyCache.getOrPut(keyInfo.keyUri) {
                            fetchBytes(client, keyInfo.keyUri, headers, meter)
                        }
                        data = decryptAes128(data, keyBytes, keyInfo.ivHex, seg.index)
                    }
                    out.write(data)
                    totalWritten += data.size

                    val speed = meter.sampleSpeedBytesPerSec()
                    val statusNote = if (parsed.isLive) {
                        "LIVE recorded · ${seenSegmentUrls.size} segs"
                    } else {
                        "Segment ${idx + 1}/${parsed.segments.size}"
                    }
                    val syntheticTotal = if (!parsed.isLive && parsed.segments.isNotEmpty()) {
                        (totalWritten * parsed.segments.size) / (idx + 1).coerceAtLeast(1)
                    } else -1L
                    repository.updateProgress(task.taskId, totalWritten, syntheticTotal, "[]")
                    updateMetric(
                        task.taskId,
                        TaskRuntimeMetrics(
                            taskId = task.taskId,
                            speedBytesPerSec = speed,
                            etaSeconds = -1L,
                            activeWorkers = 1,
                            statusNote = statusNote
                        )
                    )
                    refreshTotalSpeed()
                }

                if (!parsed.isLive || stopFlag.get()) break
                delay((parsed.targetDurationSec * 1000.0).toLong().coerceIn(1500L, 6000L))
            }
        }
        return totalWritten
    }

    private fun fetchText(client: OkHttpClient, url: String, headers: Map<String, String>): String {
        val req = Request.Builder().url(url).apply {
            FormatUtils.sanitizeHeaders(headers).forEach { (k, v) -> runCatching { header(k, v) } }
        }.build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} fetching playlist")
            resp.body?.string().orEmpty()
        }
    }

    private fun fetchBytes(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        meter: SpeedMeter,
        byteRange: Pair<Long, Long>? = null
    ): ByteArray {
        val req = Request.Builder().url(url).apply {
            FormatUtils.sanitizeHeaders(headers).forEach { (k, v) -> runCatching { header(k, v) } }
            if (byteRange != null) {
                header("Range", "bytes=${byteRange.first}-${byteRange.second}")
            }
        }.build()
        return client.newCall(req).execute().use { resp ->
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
        totalSize: Long,
        workers: Int
    ): List<ChunkBlock> {
        val saved = when {
            sidecarFile.exists() -> ChunkBlock.decodeList(runCatching { sidecarFile.readText() }.getOrDefault(""))
            else -> ChunkBlock.decodeList(dbChunksJson)
        }
        if (saved.isNotEmpty()) return saved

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
