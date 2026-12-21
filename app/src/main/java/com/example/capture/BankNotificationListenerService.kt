package com.example.capture

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.LibreSaveApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class BankNotificationListenerService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        // When the listener is (re)connected by the system, flush any queued proxy events.
        val app = applicationContext as? LibreSaveApplication ?: return
        ProxyKeepAliveService.start(app)
        scope.launch {
            runCatching { app.notificationProxyManager.flush() }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return

        // Skip our own ongoing foreground notification to avoid infinite loops/noise.
        if (pkg == packageName && sbn.isOngoing) return

        val notification = sbn.notification ?: return
        val extras = notification.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty().trim()

        val isEmpty = title.isBlank() && text.isBlank() && bigText.isBlank() && subText.isBlank()
        if (isEmpty) return

        val app = applicationContext as? LibreSaveApplication ?: return
        val postTime = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        val appLabel = resolveAppLabel(pkg)

        // 24/7 real-time proxy: capture ALL notifications and forward to the server.
        scope.launch {
            runCatching {
                val payload = NotificationProxyManager.buildPayload(
                    deviceId = app.notificationProxyManager.deviceId(),
                    packageName = pkg,
                    appLabel = appLabel,
                    title = title,
                    text = text,
                    bigText = bigText,
                    subText = subText,
                    timestampMillis = postTime,
                    notificationKey = sbn.key ?: "${pkg}:${sbn.id}:${postTime}"
                )
                app.notificationProxyManager.enqueueAndFlush(payload)
            }
        }

        // Existing LibreSave bank-capture flow (kept intact).
        if (pkg == packageName) return
        scope.launch {
            val settings = app.settingsRepository.getSettingsOnce()
            if (!settings.autoCaptureNotifications) return@launch

            // If user picked specific banking/SMS packages, enforce that allowlist;
            // otherwise smart-filter using BankAlertParser on any incoming alert.
            val watched = settings.watchedPackages
            if (watched.isNotEmpty() && pkg !in watched) return@launch

            app.alertIngestionManager.ingest(
                sourceType = "NOTIFICATION",
                sourceOrigin = pkg,
                title = title,
                body = bigText.ifBlank { text },
                timestampMillis = postTime
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        // Ask the keepalive service to stay around; the system will rebind the listener as needed.
        runCatching { ProxyKeepAliveService.start(applicationContext) }
    }

    private fun resolveAppLabel(packageName: String): String {
        return try {
            val pm = applicationContext.packageManager
            val ai = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(ai)?.toString()?.trim().orEmpty().ifBlank { packageName }
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        } catch (_: Exception) {
            packageName
        }
    }

    companion object {
        fun isEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val component = ComponentName(context, BankNotificationListenerService::class.java)
            return flat.split(":").any {
                it.equals(component.flattenToString(), ignoreCase = true) ||
                    it.equals(component.flattenToShortString(), ignoreCase = true)
            }
        }

        fun openSettingsIntent(): Intent =
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
