package com.example.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.model.SubscriptionEntity
import com.example.data.model.TxType
import com.example.data.prefs.AppSettingsRepository
import com.example.updater.AppUpdateManager
import com.example.updater.GitHubReleaseInfo
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

/**
 * Unified 5-channel notification center for LibreSave:
 * 1. libresave_downloads      (LOW, silent progress for GGUF models & APK updates)
 * 2. libresave_transactions   (DEFAULT, live captured bank alerts with quick "Not Expense" action)
 * 3. libresave_budget_subs    (HIGH, monthly cap 80%/100% warnings + trial/subscription renewals)
 * 4. libresave_updates        (DEFAULT, GitHub release updates)
 * 5. libresave_digest         (LOW, optional review digest & background backup errors)
 */
class LibreSaveNotificationCenter(
    private val context: Context,
    private val settingsRepository: AppSettingsRepository
) {
    fun ensureAllChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val channels = listOf(
            NotificationChannel(
                CHANNEL_DOWNLOADS,
                "Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Live progress for on-device AI model and app update downloads."
                setShowBadge(false)
            },
            NotificationChannel(
                CHANNEL_TRANSACTIONS,
                "Live Transactions",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Instant alerts when LibreSave captures a bank notification or SMS."
            },
            NotificationChannel(
                CHANNEL_BUDGET_SUBS,
                "Budget & Subscriptions",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Monthly spending cap alerts and upcoming free trial / subscription renewals."
            },
            NotificationChannel(
                CHANNEL_UPDATES,
                "App Updates",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifies when a new LibreSave release is published on GitHub."
            },
            NotificationChannel(
                CHANNEL_DIGEST,
                "Review Digest & Backups",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Optional unreviewed transaction reminders and cloud backup status alerts."
            }
        )
        manager.createNotificationChannels(channels)
    }

    fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }

    fun buildDownloadProgressNotification(
        taskId: String,
        title: String,
        detail: String,
        progressPercent: Int,
        indeterminate: Boolean
    ): Notification {
        ensureAllChannels()
        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (taskId == DownloadForegroundService.TASK_APK_UPDATE) {
                putExtra(EXTRA_OPEN_UPDATES, true)
            }
        }
        val tapPending = PendingIntent.getActivity(
            context,
            NOTIF_ID_DOWNLOAD_FG,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_CANCEL_DOWNLOAD
            putExtra(NotificationActionReceiver.EXTRA_TASK_ID, taskId)
        }
        val cancelPending = PendingIntent.getBroadcast(
            context,
            taskId.hashCode(),
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(detail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, progressPercent.coerceIn(0, 100), indeterminate)
            .setContentIntent(tapPending)
            .addAction(0, "Cancel", cancelPending)
            .build()
    }

    suspend fun postDownloadResult(title: String, message: String, isError: Boolean = false) {
        val settings = settingsRepository.getSettingsOnce()
        if (!settings.notifyDownloads || !hasNotificationPermission()) return
        ensureAllChannels()

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context,
            NOTIF_ID_DOWNLOAD_DONE,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)
            .setPriority(if (isError) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pending)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIF_ID_DOWNLOAD_DONE, notification)
        }
    }

    suspend fun postLiveTransactionCaptured(
        txId: Long,
        merchant: String,
        amountMinor: Long,
        txType: String,
        categoryLabel: String,
        needsReview: Boolean
    ) {
        val settings = settingsRepository.getSettingsOnce()
        if (!settings.notifyLiveTransactions || !hasNotificationPermission()) return
        ensureAllChannels()

        val formattedAmt = formatMoneyShort(amountMinor, settings.currencySymbol)
        val prefix = when (txType) {
            TxType.INCOME -> "+"
            TxType.NON_EXPENSE -> "↔ "
            else -> "-"
        }
        val title = "$prefix$formattedAmt · $merchant"
        val subtitle = if (needsReview) {
            "Needs review · tap to categorize"
        } else {
            val typeTag = when (txType) {
                TxType.INCOME -> "Income"
                TxType.NON_EXPENSE -> "Transfer / Non-Expense"
                else -> categoryLabel
            }
            "Captured · $typeTag"
        }

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_LEDGER, true)
        }
        val notifId = NOTIF_ID_TX_BASE + (txId.toInt() and 0x3FF)
        val tapPending = PendingIntent.getActivity(
            context,
            notifId,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_TRANSACTIONS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(tapPending)

        if (txType != TxType.NON_EXPENSE) {
            val markIntent = Intent(context, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_MARK_TX_NON_EXPENSE
                putExtra(NotificationActionReceiver.EXTRA_TX_ID, txId)
                putExtra(NotificationActionReceiver.EXTRA_NOTIF_ID, notifId)
            }
            val markPending = PendingIntent.getBroadcast(
                context,
                notifId + 10000,
                markIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Not Expense", markPending)
        }

        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, builder.build())
        }
    }

    suspend fun postMonthlyCapWarning(
        monthKey: String,
        percentUsed: Int,
        spentMinor: Long,
        capMinor: Long,
        isExceeded: Boolean
    ) {
        val settings = settingsRepository.getSettingsOnce()
        if (!settings.notifyBudgetAndSubs || !hasNotificationPermission()) return
        ensureAllChannels()

        val spentStr = formatMoneyShort(spentMinor, settings.currencySymbol)
        val capStr = formatMoneyShort(capMinor, settings.currencySymbol)
        val title = if (isExceeded) {
            "Monthly spending cap reached ($percentUsed%)"
        } else {
            "Monthly cap at $percentUsed%"
        }
        val body = if (isExceeded) {
            "You've spent $spentStr of your $capStr cap for $monthKey."
        } else {
            "$spentStr spent so far out of your $capStr monthly cap."
        }

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_LEDGER, true)
        }
        val notifId = if (isExceeded) NOTIF_ID_CAP_100 else NOTIF_ID_CAP_80
        val pending = PendingIntent.getActivity(
            context,
            notifId,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_BUDGET_SUBS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }
    }

    suspend fun postSubscriptionReminder(sub: SubscriptionEntity, daysLeft: Int) {
        val settings = settingsRepository.getSettingsOnce()
        if (!settings.notifyBudgetAndSubs || !hasNotificationPermission()) return
        ensureAllChannels()

        val amt = formatMoneyShort(sub.amountMinor, settings.currencySymbol)
        val whenText = when {
            daysLeft <= 0 -> "today"
            daysLeft == 1 -> "tomorrow"
            else -> "in $daysLeft days"
        }
        val title = if (sub.isFreeTrial) {
            "Free trial ending $whenText: ${sub.name}"
        } else {
            "Upcoming renewal $whenText: ${sub.name}"
        }
        val body = if (sub.isFreeTrial) {
            "Cancel before $whenText to avoid being billed $amt."
        } else {
            "$amt will renew $whenText."
        }

        val notifId = NOTIF_ID_SUB_BASE + (sub.id.toInt() and 0x3FF)
        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_SUBS, true)
        }
        val tapPending = PendingIntent.getActivity(
            context,
            notifId,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_MARK_SUB_CANCELLED
            putExtra(NotificationActionReceiver.EXTRA_SUB_ID, sub.id)
            putExtra(NotificationActionReceiver.EXTRA_NOTIF_ID, notifId)
        }
        val cancelPending = PendingIntent.getBroadcast(
            context,
            notifId + 20000,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_BUDGET_SUBS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(tapPending)
            .addAction(0, "Mark Cancelled", cancelPending)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }
    }

    suspend fun postUpdateAvailable(release: GitHubReleaseInfo) {
        val settings = settingsRepository.getSettingsOnce()
        if (!settings.notifyUpdates || !hasNotificationPermission()) return
        ensureAllChannels()

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(AppUpdateManager.EXTRA_OPEN_UPDATES, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIF_ID_UPDATE,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_UPDATES)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("LibreSave ${release.tagName} available")
            .setContentText("Tap to download and install the latest release.")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    release.releaseNotes.ifBlank { "Tap to download and install LibreSave ${release.tagName}." }
                        .take(280)
                )
            )
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIF_ID_UPDATE, notification)
        }
    }

    suspend fun postReviewDigest(needsReviewCount: Int) {
        val settings = settingsRepository.getSettingsOnce()
        if (!settings.notifyReviewDigest || needsReviewCount <= 0 || !hasNotificationPermission()) return
        ensureAllChannels()

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_LEDGER, true)
        }
        val pending = PendingIntent.getActivity(
            context,
            NOTIF_ID_DIGEST,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val plural = if (needsReviewCount == 1) "transaction needs" else "transactions need"
        val notification = NotificationCompat.Builder(context, CHANNEL_DIGEST)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("$needsReviewCount $plural review")
            .setContentText("Tap to quickly classify uncertain items in your ledger.")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIF_ID_DIGEST, notification)
        }
    }

    suspend fun postBackupFailedAlert(reason: String) {
        val settings = settingsRepository.getSettingsOnce()
        if (!settings.notifyReviewDigest || !hasNotificationPermission()) return
        ensureAllChannels()

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_ACCOUNT, true)
        }
        val pending = PendingIntent.getActivity(
            context,
            NOTIF_ID_BACKUP_ERR,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_DIGEST)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Auto-backup failed")
            .setContentText(reason.take(140))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIF_ID_BACKUP_ERR, notification)
        }
    }

    private fun formatMoneyShort(amountMinor: Long, symbol: String): String {
        val major = abs(amountMinor) / 100.0
        val fmt = NumberFormat.getNumberInstance(Locale.US).apply {
            minimumFractionDigits = if (abs(amountMinor) % 100L == 0L) 0 else 2
            maximumFractionDigits = 2
        }
        return "$symbol${fmt.format(major)}"
    }

    companion object {
        const val CHANNEL_DOWNLOADS = "libresave_downloads"
        const val CHANNEL_TRANSACTIONS = "libresave_transactions"
        const val CHANNEL_BUDGET_SUBS = "libresave_budget_subs"
        const val CHANNEL_UPDATES = "libresave_updates"
        const val CHANNEL_DIGEST = "libresave_digest"

        const val EXTRA_OPEN_LEDGER = "open_ledger"
        const val EXTRA_OPEN_SUBS = "open_subs"
        const val EXTRA_OPEN_UPDATES = AppUpdateManager.EXTRA_OPEN_UPDATES
        const val EXTRA_OPEN_ACCOUNT = "open_account"

        const val NOTIF_ID_DOWNLOAD_FG = 4101
        private const val NOTIF_ID_DOWNLOAD_DONE = 4102
        private const val NOTIF_ID_UPDATE = 4201
        private const val NOTIF_ID_CAP_80 = 4301
        private const val NOTIF_ID_CAP_100 = 4302
        private const val NOTIF_ID_DIGEST = 4401
        private const val NOTIF_ID_BACKUP_ERR = 4402
        private const val NOTIF_ID_TX_BASE = 5000
        private const val NOTIF_ID_SUB_BASE = 7000
    }
}
