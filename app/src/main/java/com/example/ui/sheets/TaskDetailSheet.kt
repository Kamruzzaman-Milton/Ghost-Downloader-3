package com.example.ui.sheets

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.DownloadTaskEntity
import com.example.engine.ChecksumAlgorithm
import com.example.engine.FileExportHelper
import com.example.models.ChunkBlock
import com.example.models.FormatUtils
import com.example.models.HeaderJsonCodec
import com.example.models.TaskFile
import com.example.models.TaskRuntimeMetrics
import com.example.models.TaskStatus
import com.example.ui.ChecksumUiState
import com.example.ui.components.BadgePill
import com.example.ui.components.ChunkProgressStrip

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskDetailSheet(
    task: DownloadTaskEntity?,
    metrics: TaskRuntimeMetrics?,
    checksumState: ChecksumUiState,
    onDismiss: () -> Unit,
    onRelink: (String, String, String) -> Unit,
    onOpenInBrowser: (String) -> Unit,
    onSelectChecksumAlgo: (ChecksumAlgorithm) -> Unit,
    onExpectedHashChange: (String) -> Unit,
    onComputeChecksum: (DownloadTaskEntity) -> Unit
) {
    if (task == null) return

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val chunks = metrics?.chunks?.takeIf { it.isNotEmpty() } ?: ChunkBlock.decodeList(task.chunksJson)
    val subFiles = remember(task.filesJson) { TaskFile.decodeList(task.filesJson).filter { it.selected } }
    val initialHeaders = remember(task.headersJson) {
        HeaderJsonCodec.decode(task.headersJson).entries.joinToString("\n") { "${it.key}: ${it.value}" }
    }
    var relinkUrl by remember(task.taskId, task.url) { mutableStateOf(task.url) }
    var relinkHeaders by remember(task.taskId, task.headersJson) { mutableStateOf(initialHeaders) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = task.name,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            val ext = FormatUtils.extractExtension(task.name).uppercase()
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BadgePill(
                    text = task.packId.uppercase(),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
                if (ext.isNotEmpty()) {
                    BadgePill(
                        text = ".$ext",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                BadgePill(
                    text = task.taskStatus.label,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface
                )
                BadgePill(
                    text = task.category,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface
                )
            }

            val elapsedMs = when {
                task.taskStatus == TaskStatus.RUNNING && metrics != null && metrics.elapsedMs > 0L -> metrics.elapsedMs
                task.elapsedActiveMs > 0L -> task.elapsedActiveMs
                task.taskStatus == TaskStatus.COMPLETED && task.completedAt > task.createdAt -> (task.completedAt - task.createdAt)
                else -> 0L
            }
            val avgSpeed = when {
                task.avgSpeedBytesPerSec > 0L -> task.avgSpeedBytesPerSec
                task.taskStatus == TaskStatus.COMPLETED && elapsedMs > 0L && task.downloadedBytes > 0L ->
                    (task.downloadedBytes * 1000L) / elapsedMs
                else -> 0L
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("Size: ${FormatUtils.formatBytes(task.downloadedBytes)} / ${FormatUtils.formatBytes(task.fileSize)}", style = MaterialTheme.typography.labelMedium)
                    if (elapsedMs > 0L) {
                        val speedSuffix = if (avgSpeed > 0L) " · Avg ${FormatUtils.formatSpeed(avgSpeed)}" else ""
                        Text(
                            text = "Duration: ${FormatUtils.formatDuration(elapsedMs)}$speedSuffix",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                    Text("Path: ${task.localPath}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Source: ${task.resolvedUrl}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }

            if (task.taskStatus == TaskStatus.COMPLETED) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            val intent = FileExportHelper.openFileIntent(context, task.localPath, task.publicUri, task.name)
                            if (intent != null) {
                                runCatching { context.startActivity(intent) }.onFailure {
                                    Toast.makeText(context, "No compatible app found", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Open File")
                    }
                    OutlinedButton(
                        onClick = {
                            val intent = FileExportHelper.shareFileIntent(context, task.localPath, task.publicUri, task.name)
                            if (intent != null) runCatching { context.startActivity(intent) }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Share, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Share")
                    }
                }
            }

            if (chunks.isNotEmpty() && task.fileSize > 0L) {
                HorizontalDivider()
                Text("Multi-Thread Chunk Map (${chunks.size} segments)", style = MaterialTheme.typography.titleMedium)
                ChunkProgressStrip(
                    chunks = chunks,
                    totalSize = task.fileSize,
                    activeColor = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth().height(10.dp)
                )
                chunks.take(12).forEach { chunk ->
                    val pct = if (chunk.totalBytes > 0L) (chunk.downloadedBytes * 100L / chunk.totalBytes) else 0L
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Worker #${chunk.id} [${FormatUtils.formatBytes(chunk.start)}]",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "$pct% (${FormatUtils.formatBytes(chunk.remainingBytes)} left)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            if (subFiles.isNotEmpty()) {
                HorizontalDivider()
                Text("Pack Files (${subFiles.size})", style = MaterialTheme.typography.titleMedium)
                subFiles.take(15).forEach { file ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = file.relativePath,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = if (file.completed) "Done" else FormatUtils.formatBytes(file.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (file.completed) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Relink URL without losing downloaded .ghd chunks
            if (task.taskStatus != TaskStatus.COMPLETED) {
                HorizontalDivider()
                Text("Relink URL (Preserves Progress)", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = relinkUrl,
                    onValueChange = { relinkUrl = it },
                    label = { Text("Updated URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = relinkHeaders,
                    onValueChange = { relinkHeaders = it },
                    label = { Text("Headers") },
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            onRelink(task.taskId, relinkUrl, relinkHeaders)
                            onDismiss()
                        },
                        modifier = Modifier.testTag("relink_apply_btn")
                    ) {
                        Icon(Icons.Outlined.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Update Link & Resume")
                    }
                    if (relinkUrl.startsWith("http", ignoreCase = true)) {
                        OutlinedButton(
                            onClick = {
                                onOpenInBrowser(relinkUrl)
                                onDismiss()
                            },
                            modifier = Modifier.testTag("open_in_browser_btn")
                        ) {
                            Icon(Icons.Outlined.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Browser")
                        }
                    }
                }
            }

            // Checksum Verification
            if (task.taskStatus == TaskStatus.COMPLETED) {
                HorizontalDivider()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text("Checksum Verification", style = MaterialTheme.typography.titleMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChecksumAlgorithm.entries.forEach { algo ->
                        FilterChip(
                            selected = checksumState.algorithm == algo,
                            onClick = { onSelectChecksumAlgo(algo) },
                            label = { Text(algo.displayName) }
                        )
                    }
                }
                OutlinedTextField(
                    value = checksumState.expectedHash,
                    onValueChange = onExpectedHashChange,
                    label = { Text("Expected Hash (optional comparison)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { onComputeChecksum(task) },
                    enabled = !checksumState.isComputing,
                    modifier = Modifier.testTag("verify_checksum_btn")
                ) {
                    Text(if (checksumState.isComputing) "Computing..." else "Verify ${checksumState.algorithm.displayName}")
                }
                if (checksumState.isComputing) {
                    LinearProgressIndicator(
                        progress = { checksumState.progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (checksumState.computedHash.isNotBlank()) {
                    val expected = checksumState.expectedHash.trim()
                    val matched = expected.isNotEmpty() && expected.equals(checksumState.computedHash, ignoreCase = true)
                    Surface(
                        color = when {
                            expected.isEmpty() -> MaterialTheme.colorScheme.surfaceContainer
                            matched -> MaterialTheme.colorScheme.tertiaryContainer
                            else -> MaterialTheme.colorScheme.errorContainer
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                if (expected.isNotEmpty()) {
                                    Text(
                                        text = if (matched) "CHECKSUM MATCH" else "CHECKSUM MISMATCH",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                                Text(
                                    text = checksumState.computedHash,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                            IconButton(onClick = {
                                clipboard.setText(AnnotatedString(checksumState.computedHash))
                                Toast.makeText(context, "Hash copied", Toast.LENGTH_SHORT).show()
                            }) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy computed hash")
                            }
                        }
                    }
                }
                if (!checksumState.error.isNullOrBlank()) {
                    Text(
                        text = checksumState.error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
