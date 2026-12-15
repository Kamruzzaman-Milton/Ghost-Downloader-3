package com.example.config

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class NameConflictPolicy(val label: String) {
    KEEP_BOTH("Keep Both"),
    OVERWRITE("Overwrite"),
    ASK("Ask Every Time")
}

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    DARK("Dark"),
    LIGHT("Light")
}

data class AppSettings(
    val maxTaskNum: Int = 3,
    val subworkerCount: Int = 8,
    val maxReassignSizeKb: Int = 512,
    val autoSpeedUp: Boolean = true,
    val isSpeedLimitEnabled: Boolean = false,
    val speedLimitationBytes: Long = 4L * 1024L * 1024L,
    val defaultUserAgent: String = DEFAULT_USER_AGENT,
    val proxyEnabled: Boolean = false,
    val proxyHost: String = "",
    val proxyPort: Int = 7890,
    val nameConflictPolicy: NameConflictPolicy = NameConflictPolicy.KEEP_BOTH,
    val githubMirrorEnabled: Boolean = true,
    val huggingFaceMirrorHost: String = "",
    val huggingFaceToken: String = "",
    val categoryAutoSort: Boolean = true,
    val downloadSubfolder: String = "GhostDownloader",
    val themeMode: ThemeMode = ThemeMode.DARK,
    val oobeCompleted: Boolean = false,
    val autoStartBrowserDownloads: Boolean = false
) {
    companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
    }
}

private val Context.configDataStore: DataStore<Preferences> by preferencesDataStore(name = "ghost_downloader_cfg")

class ConfigStore(private val context: Context) {
    private object Keys {
        val MAX_TASK_NUM = intPreferencesKey("max_task_num")
        val SUBWORKER_COUNT = intPreferencesKey("subworker_count")
        val MAX_REASSIGN_KB = intPreferencesKey("max_reassign_kb")
        val AUTO_SPEED_UP = booleanPreferencesKey("auto_speed_up")
        val SPEED_LIMIT_ENABLED = booleanPreferencesKey("speed_limit_enabled")
        val SPEED_LIMIT_BYTES = longPreferencesKey("speed_limit_bytes")
        val DEFAULT_UA = stringPreferencesKey("default_ua")
        val PROXY_ENABLED = booleanPreferencesKey("proxy_enabled")
        val PROXY_HOST = stringPreferencesKey("proxy_host")
        val PROXY_PORT = intPreferencesKey("proxy_port")
        val NAME_CONFLICT = stringPreferencesKey("name_conflict")
        val GITHUB_MIRROR = booleanPreferencesKey("github_mirror")
        val HF_MIRROR = stringPreferencesKey("hf_mirror")
        val HF_TOKEN = stringPreferencesKey("hf_token")
        val CATEGORY_AUTO_SORT = booleanPreferencesKey("category_auto_sort")
        val DOWNLOAD_SUBFOLDER = stringPreferencesKey("download_subfolder")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val OOBE_COMPLETED = booleanPreferencesKey("oobe_completed")
        val AUTO_START_BROWSER = booleanPreferencesKey("auto_start_browser_v2")
    }

