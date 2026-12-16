package com.example.ui.components

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.models.DownloadCategory
import com.example.models.FormatUtils

@Composable
fun FileNameAndExtensionEditor(
    fileName: String,
    selectedCategory: DownloadCategory,
    onFileNameChange: (String) -> Unit,
    tagPrefix: String,
    modifier: Modifier = Modifier
) {
    val (stem, currentExt) = FormatUtils.splitFileName(fileName)
    val needsMediaHint = currentExt in setOf("m3u8", "m3u", "ts", "mpd", "bin", "") ||
        FormatUtils.isLikelyNonFileExtension(currentExt)

    val presets = if (selectedCategory == DownloadCategory.VIDEO || currentExt in setOf("m3u8", "m3u", "ts", "mpd", "mp4", "mkv", "3gp", "webm", "mov", "avi", "flv", "m4v")) {
        FormatUtils.VIDEO_EXTENSION_PRESETS + FormatUtils.GENERAL_EXTENSION_PRESETS
    } else {
        FormatUtils.VIDEO_EXTENSION_PRESETS + FormatUtils.GENERAL_EXTENSION_PRESETS
    }.distinct()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = stem,
                onValueChange = { newStem ->
                    val cleanedStem = newStem.replace("\n", "")
                    val combined = if (currentExt.isNotEmpty()) "$cleanedStem.$currentExt" else cleanedStem
                    onFileNameChange(combined)
                },
                label = { Text("File Name") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("${tagPrefix}_filename_input")
            )

            OutlinedTextField(
                value = currentExt,
                onValueChange = { newExt ->
                    val clean = newExt
                        .trim()
                        .trimStart('.')
                        .replace(Regex("[^A-Za-z0-9]"), "")
                        .take(10)
                        .lowercase()
                    val safeStem = stem.ifBlank { "download" }
                    val combined = if (clean.isEmpty()) safeStem else "$safeStem.$clean"
                    onFileNameChange(combined)
                },
                label = { Text("Ext") },
                prefix = { Text(".") },
                placeholder = { Text("mp4") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .width(106.dp)
                    .testTag("${tagPrefix}_extension_input")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Movie,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "Quick Format Presets",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = if (currentExt.isNotEmpty()) ".${currentExt.uppercase()} · ${selectedCategory.label}" else selectedCategory.label,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }

        if (needsMediaHint) {
            Text(
                text = "Tap MP4, MKV, or 3GP below so media players can open it directly.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            presets.forEach { preset ->
                val selected = currentExt.equals(preset, ignoreCase = true)
                FilterChip(
                    selected = selected,
                    onClick = {
                        onFileNameChange(FormatUtils.replaceExtension(fileName, preset))
                    },
                    label = {
                        Text(
                            text = ".${preset.uppercase()}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    modifier = Modifier.testTag("${tagPrefix}_ext_chip_$preset")
                )
            }
        }
    }
}
