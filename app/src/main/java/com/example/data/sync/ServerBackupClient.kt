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

class ServerBackupClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun cleanBaseUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        require(trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            "Server URL must start with https:// or http://"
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
                "Connected (v${json.optString("version", "1.0")})"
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
     */
    suspend fun pushBackup(
        serverUrl: String,
        accountNumber16: String,
        snapshotJson: String
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val base = cleanBaseUrl(serverUrl)
            val digits = accountNumber16.filter { it.isDigit() }
            require(digits.length == 16) { "Enter or create a 16-digit account first." }
            val request = Request.Builder()
                .url("$base/v1/backup")
                .header("Authorization", "Bearer $digits")
                .put(snapshotJson.toRequestBody(jsonMediaType))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Backup upload failed (HTTP ${resp.code}): $body")
                val json = JSONObject(body)
                json.optLong("updated_at", System.currentTimeMillis())
            }
        }
    }

    /**
     * Downloads the full unencrypted JSON snapshot from the self-hosted server.
     */
    suspend fun pullBackup(serverUrl: String, accountNumber16: String): Result<String> =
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
                    body
                }
            }
        }

    companion object {
        fun format16Digits(raw: String): String {
            val d = raw.filter { it.isDigit() }.take(16)
            return d.chunked(4).joinToString(" ")
        }
    }
}
