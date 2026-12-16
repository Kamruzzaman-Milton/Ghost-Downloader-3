package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.DownloadTaskEntity
import com.example.engine.FileExportHelper
import com.example.models.FormatUtils
import com.example.models.TaskRuntimeMetrics
import com.example.models.TaskStatus
import com.example.ui.TaskFilter
import com.example.ui.components.EmptyTasksView
import com.example.ui.components.TaskCard

@Composable
fun TasksScreen(
    tasks: List<DownloadTaskEntity>,
    allTasks: List<DownloadTaskEntity>,
    runtimeMetrics: Map<String, TaskRuntimeMetrics>,
    totalSpeedBytesPerSec: Long,
    selectedFilter: TaskFilter,
    searchQuery: String,
    onSelectFilter: (TaskFilter) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onOpenNewDownload: () -> Unit,
    onPasteAndOpen: (String) -> Unit,
    onInspectTask: (String) -> Unit,
    onPauseTask: (String) -> Unit,
    onResumeTask: (String) -> Unit,
    onStopLive: (String) -> Unit,
    onDeleteTask: (String) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onClearCompleted: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    val activeCount = allTasks.count { it.taskStatus == TaskStatus.RUNNING || it.taskStatus == TaskStatus.WAITING }
    val pausedCount = allTasks.count { it.taskStatus == TaskStatus.PAUSED }
    val completedCount = allTasks.count { it.taskStatus == TaskStatus.COMPLETED }
    val failedCount = allTasks.count { it.taskStatus == TaskStatus.FAILED }
    val totalTransferredBytes = remember(allTasks) {
        allTasks.sumOf { it.downloadedBytes.coerceAtLeast(0L) }
    }

    // Keep recent 24 speed samples for a live dashboard sparkline
    val speedHistory = remember { mutableStateListOf<Long>().apply { repeat(24) { add(0L) } } }
    LaunchedEffect(totalSpeedBytesPerSec, activeCount) {
        if (speedHistory.size >= 24) speedHistory.removeAt(0)
        speedHistory.add(totalSpeedBytesPerSec)
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(6.dp))

            // Modern Telemetry Dashboard Hero Card
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
                                    MaterialTheme.colorScheme.surfaceContainer,
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.25f)
                                )
                            )
                        )
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                modifier = Modifier.size(44.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Speed,
                                        contentDescription = "Live aggregate transfer speed",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            Column {
                                Text(
                                    text = if (activeCount > 0) "LIVE THROUGHPUT" else "DOWNLOAD ENGINE",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (activeCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = FormatUtils.formatSpeed(totalSpeedBytesPerSec),
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            IconButton(
                                onClick = onResumeAll,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("resume_all_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "Resume all paused downloads",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(
                                onClick = onPauseAll,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("pause_all_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Pause,
                                    contentDescription = "Pause all active downloads",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (completedCount > 0 && (selectedFilter == TaskFilter.COMPLETED || selectedFilter == TaskFilter.ALL)) {
                                IconButton(
                                    onClick = onClearCompleted,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("clear_completed_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ClearAll,
                                        contentDescription = "Clear completed tasks",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    if (activeCount > 0 || speedHistory.any { it > 0L }) {
                        SpeedSparkline(
                            samples = speedHistory.toList(),
                            lineColor = MaterialTheme.colorScheme.primary,
                            fillColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(34.dp)
                        )
                    }

                    // 4-metric telemetry strip
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TelemetryStatTile(
                            label = "Active",
                            value = activeCount.toString(),
                            accent = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatTile(
                            label = "Paused",
                            value = pausedCount.toString(),
                            accent = Color(0xFFF59E0B),
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatTile(
                            label = "Done",
                            value = completedCount.toString(),
                            accent = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryStatTile(
                            label = "Saved",
                            value = FormatUtils.formatBytes(totalTransferredBytes),
                            accent = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.weight(1.3f)
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("Search by filename, extension (.mp4, .apk), or link...") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("search_tasks_input")
            )

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TaskFilter.entries.forEach { filter ->
                    val count = when (filter) {
                        TaskFilter.ALL -> allTasks.size
                        TaskFilter.ACTIVE -> activeCount
                        TaskFilter.PAUSED -> pausedCount
                        TaskFilter.COMPLETED -> completedCount
                        TaskFilter.FAILED -> failedCount
                    }
                    FilterChip(
                        selected = filter == selectedFilter,
                        onClick = { onSelectFilter(filter) },
                        label = {
                            Text(if (count > 0 || filter == TaskFilter.ALL) "${filter.label} ($count)" else filter.label)
                        },
                        modifier = Modifier.testTag("filter_chip_${filter.name.lowercase()}")
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            if (tasks.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    if (allTasks.isEmpty()) {
                        EmptyTasksView(
                            onNewDownload = onOpenNewDownload,
                            onPasteClipboard = {
                                val text = clipboard.getText()?.text?.trim().orEmpty()
                                if (text.isNotEmpty()) {
                                    onPasteAndOpen(text)
                                } else {
                                    Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "No matching tasks",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextButton(onClick = {
                                onSelectFilter(TaskFilter.ALL)
                                onSearchQueryChange("")
                            }) {
                                Text("Reset filters")
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(tasks, key = { it.taskId }) { task ->
                        TaskCard(
                            task = task,
                            metrics = runtimeMetrics[task.taskId],
                            onClick = { onInspectTask(task.taskId) },
                            onPause = { onPauseTask(task.taskId) },
                            onResume = { onResumeTask(task.taskId) },
                            onStopLive = { onStopLive(task.taskId) },
                            onOpen = {
                                val intent = FileExportHelper.openFileIntent(
                                    context, task.localPath, task.publicUri, task.name
                                )
                                if (intent != null) {
                                    runCatching { context.startActivity(intent) }.onFailure {
                                        Toast.makeText(context, "No viewer app found for ${task.name}", Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    Toast.makeText(context, "File not accessible", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onShare = {
                                val intent = FileExportHelper.shareFileIntent(
                                    context, task.localPath, task.publicUri, task.name
                                )
                                if (intent != null) {
                                    runCatching { context.startActivity(intent) }
                                }
                            },
                            onDelete = { onDeleteTask(task.taskId) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryStatTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = accent,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SpeedSparkline(
    samples: List<Long>,
    lineColor: Color,
    fillColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        if (samples.size < 2) return@Canvas
        val maxVal = (samples.maxOrNull() ?: 0L).coerceAtLeast(1024L)
        val w = size.width
        val h = size.height
        val stepX = w / (samples.size - 1).toFloat()

        val linePath = Path()
        val fillPath = Path()
        samples.forEachIndexed { idx, value ->
            val x = idx * stepX
            val ratio = (value.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
            val y = h - (ratio * (h - 4.dp.toPx())) - 2.dp.toPx()
            if (idx == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, h)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(w, h)
        fillPath.close()

        drawPath(path = fillPath, color = fillColor)
        drawPath(
            path = linePath,
            color = lineColor,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        )
        val lastRatio = (samples.last().toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
        val lastY = h - (lastRatio * (h - 4.dp.toPx())) - 2.dp.toPx()
        drawCircle(color = lineColor, radius = 3.5.dp.toPx(), center = Offset(w, lastY))
    }
}
