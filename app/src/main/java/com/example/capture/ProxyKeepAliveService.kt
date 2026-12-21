package com.example.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.LibreSaveApplication
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Lightweight foreground service that keeps the notification proxy alive 24/7.
 * It periodically flushes any queued notification events to the LibreSave server.
 */
class ProxyKeepAliveService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handler = Handler(Looper.getMainLooper())
    private val flushRunnable = object : Runnable {
        override fun run() {
            flushQueue()
            handler.postDelayed(this, FLUSH_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startForeground(NOTIF_ID, buildNotification())
        handler.post(flushRunnable)
        Log.i(TAG, "ProxyKeepAliveService started")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        startForeground(NOTIF_ID, buildNotification())
        flushQueue()
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(flushRunnable)
        scope.cancel()
        super.onDestroy()
        // Ask system to recreate; START_STICKY also does this, but be explicit.
        runCatching { start(applicationContext) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun flushQueue() {
        val app = applicationContext as? LibreSaveApplication ?: return
        scope.launch {
            runCatching { app.notificationProxyManager.flush() }
                .onFailure { Log.w(TAG, "flush failed", it) }
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = mgr.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Notification Proxy",
                    NotificationManager.IMPORTANCE_MIN
                ).apply {
                    description = "Keeps LibreSave notification proxy running 24/7"
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_SECRET
                }
                mgr.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("LibreSave proxy active")
            .setContentText("Forwarding phone notifications to your server")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val TAG = "LibreSaveProxy"
        private const val CHANNEL_ID = "libresave_proxy_keepalive"
        private const val NOTIF_ID = 21042
        private const val FLUSH_INTERVAL_MS = 5L * 60L * 1000L // 5 minutes

        fun start(context: Context) {
            val intent = Intent(context, ProxyKeepAliveService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not start keepalive service", e)
            }
        }
    }
}
