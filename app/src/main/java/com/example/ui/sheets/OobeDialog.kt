package com.example.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlin.math.roundToInt

@Composable
fun OobeDialog(
    initialThreads: Int,
    initialMaxTasks: Int,
    initialCategorySort: Boolean,
    onComplete: (threads: Int, maxTasks: Int, categorySort: Boolean) -> Unit
) {
    var threads by remember { mutableIntStateOf(initialThreads) }
    var maxTasks by remember { mutableIntStateOf(initialMaxTasks) }
    var categorySort by remember { mutableStateOf(initialCategorySort) }

    Dialog(onDismissRequest = { onComplete(threads, maxTasks, categorySort) }) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Welcome to Ghost Downloader",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = "Multi-threaded Range engine, GitHub/HuggingFace/ArXiv packs, live HLS recording, and direct Quetta Browser external downloader capture.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Threads per file", style = MaterialTheme.typography.labelLarge)
                        Text("$threads", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = threads.toFloat(),
                        onValueChange = { threads = it.roundToInt().coerceIn(1, 64) },
                        valueRange = 1f..32f
                    )
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Concurrent tasks", style = MaterialTheme.typography.labelLarge)
                        Text("$maxTasks", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = maxTasks.toFloat(),
                        onValueChange = { maxTasks = it.roundToInt().coerceIn(1, 10) },
                        valueRange = 1f..6f,
                        steps = 4
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-sort into categories", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Downloads/GhostDownloader/<Category>",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = categorySort, onCheckedChange = { categorySort = it })
                }

                Spacer(Modifier.height(4.dp))

                Button(
                    onClick = { onComplete(threads, maxTasks, categorySort) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("oobe_finish_btn")
                ) {
                    Text("Get Started")
                }
            }
        }
    }
}
