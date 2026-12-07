package com.example.capture

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val body = bigText.ifBlank { text }
        if (body.isBlank()) return

        val app = applicationContext as? LibreSaveApplication ?: return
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
                body = body,
                timestampMillis = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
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
