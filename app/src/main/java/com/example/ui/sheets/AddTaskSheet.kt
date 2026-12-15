package com.example.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.models.DownloadCategory
import com.example.models.FormatUtils
import com.example.ui.AddDraftUiState
import com.example.ui.components.BadgePill
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddTaskSheet(
    state: AddDraftUiState,
    onDismiss: () -> Unit,
    onUrlChange: (String) -> Unit,
    onReplaceFromClipboard: (String) -> Unit,
    onHeadersChange: (String) -> Unit,
    onFileNameChange: (String) -> Unit,
    onCategoryChange: (DownloadCategory) -> Unit,
    onThreadsChange: (Int) -> Unit,
    onSelectM3u8Stream: (String) -> Unit,
    onToggleFile: (String) -> Unit,
    onSelectAllFiles: (Boolean) -> Unit,
    onProbe: () -> Unit,
    onStartDownload: () -> Unit
) {
    if (!state.isOpen) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val clipboard = LocalClipboardManager.current
    var showAdvancedHeaders by remember { mutableStateOf(state.customHeadersText.isNotBlank()) }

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
                text = "New Download Task",
                style = MaterialTheme.typography.titleLarge
            )

            Text(
                text = "Supports HTTP/HTTPS/FTP, GitHub Mirrors, ArXiv, HuggingFace, HLS/M3U8, thunder://, flashget://, qqdl://, and batch patterns like [01-10] or {hd,sd}.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedTextField(
                value = state.rawUrlInput,
                onValueChange = onUrlChange,
                label = { Text("Download URL or Batch Template") },
                placeholder = { Text("https://example.com/file_[01-05].zip") },
                minLines = 2,
                maxLines = 5,
                trailingIcon = {
                    Row {
                        if (state.rawUrlInput.isNotEmpty()) {
                            IconButton(
                                onClick = { onUrlChange("") },
                                modifier = Modifier.testTag("clear_url_btn")
                            ) {
                                Icon(Icons.Outlined.Clear, contentDescription = "Clear link")
                            }
                        }
                        IconButton(
                            onClick = {
                                val clip = clipboard.getText()?.text?.trim().orEmpty()
                                if (clip.isNotEmpty()) onReplaceFromClipboard(clip)
                            },
                            modifier = Modifier.testTag("paste_url_btn")
                        ) {
                            Icon(Icons.Outlined.ContentPaste, contentDescription = "Replace with copied link")
                        }
                    }
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("draft_url_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        val clip = clipboard.getText()?.text?.trim().orEmpty()
                        if (clip.isNotEmpty()) onReplaceFromClipboard(clip)
                    },
                    modifier = Modifier.weight(1f).testTag("replace_clipboard_btn")
                ) {
                    Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Replace with Copied Link")
                }
            }

            if (state.batchExpandedUrls.size > 1) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Batch Pattern Expanded: ${state.batchExpandedUrls.size} links queued",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = state.batchExpandedUrls.take(3).joinToString("\n"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (state.batchExpandedUrls.size <= 1) {
                    OutlinedButton(
                        onClick = onProbe,
                        enabled = !state.isProbing && state.rawUrlInput.isNotBlank(),
                        modifier = Modifier.testTag("probe_link_btn")
                    ) {
                        if (state.isProbing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Outlined.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (state.isProbing) "Parsing..." else "Parse Link")
                    }
                }

                TextButton(
                    onClick = { showAdvancedHeaders = !showAdvancedHeaders },
                    modifier = Modifier.testTag("toggle_headers_btn")
                ) {
                    Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Headers")
                    Icon(
                        if (showAdvancedHeaders) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null
                    )
                }
            }

            AnimatedVisibility(visible = showAdvancedHeaders) {
                OutlinedTextField(
                    value = state.customHeadersText,
                    onValueChange = onHeadersChange,
                    label = { Text("Custom HTTP Headers (Key: Value per line)") },
                    placeholder = { Text("Referer: https://example.com\nCookie: session=abc") },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("draft_headers_input")
                )
            }

            if (!state.probeError.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = state.probeError,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Parsed metadata summary
            state.probeResult?.let { probe ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            BadgePill(
                                text = probe.packLabel,
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            BadgePill(
                                text = if (probe.supportsRange) "Multi-Thread Range" else "Single Stream",
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            )
                            if (probe.fileSize > 0L) {
                                BadgePill(
                                    text = FormatUtils.formatBytes(probe.fileSize),
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                        }
                        if (!probe.badgeNote.isNullOrBlank()) {
                            Text(
                                text = probe.badgeNote,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (probe.hasDrmWarning) {
                            Text(
                                text = "Warning: Stream reports DRM encryption which may not play after capture.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                // M3U8 variant selector
                if (probe.m3u8Streams.isNotEmpty()) {
                    Text("Stream Quality", style = MaterialTheme.typography.labelLarge)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        probe.m3u8Streams.forEach { stream ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectM3u8Stream(stream.url) }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = state.selectedM3u8StreamUrl == stream.url,
                                    onClick = { onSelectM3u8Stream(stream.url) }
                                )
                                Column {
                                    Text(stream.label, style = MaterialTheme.typography.bodyMedium)
                                    if (stream.codecs.isNotBlank()) {
                                        Text(
                                            stream.codecs,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Multi-file selector (ArXiv / HuggingFace)
                if (state.selectableFiles.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Select Files (${state.selectableFiles.count { it.selected }}/${state.selectableFiles.size})",
                            style = MaterialTheme.typography.labelLarge
                        )
                        Row {
                            TextButton(onClick = { onSelectAllFiles(true) }) { Text("All") }
                            TextButton(onClick = { onSelectAllFiles(false) }) { Text("None") }
                        }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        state.selectableFiles.forEach { file ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggleFile(file.fileId) }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = file.selected,
                                    onCheckedChange = { onToggleFile(file.fileId) }
                                )
                                Text(
                                    text = file.relativePath,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (file.size > 0L) {
                                    Text(
                                        text = FormatUtils.formatBytes(file.size),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (state.batchExpandedUrls.size <= 1) {
                OutlinedTextField(
                    value = state.fileNameInput,
                    onValueChange = onFileNameChange,
                    label = { Text("File Name (optional override)") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("draft_filename_input")
                )
            }

            Text("Category", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DownloadCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = cat == state.selectedCategory,
                        onClick = { onCategoryChange(cat) },
                        label = { Text(cat.label) }
                    )
                }
            }

            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Download Threads", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "${state.subworkerCount} workers",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = state.subworkerCount.toFloat(),
                    onValueChange = { onThreadsChange(it.roundToInt()) },
                    valueRange = 1f..64f
                )
            }

            Button(
                onClick = onStartDownload,
                enabled = state.rawUrlInput.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("start_download_btn")
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (state.batchExpandedUrls.size > 1) {
                        "Queue ${state.batchExpandedUrls.size} Downloads"
                    } else {
                        "Start Download"
                    }
                )
            }
        }
    }
}
