package com.example.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Restarts the notification proxy keepalive service after reboot so the
 * Moto G32 keeps forwarding notifications 24/7 without manual intervention.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (
            action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            Log.i("LibreSaveProxy", "BootReceiver starting keepalive after $action")
            ProxyKeepAliveService.start(context.applicationContext)
        }
    }
}
