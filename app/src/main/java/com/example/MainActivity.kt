package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.capture.IntentCaptureExtractor
import com.example.ui.MainViewModel
import com.example.ui.screens.BrowserScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TasksScreen
import com.example.ui.sheets.AddTaskSheet
import com.example.ui.sheets.OobeDialog
import com.example.ui.sheets.TaskDetailSheet
import com.example.ui.theme.GhostDownloaderTheme

enum class AppTab(val route: String, val labelRes: Int) {
    TASKS("tasks", R.string.nav_tasks),
    BROWSER("browser", R.string.nav_browser),
    SETTINGS("settings", R.string.nav_settings)
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        handleForwardedUrl(intent)

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            GhostDownloaderTheme(themeMode = settings.themeMode) {
                GhostDownloaderApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleForwardedUrl(intent)
    }

    private fun handleForwardedUrl(intent: Intent?) {
        val captured = IntentCaptureExtractor.extract(this, intent) ?: return
        intent?.action = Intent.ACTION_MAIN
        intent?.data = null
        intent?.removeExtra(IntentCaptureExtractor.EXTRA_CAPTURED_URL)
        val app = application as GhostApplication
        app.emitCapturedIntent(captured)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GhostDownloaderApp(viewModel: MainViewModel) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val allTasks by viewModel.allTasks.collectAsStateWithLifecycle()
    val filteredTasks by viewModel.filteredTasks.collectAsStateWithLifecycle()
    val runtimeMetrics by viewModel.runtimeMetrics.collectAsStateWithLifecycle()
    val totalSpeed by viewModel.totalSpeed.collectAsStateWithLifecycle()
    val selectedFilter by viewModel.selectedFilter.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val draftState by viewModel.draftState.collectAsStateWithLifecycle()
    val inspectedTaskId by viewModel.inspectedTaskId.collectAsStateWithLifecycle()
    val checksumState by viewModel.checksumState.collectAsStateWithLifecycle()
    val diagnostics by viewModel.diagnostics.collectAsStateWithLifecycle()
    val lastCrashLog by viewModel.lastCrashLog.collectAsStateWithLifecycle()
    val browserUrl by viewModel.browserUrl.collectAsStateWithLifecycle()
    val pendingBrowserNavigateUrl by viewModel.pendingBrowserNavigateUrl.collectAsStateWithLifecycle()
    val sniffedMedia by viewModel.sniffedMedia.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(AppTab.TASKS) }
    var deletePromptTaskId by remember { mutableStateOf<String?>(null) }
    var deleteLocalFileAlso by remember { mutableStateOf(true) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.toastMessages.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    if (!settings.oobeCompleted && !draftState.isOpen && allTasks.isEmpty()) {
        OobeDialog(
            initialThreads = settings.subworkerCount,
            initialMaxTasks = settings.maxTaskNum,
            initialCategorySort = settings.categoryAutoSort,
            onComplete = { t, m, c -> viewModel.completeOobe(t, m, c) }
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 680.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                if (currentTab != AppTab.BROWSER) {
                    TopAppBar(
                        title = {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleLarge
                            )
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background
                        )
                    )
                }
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = when (tab) {
                                            AppTab.TASKS -> if (selected) Icons.Filled.Download else Icons.Outlined.Download
                                            AppTab.BROWSER -> if (selected) Icons.Filled.Public else Icons.Outlined.Public
                                            AppTab.SETTINGS -> if (selected) Icons.Filled.Settings else Icons.Outlined.Settings
                                        },
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("nav_${tab.route}")
                            )
                        }
                    }
                }
            },
            floatingActionButton = {
                if (currentTab == AppTab.TASKS) {
                    FloatingActionButton(
                        onClick = { viewModel.openEmptyDraft() },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.testTag("fab_new_download")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.new_download))
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = when (tab) {
                                            AppTab.TASKS -> if (selected) Icons.Filled.Download else Icons.Outlined.Download
                                            AppTab.BROWSER -> if (selected) Icons.Filled.Public else Icons.Outlined.Public
                                            AppTab.SETTINGS -> if (selected) Icons.Filled.Settings else Icons.Outlined.Settings
                                        },
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("rail_${tab.route}")
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    when (currentTab) {
                        AppTab.TASKS -> {
                            TasksScreen(
                                tasks = filteredTasks,
                                allTasksCount = allTasks.size,
                                runtimeMetrics = runtimeMetrics,
                                totalSpeedBytesPerSec = totalSpeed,
                                selectedFilter = selectedFilter,
                                searchQuery = searchQuery,
                                onSelectFilter = viewModel::setFilter,
                                onSearchQueryChange = viewModel::setSearchQuery,
                                onOpenNewDownload = viewModel::openEmptyDraft,
                                onPasteAndOpen = { link -> viewModel.openDraftWithUrl(link, autoProbe = true) },
                                onInspectTask = viewModel::openTaskDetail,
                                onPauseTask = viewModel::pauseTask,
                                onResumeTask = viewModel::resumeTask,
                                onStopLive = viewModel::stopLiveRecording,
                                onDeleteTask = { id ->
                                    deleteLocalFileAlso = true
                                    deletePromptTaskId = id
                                },
                                onPauseAll = viewModel::pauseAll,
                                onResumeAll = viewModel::resumeAll,
                                onClearCompleted = viewModel::clearCompleted
                            )
                        }
                        AppTab.BROWSER -> {
                            BrowserScreen(
                                currentUrl = browserUrl,
                                pendingNavigateUrl = pendingBrowserNavigateUrl,
                                webViewState = viewModel.browserWebViewState,
                                sniffedMedia = sniffedMedia,
                                onConsumePendingNavigate = viewModel::consumePendingBrowserNavigate,
                                onUrlUpdated = viewModel::updateBrowserUrl,
                                onMediaSniffed = viewModel::recordSniffedMedia,
                                onClearSniffedMedia = viewModel::clearSniffedMedia,
                                onDownloadSniffed = { item, autoStart ->
                                    viewModel.downloadFromBrowser(
                                        url = item.url,
                                        suggestedName = null,
                                        headers = item.headers,
                                        autoStart = autoStart
                                    )
                                },
                                onCapturedExternalLink = { dlUrl, guessedName, headers ->
                                    viewModel.downloadFromBrowser(
                                        url = dlUrl,
                                        suggestedName = guessedName,
                                        headers = headers,
                                        autoStart = true
                                    )
                                },
                                onNavigateBackToTasks = { currentTab = AppTab.TASKS }
                            )
                        }
                        AppTab.SETTINGS -> {
                            SettingsScreen(
                                settings = settings,
                                diagnostics = diagnostics,
                                lastCrashLog = lastCrashLog,
                                onClearCrashLog = viewModel::clearLastCrashLog,
                                onUpdateSettings = viewModel::updateSettings,
                                onRefreshDiagnostics = viewModel::refreshDiagnostics,
                                onTestCaptureIntent = {
                                    val testIntent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(
                                            Uri.parse("https://github.com/XiaoYouChR/Ghost-Downloader-3/archive/refs/heads/main.zip"),
                                            "*/*"
                                        )
                                        setPackage(context.packageName)
                                        addCategory(Intent.CATEGORY_DEFAULT)
                                        addCategory(Intent.CATEGORY_BROWSABLE)
                                    }
                                    runCatching { context.startActivity(testIntent) }.onFailure {
                                        Toast.makeText(context, "Intent test failed: ${it.message}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    AddTaskSheet(
        state = draftState,
        onDismiss = viewModel::closeDraft,
        onUrlChange = viewModel::updateDraftInput,
        onReplaceFromClipboard = viewModel::replaceDraftFromClipboard,
        onHeadersChange = viewModel::updateDraftHeaders,
        onFileNameChange = viewModel::updateDraftFileName,
        onCategoryChange = viewModel::updateDraftCategory,
        onThreadsChange = viewModel::updateDraftThreads,
        onSelectM3u8Stream = viewModel::selectM3u8Stream,
        onToggleFile = viewModel::toggleDraftFileSelection,
        onSelectAllFiles = viewModel::selectAllDraftFiles,
        onProbe = viewModel::probeDraftUrl,
        onStartDownload = viewModel::startDraftDownload
    )

    val inspectedTask = allTasks.firstOrNull { it.taskId == inspectedTaskId }
    TaskDetailSheet(
        task = inspectedTask,
        metrics = inspectedTask?.let { runtimeMetrics[it.taskId] },
        checksumState = checksumState,
        onDismiss = viewModel::closeTaskDetail,
        onRelink = viewModel::relinkTask,
        onOpenInBrowser = { targetUrl ->
            viewModel.openUrlInBrowser(targetUrl)
            currentTab = AppTab.BROWSER
        },
        onSelectChecksumAlgo = viewModel::updateChecksumAlgorithm,
        onExpectedHashChange = viewModel::updateExpectedChecksum,
        onComputeChecksum = viewModel::computeTaskChecksum
    )

    deletePromptTaskId?.let { taskId ->
        val taskName = allTasks.firstOrNull { it.taskId == taskId }?.name ?: "this task"
        AlertDialog(
            onDismissRequest = { deletePromptTaskId = null },
            title = { Text("Remove Download") },
            text = {
                androidx.compose.foundation.layout.Column {
                    Text("Remove \"$taskName\" from your list?")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = deleteLocalFileAlso,
                            onCheckedChange = { deleteLocalFileAlso = it }
                        )
                        Text("Also delete local partial/downloaded file")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteTask(taskId, deleteLocalFileAlso)
                        deletePromptTaskId = null
                    },
                    modifier = Modifier.testTag("confirm_delete_btn")
                ) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletePromptTaskId = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}
