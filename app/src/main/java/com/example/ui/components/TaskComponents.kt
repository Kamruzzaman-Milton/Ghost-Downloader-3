package com.example.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.DownloadTaskEntity
import com.example.models.ChunkBlock
import com.example.models.DownloadCategory
import com.example.models.FormatUtils
import com.example.models.TaskRuntimeMetrics
import com.example.models.TaskStatus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskCard(
    task: DownloadTaskEntity,
    metrics: TaskRuntimeMetrics?,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStopLive: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val status = task.taskStatus
    val chunks = metrics?.chunks?.takeIf { it.isNotEmpty() }
        ?: ChunkBlock.decodeList(task.chunksJson)

    val statusColor = when (status) {
        TaskStatus.RUNNING -> MaterialTheme.colorScheme.primary
        TaskStatus.WAITING -> MaterialTheme.colorScheme.secondary
        TaskStatus.PAUSED -> Color(0xFFF59E0B)
        TaskStatus.COMPLETED -> MaterialTheme.colorScheme.tertiary
        TaskStatus.FAILED -> MaterialTheme.colorScheme.error
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .testTag("task_card_${task.taskId}"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = statusColor.copy(alpha = 0.14f),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = categoryIcon(task.category),
                            contentDescription = task.category,
                            tint = statusColor,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        BadgePill(
                            text = task.packId.uppercase(),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        BadgePill(
                            text = status.label,
                            containerColor = statusColor.copy(alpha = 0.16f),
                            contentColor = statusColor
                        )
                        if (task.supportsRange && status != TaskStatus.COMPLETED) {
                            BadgePill(
                                text = "${task.subworkerCount}T",
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!task.badgeNote.isNullOrBlank()) {
                            BadgePill(
                                text = task.badgeNote,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Primary action button (min 48dp touch target)
                when (status) {
                    TaskStatus.RUNNING -> {
                        if (task.isM3u8Live) {
                            IconButton(
                                onClick = onStopLive,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("stop_live_${task.taskId}")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.StopCircle,
                                    contentDescription = "Stop and save recording",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        } else {
                            IconButton(
                                onClick = onPause,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("pause_task_${task.taskId}")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Pause,
                                    contentDescription = "Pause download",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                    TaskStatus.WAITING -> {
                        IconButton(
                            onClick = onPause,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("pause_waiting_${task.taskId}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = "Pause queued download",
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                    TaskStatus.PAUSED -> {
                        IconButton(
                            onClick = onResume,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("resume_task_${task.taskId}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Resume download",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    TaskStatus.FAILED -> {
                        IconButton(
                            onClick = onResume,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("retry_task_${task.taskId}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Retry download",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    TaskStatus.COMPLETED -> {
                        Row {
                            IconButton(
                                onClick = onOpen,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("open_task_${task.taskId}")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                    contentDescription = "Open downloaded file",
                                    tint = MaterialTheme.colorScheme.tertiary
                                )
                            }
                            IconButton(
                                onClick = onShare,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("share_task_${task.taskId}")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Share,
                                    contentDescription = "Share downloaded file",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Progress bar or multi-threaded chunk visualizer
            if (status != TaskStatus.COMPLETED) {
                if (chunks.size > 1 && task.fileSize > 0L) {
                    ChunkProgressStrip(
                        chunks = chunks,
                        totalSize = task.fileSize,
                        activeColor = statusColor,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                    )
                } else if (status == TaskStatus.RUNNING && task.fileSize <= 0L) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                        color = statusColor,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { task.progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                        color = statusColor,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                }
            }

            // Metrics row (tabular JetBrains Mono)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val sizeLabel = if (task.fileSize > 0L) {
                    "${FormatUtils.formatBytes(task.downloadedBytes)} / ${FormatUtils.formatBytes(task.fileSize)}"
                } else {
                    FormatUtils.formatBytes(task.downloadedBytes)
                }
                Text(
                    text = sizeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (status == TaskStatus.RUNNING && metrics != null) {
                        val rightText = buildString {
                            if (!metrics.statusNote.isNullOrBlank()) {
                                append(metrics.statusNote)
                                append(" · ")
                            }
                            append(FormatUtils.formatSpeed(metrics.speedBytesPerSec))
                            if (metrics.etaSeconds >= 0L) {
                                append(" · ")
                                append(FormatUtils.formatEta(metrics.etaSeconds))
                            }
                        }
                        Text(
                            text = rightText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else if (status == TaskStatus.FAILED && !task.errorMessage.isNullOrBlank()) {
                        Text(
                            text = task.errorMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    } else if (status == TaskStatus.COMPLETED && task.fileSize > 0L) {
                        Text(
                            text = "100% · ${task.category}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }

                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("delete_task_${task.taskId}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Delete task",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ChunkProgressStrip(
    chunks: List<ChunkBlock>,
    totalSize: Long,
    activeColor: Color,
    trackColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.clip(RoundedCornerShape(4.dp))) {
        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = size,
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        )
        if (totalSize <= 0L) return@Canvas
        val w = size.width
        val h = size.height
        chunks.forEach { chunk ->
            val startX = ((chunk.start.toDouble() / totalSize.toDouble()) * w).toFloat()
            val doneWidth = ((chunk.downloadedBytes.toDouble() / totalSize.toDouble()) * w).toFloat()
            if (doneWidth > 0.5f) {
                drawRect(
                    color = activeColor,
                    topLeft = Offset(startX, 0f),
                    size = Size(doneWidth.coerceAtMost(w - startX), h)
                )
            }
        }
    }
}

@Composable
fun BadgePill(
    text: String,
    containerColor: Color,
    contentColor: Color
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
fun EmptyTasksView(
    onNewDownload: () -> Unit,
    onPasteClipboard: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Image(
            painter = painterResource(id = R.drawable.empty_downloads_art_1797363312520),
            contentDescription = "Empty download queue illustration",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp)
                .clip(RoundedCornerShape(20.dp))
        )
        Text(
            text = stringResource(R.string.empty_tasks_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
        Text(
            text = stringResource(R.string.empty_tasks_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onNewDownload,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("empty_new_download_btn")
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.new_download))
            }
            OutlinedButton(
                onClick = onPasteClipboard,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("empty_paste_btn")
            ) {
                Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Paste Link")
            }
        }
    }
}

fun categoryIcon(categoryLabel: String): ImageVector {
    return when (categoryLabel) {
        DownloadCategory.VIDEO.label -> Icons.Outlined.VideoFile
        DownloadCategory.AUDIO.label -> Icons.Outlined.AudioFile
        DownloadCategory.IMAGES.label -> Icons.Outlined.Image
        DownloadCategory.SUBTITLES.label -> Icons.Outlined.Subtitles
        DownloadCategory.DOCUMENTS.label -> Icons.Outlined.Description
        DownloadCategory.ARCHIVES.label -> Icons.Outlined.FolderZip
        DownloadCategory.PROGRAMS.label -> Icons.Outlined.InstallMobile
        else -> Icons.AutoMirrored.Outlined.InsertDriveFile
    }
}
