package com.example.engine

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.GhostApplication
import com.example.MainActivity
import com.example.R
import com.example.models.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as GhostApplication
        when (intent?.action) {
            ACTION_STOP -> {
                monitorJob?.cancel()
                monitorJob = null
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID_ACTIVE) }
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_ALL -> {
                monitorJob?.cancel()
                monitorJob = null
                app.engine.pauseAll()
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID_ACTIVE) }
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                if (!startForegroundCompat("Starting downloads...", 0, 0L)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startMonitoring(app)
            }
        }
        return START_STICKY
    }

    private fun startMonitoring(app: GhostApplication) {
        if (monitorJob?.isActive == true) return
        val nm = getSystemService(NotificationManager::class.java)
        monitorJob = serviceScope.launch {
            launch {
                combine(app.engine.runtimeMetrics, app.engine.totalSpeedBytesPerSec) { metrics, totalSpeed ->
                    metrics to totalSpeed
                }.collect { (metrics, totalSpeed) ->
                    val count = metrics.size
                    if (count > 0) {
                        val text = "$count active · ${FormatUtils.formatSpeed(totalSpeed)}"
                        runCatching { nm.notify(NOTIFICATION_ID_ACTIVE, buildActiveNotification(text, count)) }
                    }
                }
            }
            launch {
                app.engine.events.collect { event ->
                    when (event) {
                        is EngineEvent.TaskCompleted -> {
                            notifyEvent("Download Complete", event.taskName, event.taskId.hashCode())
                        }
                        is EngineEvent.TaskFailed -> {
                            notifyEvent("Download Failed", "${event.taskName}: ${event.message}", event.taskName.hashCode())
                        }
                    }
                }
            }
        }
    }

    private fun startForegroundCompat(text: String, activeCount: Int, speed: Long): Boolean {
        return runCatching {
            val notification = buildActiveNotification(
                if (speed > 0L) "$activeCount active · ${FormatUtils.formatSpeed(speed)}" else text,
                activeCount
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID_ACTIVE,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID_ACTIVE, notification)
            }
            true
        }.getOrDefault(false)
    }

    private fun buildActiveNotification(contentText: String, activeCount: Int) = run {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pauseAllIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DownloadForegroundService::class.java).apply { action = ACTION_PAUSE_ALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        NotificationCompat.Builder(this, CHANNEL_ACTIVE)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Pause All", pauseAllIntent)
            .setProgress(0, 0, activeCount == 0)
            .build()
    }

    private fun notifyEvent(title: String, body: String, notifId: Int) {
        val openIntent = PendingIntent.getActivity(
            this,
            notifId,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val nm = getSystemService(NotificationManager::class.java)
        val notification = NotificationCompat.Builder(this, CHANNEL_COMPLETE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        runCatching { nm.notify(notifId, notification) }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ACTIVE = "ghost_active_downloads"
        const val CHANNEL_COMPLETE = "ghost_completed_downloads"
        const val NOTIFICATION_ID_ACTIVE = 1001
        const val ACTION_START = "com.example.action.START_SERVICE"
        const val ACTION_STOP = "com.example.action.STOP_SERVICE"
        const val ACTION_PAUSE_ALL = "com.example.action.PAUSE_ALL"
    }
}
