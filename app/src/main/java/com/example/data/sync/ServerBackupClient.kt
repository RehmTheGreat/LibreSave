package com.example.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ServerAccountInfo(
    val accountNumber16: String,
    val lastBackupAt: Long?,
    val backupSizeBytes: Long
)

data class PulledBackup(
    val json: String,
    val updatedAt: Long?
)

class BackupConflictException(
    message: String,
    val serverUpdatedAt: Long?
) : IllegalStateException(message)

class ServerBackupClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun cleanBaseUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        val isLocal = trimmed.startsWith("http://127.0.0.1") || trimmed.startsWith("http://localhost")
        require(trimmed.startsWith("https://") || isLocal) {
            "Backup server must use HTTPS."
        }
        return trimmed
    }

    suspend fun checkHealth(serverUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = cleanBaseUrl(serverUrl)
            val request = Request.Builder().url("$base/health").get().build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("HTTP ${resp.code}: $body")
                val json = JSONObject(body)
                "Connected (v${json.optString("version", "1.1")})"
            }
        }
    }

    /**
     * Generates a fresh Mullvad-style 16-digit numbered account on the user's self-hosted server.
     */
    suspend fun createAccount(serverUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = cleanBaseUrl(serverUrl)
            val request = Request.Builder()
                .url("$base/v1/accounts")
                .post("{}".toRequestBody(jsonMediaType))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Server rejected signup (HTTP ${resp.code}): $body")
                val json = JSONObject(body)
                val acct = json.getString("account_number").filter { it.isDigit() }
                require(acct.length == 16) { "Server returned invalid 16-digit account ID." }
                acct
            }
        }
    }

    /**
     * Verifies an existing 16-digit account number against the user's self-hosted server.
     */
    suspend fun verifyAccount(serverUrl: String, accountNumber16: String): Result<ServerAccountInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = cleanBaseUrl(serverUrl)
                val digits = accountNumber16.filter { it.isDigit() }
                require(digits.length == 16) { "Account number must be exactly 16 digits." }
                val request = Request.Builder()
                    .url("$base/v1/accounts/verify")
                    .header("Authorization", "Bearer $digits")
                    .post("{}".toRequestBody(jsonMediaType))
                    .build()
                client.newCall(request).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.code == 401 || resp.code == 404) {
                        error("16-digit account not found on server.")
                    }
                    if (!resp.isSuccessful) error("Verification failed (HTTP ${resp.code}): $body")
                    val json = JSONObject(body)
                    ServerAccountInfo(
                        accountNumber16 = digits,
                        lastBackupAt = if (json.isNull("last_backup_at")) null else json.optLong("last_backup_at"),
                        backupSizeBytes = json.optLong("backup_size_bytes", 0L)
                    )
                }
            }
        }

    /**
     * Uploads the full unencrypted JSON snapshot directly to the self-hosted server for reliable recovery.
     * Sends [expectedUpdatedAt] via `X-Expected-Updated-At` so stale devices get HTTP 409 Conflict
     * instead of silently overwriting a newer backup from another device.
     */
    suspend fun pushBackup(
        serverUrl: String,
        accountNumber16: String,
        snapshotJson: String,
        expectedUpdatedAt: Long? = null
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val base = cleanBaseUrl(serverUrl)
            val digits = accountNumber16.filter { it.isDigit() }
            require(digits.length == 16) { "Enter or create a 16-digit account first." }
            val builder = Request.Builder()
                .url("$base/v1/backup")
                .header("Authorization", "Bearer $digits")
                .put(snapshotJson.toRequestBody(jsonMediaType))
            if (expectedUpdatedAt != null && expectedUpdatedAt > 0L) {
                builder.header("X-Expected-Updated-At", expectedUpdatedAt.toString())
            }
            client.newCall(builder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.code == 409) {
                    val serverTs = runCatching { JSONObject(body).optLong("server_updated_at", -1L) }
                        .getOrNull()?.takeIf { it > 0L }
                    throw BackupConflictException(
                        message = "A newer backup exists on the server. Restore first so you don't lose changes from another device.",
                        serverUpdatedAt = serverTs
                    )
                }
                if (!resp.isSuccessful) error("Backup upload failed (HTTP ${resp.code}): $body")
                val json = JSONObject(body)
                json.optLong("updated_at", System.currentTimeMillis())
            }
        }
    }

    /**
     * Downloads the full unencrypted JSON snapshot and its server version timestamp.
     */
    suspend fun pullBackupWithMeta(serverUrl: String, accountNumber16: String): Result<PulledBackup> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = cleanBaseUrl(serverUrl)
                val digits = accountNumber16.filter { it.isDigit() }
                require(digits.length == 16) { "Account number must be 16 digits." }
                val request = Request.Builder()
                    .url("$base/v1/backup")
                    .header("Authorization", "Bearer $digits")
                    .get()
                    .build()
                client.newCall(request).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.code == 404) error("No backup saved on server for this account yet.")
                    if (!resp.isSuccessful) error("Restore failed (HTTP ${resp.code}): $body")
                    val serverTs = resp.header("X-Backup-Updated-At")?.toLongOrNull()
                    PulledBackup(json = body, updatedAt = serverTs)
                }
            }
        }

    /**
     * Downloads the full unencrypted JSON snapshot from the self-hosted server.
     */
    suspend fun pullBackup(serverUrl: String, accountNumber16: String): Result<String> =
        pullBackupWithMeta(serverUrl, accountNumber16).map { it.json }

    companion object {
        fun format16Digits(raw: String): String {
            val d = raw.filter { it.isDigit() }.take(16)
            return d.chunked(4).joinToString(" ")
        }
    }
}
