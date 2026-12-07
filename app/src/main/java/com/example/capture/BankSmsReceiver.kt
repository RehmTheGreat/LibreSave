package com.example.capture

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.example.LibreSaveApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BankSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return

        val app = context.applicationContext as? LibreSaveApplication ?: return
        val pendingResult = goAsync()

        val groupedBySender = messages.groupBy { it.displayOriginatingAddress ?: "SMS" }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = app.settingsRepository.getSettingsOnce()
                if (!settings.autoCaptureSms) return@launch
                groupedBySender.forEach { (sender, parts) ->
                    val fullBody = parts.joinToString("") { it.messageBody.orEmpty() }
                    val timestamp = parts.firstOrNull()?.timestampMillis ?: System.currentTimeMillis()
                    app.alertIngestionManager.ingest(
                        sourceType = "SMS",
                        sourceOrigin = sender,
                        title = sender,
                        body = fullBody,
                        timestampMillis = timestamp
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}

data class SmsScanSummary(
    val scannedMessages: Int,
    val importedCount: Int,
    val duplicateCount: Int,
    val needsReviewCount: Int
)

object HistoricalSmsScanner {
    suspend fun scanInbox(
        context: Context,
        ingestionManager: AlertIngestionManager,
        daysBack: Int = 60
    ): Result<SmsScanSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_SMS
            ) == PackageManager.PERMISSION_GRANTED
            require(granted) { "READ_SMS permission is required to scan past bank SMS messages." }

            val cutoffMillis = System.currentTimeMillis() - daysBack * 24L * 60L * 60L * 1000L
            val projection = arrayOf(
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE
            )
            var scanned = 0
            var imported = 0
            var duplicates = 0
            var needsReview = 0

            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                projection,
                "${Telephony.Sms.DATE} >= ?",
                arrayOf(cutoffMillis.toString()),
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                val addrIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)
                while (cursor.moveToNext() && scanned < 600) {
                    scanned++
                    val sender = cursor.getString(addrIdx) ?: "SMS"
                    val body = cursor.getString(bodyIdx) ?: continue
                    val date = cursor.getLong(dateIdx)
                    // Fast pre-filter before logging to avoid cluttering RawAlertEntity with personal texts
                    if (BankAlertParser.parse(sender, body, sender) != null) {
                        val res = ingestionManager.ingest(
                            sourceType = "SMS",
                            sourceOrigin = sender,
                            title = sender,
                            body = body,
                            timestampMillis = date,
                            isLiveCapture = false
                        )
                        when (res.status) {
                            "IMPORTED" -> imported++
                            "DUPLICATE" -> duplicates++
                            "NEEDS_REVIEW" -> needsReview++
                        }
                    }
                }
            }

            SmsScanSummary(
                scannedMessages = scanned,
                importedCount = imported,
                duplicateCount = duplicates,
                needsReviewCount = needsReview
            )
        }
    }
}
