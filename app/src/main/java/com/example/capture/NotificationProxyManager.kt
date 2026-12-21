package com.example.capture

import android.content.Context
import android.os.Build
import android.util.Log
import com.example.data.prefs.AppSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Real-time proxy that forwards ALL phone notifications to the LibreSave server.
 *
 * - Sends immediately when server credentials are configured.
 * - Queues locally on failure and retries on next notification / periodic flush.
 * - Deduplication is enforced server-side by dedupe_key (and also client-side best-effort).
 */
class NotificationProxyManager(
    private val context: Context,
    private val settingsRepository: AppSettingsRepository
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val flushMutex = Mutex()
    private val queueFile: File get() = File(context.filesDir, "libresave_notification_queue.jsonl")
    private val maxQueueItems = 5000
    private val maxQueueBytes = 5L * 1024L * 1024L

    fun deviceId(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return when {
            model.equals("moto g32", ignoreCase = true) -> "moto g32"
            model.contains("g32", ignoreCase = true) -> "moto g32"
            model.isBlank() -> "moto g32"
            else -> model
        }
    }

    suspend fun enqueueAndFlush(payload: JSONObject) {
        withContext(Dispatchers.IO) {
            appendToQueue(payload)
            flushQueueInternal()
        }
    }

    suspend fun flush() {
        withContext(Dispatchers.IO) {
            flushQueueInternal()
        }
    }

    private fun appendToQueue(payload: JSONObject) {
        try {
            val f = queueFile
            if (f.exists() && f.length() > maxQueueBytes) {
                trimQueueFile(f)
            }
            f.appendText(payload.toString() + "\n")
        } catch (e: Exception) {
            Log.w(TAG, "queue append failed", e)
        }
    }

    private fun trimQueueFile(file: File) {
        try {
            val lines = file.readLines().takeLast(maxQueueItems / 2)
            file.writeText(lines.joinToString(separator = "\n", postfix = if (lines.isEmpty()) "" else "\n"))
        } catch (_: Exception) {
            runCatching { file.delete() }
        }
    }

    private fun readQueue(): MutableList<String> {
        val f = queueFile
        if (!f.exists()) return mutableListOf()
        return try {
            f.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .takeLast(maxQueueItems)
                .toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun writeQueue(lines: List<String>) {
        val f = queueFile
        try {
            if (lines.isEmpty()) {
                if (f.exists()) f.delete()
                return
            }
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(lines.joinToString(separator = "\n", postfix = "\n"))
            if (!tmp.renameTo(f)) {
                f.writeText(lines.joinToString(separator = "\n", postfix = "\n"))
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "queue write failed", e)
        }
    }

    private suspend fun flushQueueInternal() {
        flushMutex.withLock {
            val settings = runCatching { settingsRepository.getSettingsOnce() }.getOrNull() ?: return
            val base = settings.serverBaseUrl.trim().trimEnd('/')
            val acct = settings.accountNumber16.filter { it.isDigit() }
            if (base.isBlank() || acct.length != 16) return

            val queued = readQueue()
            if (queued.isEmpty()) return

            val remaining = queued.toMutableList()
            val batchSize = 50
            while (remaining.isNotEmpty()) {
                val batch = remaining.take(batchSize)
                val ok = postBatch(base, acct, batch)
                if (!ok) {
                    // Stop on first failure; keep remaining for next retry.
                    break
                }
                repeat(batch.size) {
                    if (remaining.isNotEmpty()) remaining.removeAt(0)
                }
            }
            writeQueue(remaining)
        }
    }

    private fun postBatch(baseUrl: String, accountNumber: String, batchLines: List<String>): Boolean {
        return try {
            val notifications = JSONArray()
            for (line in batchLines) {
                try {
                    notifications.put(JSONObject(line))
                } catch (_: Exception) {
                    // Skip malformed queued line.
                }
            }
            if (notifications.length() == 0) return true
            val bodyJson = JSONObject().put("notifications", notifications).toString()
            val req = Request.Builder()
                .url("$baseUrl/v1/notifications")
                .header("Authorization", "Bearer $accountNumber")
                .post(bodyJson.toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "proxy post failed: HTTP ${resp.code}")
                    return false
                }
                true
            }
        } catch (e: Exception) {
            Log.w(TAG, "proxy post error", e)
            false
        }
    }

    companion object {
        private const val TAG = "LibreSaveProxy"

        fun buildPayload(
            deviceId: String,
            packageName: String,
            appLabel: String,
            title: String,
            text: String,
            bigText: String,
            subText: String,
            timestampMillis: Long,
            notificationKey: String
        ): JSONObject {
            val dedupe = buildDedupeKey(deviceId, packageName, title, text, bigText, timestampMillis)
            return JSONObject()
                .put("device_id", deviceId)
                .put("package_name", packageName)
                .put("app_label", appLabel)
                .put("title", title)
                .put("text", text)
                .put("big_text", bigText)
                .put("sub_text", subText)
                .put("timestamp_millis", timestampMillis)
                .put("notification_id", notificationKey)
                .put("dedupe_key", dedupe)
        }

        private fun buildDedupeKey(
            deviceId: String,
            packageName: String,
            title: String,
            text: String,
            bigText: String,
            timestampMillis: Long
        ): String {
            val seed = "$deviceId|$packageName|$title|$text|$bigText|${timestampMillis / 2000L}"
            return sha256(seed)
        }

        private fun sha256(value: String): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append(((b.toInt() shr 4) and 0xF).toString(16))
                sb.append((b.toInt() and 0xF).toString(16))
            }
            return sb.toString()
        }
    }
}
