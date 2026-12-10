package com.example.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.example.LibreSaveApplication
import com.example.data.model.SubscriptionStatus
import com.example.data.model.TxType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles inline quick actions from LibreSave notifications:
 * - Cancel active GGUF or APK download
 * - Mark a subscription/trial as Cancelled
 * - Reclassify a live-captured transaction as Non-Expense / Transfer
 */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? LibreSaveApplication ?: return
        val action = intent.action ?: return

        when (action) {
            ACTION_CANCEL_DOWNLOAD -> {
                val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return
                if (taskId == DownloadForegroundService.TASK_APK_UPDATE) {
                    app.appUpdateManager.cancelDownload()
                } else {
                    app.localModelManager.cancelDownload(taskId)
                }
                DownloadForegroundService.finishTask(context, taskId)
            }

            ACTION_MARK_SUB_CANCELLED -> {
                val subId = intent.getLongExtra(EXTRA_SUB_ID, -1L)
                val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, -1)
                if (subId <= 0L) return
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        app.ledgerRepository.updateSubscriptionStatus(
                            id = subId,
                            status = SubscriptionStatus.CANCELLED,
                            auditSource = "NOTIFICATION_ACTION"
                        )
                        if (notifId > 0) {
                            NotificationManagerCompat.from(context).cancel(notifId)
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_MARK_TX_NON_EXPENSE -> {
                val txId = intent.getLongExtra(EXTRA_TX_ID, -1L)
                val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, -1)
                if (txId <= 0L) return
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        app.ledgerRepository.updateTransactionTypeAndCategory(
                            id = txId,
                            txType = TxType.NON_EXPENSE,
                            categoryId = "transfer",
                            auditSource = "NOTIFICATION_ACTION"
                        )
                        if (notifId > 0) {
                            NotificationManagerCompat.from(context).cancel(notifId)
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_CANCEL_DOWNLOAD = "com.example.action.NOTIF_CANCEL_DOWNLOAD"
        const val ACTION_MARK_SUB_CANCELLED = "com.example.action.NOTIF_MARK_SUB_CANCELLED"
        const val ACTION_MARK_TX_NON_EXPENSE = "com.example.action.NOTIF_MARK_TX_NON_EXPENSE"

        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_SUB_ID = "sub_id"
        const val EXTRA_TX_ID = "tx_id"
        const val EXTRA_NOTIF_ID = "notif_id"
    }
}
