package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.capture.ExternalDownloaderDiagnostics
import com.example.config.AppSettings
import com.example.config.NameConflictPolicy
import com.example.config.ThemeMode
import com.example.models.FormatUtils
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: AppSettings,
    diagnostics: ExternalDownloaderDiagnostics,
    lastCrashLog: String,
    onClearCrashLog: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onRefreshDiagnostics: () -> Unit,
    onTestCaptureIntent: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Browser & Quetta External Downloader verification card
            SettingsGroupCard(
                title = "Browser & Quetta Integration",
                icon = Icons.Outlined.Public
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (diagnostics.quettaCompatible) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = if (diagnostics.quettaCompatible) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (diagnostics.quettaCompatible) {
                                "Quetta External Downloader Ready"
                            } else {
                                "Intent Filter Needs Attention"
                            },
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "${diagnostics.resolvedComponent} · priority=${diagnostics.filterPriority} · host=* (${diagnostics.hasHostWildcard}) · browserFlag=${diagnostics.flaggedAsBrowser}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                SwitchSettingRow(
                    title = "Auto-start In-App Browser Downloads",
                    subtitle = "Off: open confirmation popup first. Quetta & extension links open the floating popup over Quetta.",
                    checked = settings.autoStartBrowserDownloads,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(autoStartBrowserDownloads = checked) } }
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onTestCaptureIntent,
                        modifier = Modifier.testTag("test_capture_intent_btn")
                    ) {
                        Text("Test External Link Capture")
                    }
                    OutlinedButton(
                        onClick = onRefreshDiagnostics,
                        modifier = Modifier.testTag("refresh_diag_btn")
                    ) {
                        Text("Re-check")
                    }
                }
            }

            if (lastCrashLog.isNotBlank()) {
                SettingsGroupCard(
                    title = "Last Crash Log",
                    icon = Icons.Outlined.WarningAmber
                ) {
                    Text(
                        text = lastCrashLog.take(1200),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { clipboard.setText(AnnotatedString(lastCrashLog)) },
                            modifier = Modifier.testTag("copy_crash_log_btn")
                        ) {
                            Text("Copy")
                        }
                        OutlinedButton(
                            onClick = onClearCrashLog,
                            modifier = Modifier.testTag("clear_crash_log_btn")
                        ) {
                            Text("Clear")
                        }
                    }
                }
            }

            // Download Engine settings
            SettingsGroupCard(
                title = "Download Engine",
                icon = Icons.Outlined.Speed
            ) {
                SliderSettingRow(
                    title = "Max Concurrent Tasks",
                    valueLabel = "${settings.maxTaskNum} tasks",
                    value = settings.maxTaskNum.toFloat(),
                    range = 1f..10f,
                    steps = 8,
                    onValueChange = { v -> onUpdateSettings { it.copy(maxTaskNum = v.roundToInt()) } }
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                SliderSettingRow(
                    title = "Default Threads Per Task",
                    valueLabel = "${settings.subworkerCount} workers",
                    value = settings.subworkerCount.toFloat(),
                    range = 1f..64f,
                    onValueChange = { v -> onUpdateSettings { it.copy(subworkerCount = v.roundToInt()) } }
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                SliderSettingRow(
                    title = "Dynamic Chunk Steal Threshold",
                    valueLabel = "${settings.maxReassignSizeKb} KB",
                    value = settings.maxReassignSizeKb.toFloat(),
                    range = 64f..4096f,
                    onValueChange = { v ->
                        val snapped = ((v / 64f).roundToInt() * 64).coerceIn(64, 4096)
                        onUpdateSettings { it.copy(maxReassignSizeKb = snapped) }
                    }
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                SwitchSettingRow(
                    title = "Auto Speed-Up (Turbo Multi-TCP)",
                    subtitle = "Open parallel TCP streams + rebalance stalled chunks across workers",
                    checked = settings.autoSpeedUp,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(autoSpeedUp = checked) } }
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                SwitchSettingRow(
                    title = "Global Bandwidth Limit",
                    subtitle = if (settings.isSpeedLimitEnabled) {
                        "Capped at ${FormatUtils.formatSpeed(settings.speedLimitationBytes)}"
                    } else "Unlimited speed",
                    checked = settings.isSpeedLimitEnabled,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(isSpeedLimitEnabled = checked) } }
                )
                if (settings.isSpeedLimitEnabled) {
                    val mbps = (settings.speedLimitationBytes / (1024f * 1024f)).coerceIn(0.5f, 50f)
                    SliderSettingRow(
                        title = "Speed Cap",
                        valueLabel = String.format("%.1f MB/s", mbps),
                        value = mbps,
                        range = 0.5f..50f,
                        onValueChange = { v ->
                            val bytes = (v * 1024f * 1024f).toLong().coerceAtLeast(256L * 1024L)
                            onUpdateSettings { it.copy(speedLimitationBytes = bytes) }
                        }
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                Text("Name Conflict Policy", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NameConflictPolicy.entries.forEach { policy ->
                        FilterChip(
                            selected = settings.nameConflictPolicy == policy,
                            onClick = { onUpdateSettings { it.copy(nameConflictPolicy = policy) } },
                            label = { Text(policy.label) }
                        )
                    }
                }
            }

            // Feature Packs & Mirrors
            SettingsGroupCard(
                title = "Feature Packs & Mirrors",
                icon = Icons.Outlined.Hub
            ) {
                SwitchSettingRow(
                    title = "GitHub Mirror Acceleration",
                    subtitle = "Race ghfast.top, gh-proxy.com, and direct GitHub on probe",
                    checked = settings.githubMirrorEnabled,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(githubMirrorEnabled = checked) } }
                )

                Spacer(Modifier.height(10.dp))

                OutlinedTextField(
                    value = settings.huggingFaceMirrorHost,
                    onValueChange = { host -> onUpdateSettings { it.copy(huggingFaceMirrorHost = host) } },
                    label = { Text("HuggingFace Mirror Host (optional)") },
                    placeholder = { Text("https://hf-mirror.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(10.dp))

                OutlinedTextField(
                    value = settings.huggingFaceToken,
                    onValueChange = { token -> onUpdateSettings { it.copy(huggingFaceToken = token) } },
                    label = { Text("HuggingFace Access Token (optional)") },
                    placeholder = { Text("hf_...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(10.dp))

                OutlinedTextField(
                    value = settings.defaultUserAgent,
                    onValueChange = { ua -> onUpdateSettings { it.copy(defaultUserAgent = ua) } },
                    label = { Text("Default User-Agent") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(10.dp))

                SwitchSettingRow(
                    title = "HTTP Proxy",
                    subtitle = if (settings.proxyEnabled && settings.proxyHost.isNotBlank()) {
                        "${settings.proxyHost}:${settings.proxyPort}"
                    } else "Direct connection",
                    checked = settings.proxyEnabled,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(proxyEnabled = checked) } }
                )

                if (settings.proxyEnabled) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = settings.proxyHost,
                            onValueChange = { host -> onUpdateSettings { it.copy(proxyHost = host) } },
                            label = { Text("Proxy Host") },
                            placeholder = { Text("127.0.0.1") },
                            singleLine = true,
                            modifier = Modifier.weight(2f)
                        )
                        OutlinedTextField(
                            value = settings.proxyPort.toString(),
                            onValueChange = { portStr ->
                                portStr.toIntOrNull()?.let { p ->
                                    onUpdateSettings { it.copy(proxyPort = p.coerceIn(1, 65535)) }
                                }
                            },
                            label = { Text("Port") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Storage & Categories
            SettingsGroupCard(
                title = "Storage & Categories",
                icon = Icons.Outlined.FolderCopy
            ) {
                SwitchSettingRow(
                    title = "Auto-Sort by File Category",
                    subtitle = "Organize exports into Video, Audio, Documents, Archives, Programs",
                    checked = settings.categoryAutoSort,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(categoryAutoSort = checked) } }
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = settings.downloadSubfolder,
                    onValueChange = { sub -> onUpdateSettings { it.copy(downloadSubfolder = sub) } },
                    label = { Text("Public Downloads Subfolder") },
                    supportingText = { Text("Saved under Downloads/${settings.downloadSubfolder.ifBlank { "GhostDownloader" }}") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Appearance & About
            SettingsGroupCard(
                title = "Appearance & About",
                icon = Icons.Outlined.Palette
            ) {
                Text("Theme Mode", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { onUpdateSettings { it.copy(themeMode = mode) } },
                            label = { Text(mode.label) }
                        )
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Ghost Downloader ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Multi-threaded Engine · Feature Packs · GPL v3.0",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Outlined.Bolt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                "v${BuildConfig.VERSION_NAME}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(80.dp))
        }
    }
}

@Composable
private fun SettingsGroupCard(
    title: String,
    icon: ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SliderSettingRow(
    title: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(valueLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps
        )
    }
}
