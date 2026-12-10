package com.example.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.LibreSaveApplication
import com.example.data.model.SubscriptionStatus
import java.util.concurrent.TimeUnit

/**
 * Daily background worker (+ on-demand trigger) that:
 * 1. Advances overdue active recurring subscriptions to their next billing date.
 * 2. Fires high-priority reminders for free trials and recurring renewals inside their reminder window.
 * 3. Optionally posts a low-priority review digest if unreviewed transactions exist.
 */
class SubscriptionReminderWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? LibreSaveApplication ?: return Result.success()
        val now = System.currentTimeMillis()
        val subs = app.ledgerRepository.getAllSubscriptionsOnce()

        subs.forEach { sub ->
            if (sub.status != SubscriptionStatus.ACTIVE) return@forEach

            var working = sub
            // Advance overdue regular subscriptions (keep trials untouched until user cancels or converts)
            if (!working.isFreeTrial && working.nextBillingMillis < now - com.example.data.model.SubscriptionEntity.DAY_MS) {
                val advanced = working.advanceBillingPast(now)
                if (advanced != working.nextBillingMillis) {
                    working = working.copy(nextBillingMillis = advanced)
                    app.ledgerRepository.updateSubscription(working, auditSource = "SYSTEM")
                }
            }

            if (working.shouldFireReminder(now)) {
                val target = working.effectiveTargetMillis()
                val daysLeft = working.daysUntilTarget(now)
                app.notificationCenter.postSubscriptionReminder(working, daysLeft)
                app.ledgerRepository.markSubscriptionNotified(working.id, target)
            }
        }

        // Optional daily review digest (OFF by default)
        val settings = app.settingsRepository.getSettingsOnce()
        if (settings.notifyReviewDigest) {
            val needsReview = app.ledgerRepository.getAllTransactionsOnce().count { it.needsReview }
            if (needsReview > 0) {
                app.notificationCenter.postReviewDigest(needsReview)
            }
        }

        return Result.success()
    }

    companion object {
        const val PERIODIC_WORK_NAME = "libresave_subscription_reminders"
        const val IMMEDIATE_WORK_NAME = "libresave_subscription_immediate_check"

        fun scheduleDaily(context: Context) {
            val request = PeriodicWorkRequestBuilder<SubscriptionReminderWorker>(24, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun runImmediateCheck(context: Context) {
            val request = OneTimeWorkRequestBuilder<SubscriptionReminderWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