    val settings: Flow<AppSettings> = context.configDataStore.data.map { prefs ->
        AppSettings(
            maxTaskNum = (prefs[Keys.MAX_TASK_NUM] ?: 3).coerceIn(1, 10),
            subworkerCount = (prefs[Keys.SUBWORKER_COUNT] ?: 8).coerceIn(1, 64),
            maxReassignSizeKb = (prefs[Keys.MAX_REASSIGN_KB] ?: 512).coerceIn(64, 4096),
            autoSpeedUp = prefs[Keys.AUTO_SPEED_UP] ?: true,
            isSpeedLimitEnabled = prefs[Keys.SPEED_LIMIT_ENABLED] ?: false,
            speedLimitationBytes = (prefs[Keys.SPEED_LIMIT_BYTES] ?: (4L * 1024L * 1024L)).coerceAtLeast(64L * 1024L),
            defaultUserAgent = prefs[Keys.DEFAULT_UA]?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_USER_AGENT,
            proxyEnabled = prefs[Keys.PROXY_ENABLED] ?: false,
            proxyHost = prefs[Keys.PROXY_HOST] ?: "",
            proxyPort = (prefs[Keys.PROXY_PORT] ?: 7890).coerceIn(1, 65535),
            nameConflictPolicy = runCatching {
                NameConflictPolicy.valueOf(prefs[Keys.NAME_CONFLICT] ?: NameConflictPolicy.KEEP_BOTH.name)
            }.getOrDefault(NameConflictPolicy.KEEP_BOTH),
            githubMirrorEnabled = prefs[Keys.GITHUB_MIRROR] ?: true,
            huggingFaceMirrorHost = prefs[Keys.HF_MIRROR] ?: "",
            huggingFaceToken = prefs[Keys.HF_TOKEN] ?: "",
            categoryAutoSort = prefs[Keys.CATEGORY_AUTO_SORT] ?: true,
            downloadSubfolder = prefs[Keys.DOWNLOAD_SUBFOLDER]?.takeIf { it.isNotBlank() } ?: "GhostDownloader",
            themeMode = runCatching {
                ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.name)
            }.getOrDefault(ThemeMode.DARK),
            oobeCompleted = prefs[Keys.OOBE_COMPLETED] ?: false,
            autoStartBrowserDownloads = prefs[Keys.AUTO_START_BROWSER] ?: false
        )
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.configDataStore.edit { prefs ->
            val current = AppSettings(
                maxTaskNum = (prefs[Keys.MAX_TASK_NUM] ?: 3).coerceIn(1, 10),
                subworkerCount = (prefs[Keys.SUBWORKER_COUNT] ?: 8).coerceIn(1, 64),
                maxReassignSizeKb = (prefs[Keys.MAX_REASSIGN_KB] ?: 512).coerceIn(64, 4096),
                autoSpeedUp = prefs[Keys.AUTO_SPEED_UP] ?: true,
                isSpeedLimitEnabled = prefs[Keys.SPEED_LIMIT_ENABLED] ?: false,
                speedLimitationBytes = (prefs[Keys.SPEED_LIMIT_BYTES] ?: (4L * 1024L * 1024L)).coerceAtLeast(64L * 1024L),
                defaultUserAgent = prefs[Keys.DEFAULT_UA]?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_USER_AGENT,
                proxyEnabled = prefs[Keys.PROXY_ENABLED] ?: false,
                proxyHost = prefs[Keys.PROXY_HOST] ?: "",
                proxyPort = (prefs[Keys.PROXY_PORT] ?: 7890).coerceIn(1, 65535),
                nameConflictPolicy = runCatching {
                    NameConflictPolicy.valueOf(prefs[Keys.NAME_CONFLICT] ?: NameConflictPolicy.KEEP_BOTH.name)
                }.getOrDefault(NameConflictPolicy.KEEP_BOTH),
                githubMirrorEnabled = prefs[Keys.GITHUB_MIRROR] ?: true,
                huggingFaceMirrorHost = prefs[Keys.HF_MIRROR] ?: "",
                huggingFaceToken = prefs[Keys.HF_TOKEN] ?: "",
                categoryAutoSort = prefs[Keys.CATEGORY_AUTO_SORT] ?: true,
                downloadSubfolder = prefs[Keys.DOWNLOAD_SUBFOLDER]?.takeIf { it.isNotBlank() } ?: "GhostDownloader",
                themeMode = runCatching {
                    ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.name)
                }.getOrDefault(ThemeMode.DARK),
                oobeCompleted = prefs[Keys.OOBE_COMPLETED] ?: false,
                autoStartBrowserDownloads = prefs[Keys.AUTO_START_BROWSER] ?: false
            )
            val next = transform(current)
            prefs[Keys.MAX_TASK_NUM] = next.maxTaskNum.coerceIn(1, 10)
            prefs[Keys.SUBWORKER_COUNT] = next.subworkerCount.coerceIn(1, 64)
            prefs[Keys.MAX_REASSIGN_KB] = next.maxReassignSizeKb.coerceIn(64, 4096)
            prefs[Keys.AUTO_SPEED_UP] = next.autoSpeedUp
            prefs[Keys.SPEED_LIMIT_ENABLED] = next.isSpeedLimitEnabled
            prefs[Keys.SPEED_LIMIT_BYTES] = next.speedLimitationBytes.coerceAtLeast(64L * 1024L)
            prefs[Keys.DEFAULT_UA] = next.defaultUserAgent
            prefs[Keys.PROXY_ENABLED] = next.proxyEnabled
            prefs[Keys.PROXY_HOST] = next.proxyHost
            prefs[Keys.PROXY_PORT] = next.proxyPort.coerceIn(1, 65535)
            prefs[Keys.NAME_CONFLICT] = next.nameConflictPolicy.name
            prefs[Keys.GITHUB_MIRROR] = next.githubMirrorEnabled
            prefs[Keys.HF_MIRROR] = next.huggingFaceMirrorHost
            prefs[Keys.HF_TOKEN] = next.huggingFaceToken
            prefs[Keys.CATEGORY_AUTO_SORT] = next.categoryAutoSort
            prefs[Keys.DOWNLOAD_SUBFOLDER] = next.downloadSubfolder
            prefs[Keys.THEME_MODE] = next.themeMode.name
            prefs[Keys.OOBE_COMPLETED] = next.oobeCompleted
            prefs[Keys.AUTO_START_BROWSER] = next.autoStartBrowserDownloads
        }
    }
}
