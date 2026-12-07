package com.example.notifications

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.LibreSaveApplication
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground dataSync service keeping GGUF model and GitHub APK downloads alive in background
 * with live MB/MB progress, speed, and a Cancel button in the notification shade.
 */
class DownloadForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = applicationContext as? LibreSaveApplication ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        val action = intent?.action ?: return START_NOT_STICKY
        val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return START_NOT_STICKY

        when (action) {
            ACTION_START_OR_UPDATE -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "Downloading..."
                val detail = intent.getStringExtra(EXTRA_DETAIL) ?: "Preparing..."
                val progress = intent.getIntExtra(EXTRA_PROGRESS, 0)
                val indeterminate = intent.getBooleanExtra(EXTRA_INDETERMINATE, true)

                activeTasks[taskId] = TaskSnapshot(taskId, title, detail, progress, indeterminate)
                val snap = activeTasks[taskId]!!
                val notification = app.notificationCenter.buildDownloadProgressNotification(
                    taskId = snap.taskId,
                    title = snap.title,
                    detail = snap.detail,
                    progressPercent = snap.progress,
                    indeterminate = snap.indeterminate
                )
                if (!isForegroundRunning) {
                    isForegroundRunning = true
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(
                            LibreSaveNotificationCenter.NOTIF_ID_DOWNLOAD_FG,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                        )
                    } else {
                        startForeground(LibreSaveNotificationCenter.NOTIF_ID_DOWNLOAD_FG, notification)
                    }
                } else {
                    runCatching {
                        NotificationManagerCompat.from(this).notify(
                            LibreSaveNotificationCenter.NOTIF_ID_DOWNLOAD_FG,
                            notification
                        )
                    }
                }
            }

            ACTION_FINISH_TASK -> {
                activeTasks.remove(taskId)
                val next = activeTasks.values.firstOrNull()
                if (next != null) {
                    val notification = app.notificationCenter.buildDownloadProgressNotification(
                        taskId = next.taskId,
                        title = next.title,
                        detail = next.detail,
                        progressPercent = next.progress,
                        indeterminate = next.indeterminate
                    )
                    runCatching {
                        NotificationManagerCompat.from(this).notify(
                            LibreSaveNotificationCenter.NOTIF_ID_DOWNLOAD_FG,
                            notification
                        )
                    }
                } else {
                    isForegroundRunning = false
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isForegroundRunning = false
        activeTasks.clear()
        super.onDestroy()
    }

    private data class TaskSnapshot(
        val taskId: String,
        val title: String,
        val detail: String,
        val progress: Int,
        val indeterminate: Boolean
    )

    companion object {
        const val TASK_APK_UPDATE = "__apk_update__"
        private const val ACTION_START_OR_UPDATE = "com.example.action.DOWNLOAD_UPDATE"
        private const val ACTION_FINISH_TASK = "com.example.action.DOWNLOAD_FINISH"
        private const val EXTRA_TASK_ID = "task_id"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_DETAIL = "detail"
        private const val EXTRA_PROGRESS = "progress"
        private const val EXTRA_INDETERMINATE = "indeterminate"

        private val activeTasks = ConcurrentHashMap<String, TaskSnapshot>()
        @Volatile
        private var isForegroundRunning = false

        fun updateProgress(
            context: Context,
            taskId: String,
            title: String,
            detail: String,
            progressPercent: Int,
            indeterminate: Boolean
        ) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_TASK_ID, taskId)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DETAIL, detail)
                putExtra(EXTRA_PROGRESS, progressPercent)
                putExtra(EXTRA_INDETERMINATE, indeterminate)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun finishTask(context: Context, taskId: String) {
            if (!activeTasks.containsKey(taskId) && !isForegroundRunning) return
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_FINISH_TASK
                putExtra(EXTRA_TASK_ID, taskId)
            }
            runCatching {
                context.startService(intent)
            }
        }

        fun formatProgressDetail(
            downloadedBytes: Long,
            totalBytes: Long,
            bytesPerSec: Double,
            fallbackStage: String
        ): String {
            if (downloadedBytes <= 0L) return fallbackStage
            val dlMb = downloadedBytes / (1024.0 * 1024.0)
            val speedStr = if (bytesPerSec > 50_000.0) {
                String.format(Locale.US, " · %.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
            } else {
                ""
            }
            return if (totalBytes > 0L) {
                val totMb = totalBytes / (1024.0 * 1024.0)
                val pct = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                String.format(Locale.US, "%.1f / %.1f MB (%d%%)%s", dlMb, totMb, pct, speedStr)
            } else {
                String.format(Locale.US, "%.1f MB%s", dlMb, speedStr)
            }
        }
    }
}
