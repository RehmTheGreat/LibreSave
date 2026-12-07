package com.example.ai

import android.content.Intent
import android.net.Uri
import android.util.Base64
import com.example.data.prefs.AiProviderType
import com.example.data.prefs.AppSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

data class ChatGptTokenResult(
    val accessToken: String,
    val refreshToken: String,
    val accountId: String,
    val accountLabel: String
)

/**
 * 1-Tap "Login with ChatGPT" powered by OpenAI Codex OAuth 2.0 + PKCE (S256)
 * with an ephemeral loopback listener strictly bound to 127.0.0.1:1455.
 *
 * No Client IDs or manual Bearer tokens required — users simply sign into ChatGPT
 * in their browser and tap Approve.
 */
class ChatGptOAuthManager(private val settingsRepo: AppSettingsRepository) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var activeServerSocket: ServerSocket? = null

    companion object {
        const val CODEX_CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"
        const val AUTH_ENDPOINT = "https://auth.openai.com/oauth/authorize"
        const val TOKEN_ENDPOINT = "https://auth.openai.com/oauth/token"
        const val LOOPBACK_PORT = 1455
        const val REDIRECT_URI = "http://localhost:$LOOPBACK_PORT/auth/callback"
        const val SCOPES = "openid profile email offline_access"
        private const val LISTEN_TIMEOUT_MS = 180_000

        fun decodeJwtPayload(jwt: String): JSONObject? {
            val parts = jwt.split(".")
            if (parts.size < 2) return null
            return runCatching {
                val decoded = String(Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
                JSONObject(decoded)
            }.getOrNull()
        }

        fun isAccessTokenExpiringSoon(
            jwt: String,
            bufferSeconds: Long = 60L,
            nowEpochSeconds: Long = System.currentTimeMillis() / 1000L
        ): Boolean {
            val payload = decodeJwtPayload(jwt) ?: return false
            val exp = payload.optLong("exp", 0L)
            if (exp <= 0L) return false
            return (exp - nowEpochSeconds) <= bufferSeconds
        }
    }

    /**
     * Starts an ephemeral loopback server on 127.0.0.1:1455, invokes [onLaunchBrowser] with the
     * ChatGPT Codex OAuth authorization Intent, awaits the OAuth callback, exchanges the PKCE code
     * for tokens, extracts the ChatGPT account ID, and closes port 1455 immediately.
     */
    suspend fun loginWithCodex(
        onLaunchBrowser: (Intent) -> Unit
    ): Result<ChatGptTokenResult> = withContext(Dispatchers.IO) {
        runCatching {
            cancelPendingLogin()

            val verifier = generateRandomUrlSafe(64)
            val challenge = sha256UrlSafe(verifier)
            val expectedState = generateRandomUrlSafe(24)

            val serverSocket = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), LOOPBACK_PORT), 4)
                soTimeout = LISTEN_TIMEOUT_MS
            }
            activeServerSocket = serverSocket

            val authUri = Uri.parse(AUTH_ENDPOINT).buildUpon()
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("client_id", CODEX_CLIENT_ID)
                .appendQueryParameter("redirect_uri", REDIRECT_URI)
                .appendQueryParameter("scope", SCOPES)
                .appendQueryParameter("state", expectedState)
                .appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("id_token_add_organizations", "true")
                .appendQueryParameter("codex_cli_simplified_flow", "true")
                .appendQueryParameter("originator", "codex_cli_rs")
                .build()

            val browserIntent = Intent(Intent.ACTION_VIEW, authUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            val callbackCode: String = try {
                withContext(Dispatchers.Main) {
                    onLaunchBrowser(browserIntent)
                }
                awaitLoopbackCallback(serverSocket, expectedState)
            } finally {
                runCatching { serverSocket.close() }
                if (activeServerSocket === serverSocket) {
                    activeServerSocket = null
                }
            }

            val tokenResult = exchangeCodeForTokens(callbackCode, verifier)

            settingsRepo.update { current ->
                current.copy(
                    chatGptAccessToken = tokenResult.accessToken,
                    chatGptRefreshToken = tokenResult.refreshToken,
                    chatGptAccountId = tokenResult.accountId,
                    chatGptAccountLabel = tokenResult.accountLabel,
                    chatGptModelId = com.example.data.prefs.AppSettings.cleanChatGptModelId(current.chatGptModelId),
                    activeProvider = AiProviderType.CHATGPT_OAUTH
                )
            }
            tokenResult
        }
    }

    fun cancelPendingLogin() {
        runCatching { activeServerSocket?.close() }
        activeServerSocket = null
    }

    private fun awaitLoopbackCallback(serverSocket: ServerSocket, expectedState: String): String {
        val deadline = System.currentTimeMillis() + LISTEN_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val socket = try {
                serverSocket.accept()
            } catch (_: SocketTimeoutException) {
                error("ChatGPT sign-in timed out. Please try again.")
            }

            socket.use { clientSocket ->
                clientSocket.soTimeout = 5_000
                val reader = BufferedReader(InputStreamReader(clientSocket.getInputStream()))
                val requestLine = reader.readLine() ?: return@use
                // Drain remaining HTTP headers
                while (true) {
                    val line = reader.readLine()
                    if (line.isNullOrEmpty()) break
                }

                val parts = requestLine.split(" ")
                val rawTarget = parts.getOrNull(1).orEmpty()
                if (!rawTarget.startsWith("/auth/callback")) {
                    writeHttpResponse(clientSocket, 404, "<html><body>Not Found</body></html>")
                    return@use
                }

                val parsed = Uri.parse("http://localhost:$LOOPBACK_PORT$rawTarget")
                val err = parsed.getQueryParameter("error")
                if (!err.isNullOrBlank()) {
                    val desc = parsed.getQueryParameter("error_description") ?: err
                    writeHttpResponse(clientSocket, 200, buildCompletionHtml(success = false, message = desc))
                    error("ChatGPT sign-in declined: $desc")
                }

                val returnedState = parsed.getQueryParameter("state").orEmpty()
                val code = parsed.getQueryParameter("code").orEmpty()
                if (returnedState != expectedState || code.isBlank()) {
                    writeHttpResponse(clientSocket, 400, buildCompletionHtml(success = false, message = "State mismatch. Please retry."))
                    error("OAuth state verification failed. Please retry Login with ChatGPT.")
                }

                writeHttpResponse(clientSocket, 200, buildCompletionHtml(success = true, message = "Signed in! Returning to LibreSave..."))
                return code
            }
        }
        error("ChatGPT sign-in timed out. Please try again.")
    }

    private fun writeHttpResponse(socket: java.net.Socket, status: Int, html: String) {
        val statusText = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            else -> "Not Found"
        }
        val bytes = html.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $status $statusText\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        runCatching {
            val out = socket.getOutputStream()
            out.write(headers.toByteArray(Charsets.US_ASCII))
            out.write(bytes)
            out.flush()
        }
    }

    private fun buildCompletionHtml(success: Boolean, message: String): String {
        val safeMsg = message.replace("<", "&lt;").replace(">", "&gt;")
        val redirectMeta = if (success) """<meta http-equiv="refresh" content="0;url=libresave://auth/done">""" else ""
        return """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              $redirectMeta
              <title>LibreSave</title>
              <style>
                body { font-family: system-ui, sans-serif; background: #0f1612; color: #eaf4ec; display: flex; align-items: center; justify-content: center; min-height: 100vh; margin: 0; padding: 24px; text-align: center; }
                .card { background: #18231d; border-radius: 20px; padding: 28px; max-width: 360px; }
                a { display: inline-block; margin-top: 16px; padding: 12px 22px; background: #4ade80; color: #052e16; text-decoration: none; border-radius: 999px; font-weight: 700; }
              </style>
            </head>
            <body>
              <div class="card">
                <h2>${if (success) "ChatGPT Connected" else "Sign-In Cancelled"}</h2>
                <p>$safeMsg</p>
                <a href="libresave://auth/done">Return to LibreSave</a>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun exchangeCodeForTokens(code: String, verifier: String): ChatGptTokenResult {
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", CODEX_CLIENT_ID)
            .add("code", code)
            .add("redirect_uri", REDIRECT_URI)
            .add("code_verifier", verifier)
            .build()

        val req = Request.Builder()
            .url(TOKEN_ENDPOINT)
            .post(form)
            .header("Accept", "application/json")
            .build()

        return client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("ChatGPT token exchange failed (HTTP ${resp.code}).")
            }
            val json = JSONObject(body)
            val access = json.getString("access_token")
            val refresh = json.optString("refresh_token", "")
            val idToken = json.optString("id_token", "")
            val (accountId, label) = parseJwtClaims(access, idToken)
            ChatGptTokenResult(
                accessToken = access,
                refreshToken = refresh,
                accountId = accountId,
                accountLabel = label.ifBlank { "ChatGPT Connected" }
            )
        }
    }

    suspend fun refreshAccessToken(): Result<ChatGptTokenResult> = withContext(Dispatchers.IO) {
        runCatching {
            val settings = settingsRepo.getSettingsOnce()
            require(settings.chatGptRefreshToken.isNotBlank()) {
                "Session expired. Tap Login with ChatGPT in Settings."
            }
            val form = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("client_id", CODEX_CLIENT_ID)
                .add("refresh_token", settings.chatGptRefreshToken)
                .build()
            val req = Request.Builder()
                .url(TOKEN_ENDPOINT)
                .post(form)
                .header("Accept", "application/json")
                .build()

            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("ChatGPT session expired (HTTP ${resp.code}). Please sign in again.")
                val json = JSONObject(body)
                val newAccess = json.getString("access_token")
                val newRefresh = json.optString("refresh_token", settings.chatGptRefreshToken)
                val newIdToken = json.optString("id_token", "")
                val (acctId, label) = parseJwtClaims(newAccess, newIdToken)
                val resolvedAcctId = acctId.ifBlank { settings.chatGptAccountId }
                val resolvedLabel = label.ifBlank { settings.chatGptAccountLabel.ifBlank { "ChatGPT Connected" } }

                settingsRepo.update {
                    it.copy(
                        chatGptAccessToken = newAccess,
                        chatGptRefreshToken = newRefresh,
                        chatGptAccountId = resolvedAcctId,
                        chatGptAccountLabel = resolvedLabel
                    )
                }
                ChatGptTokenResult(newAccess, newRefresh, resolvedAcctId, resolvedLabel)
            }
        }
    }

    private fun parseJwtClaims(accessToken: String, idToken: String): Pair<String, String> {
        var accountId = ""
        var label = ""
        listOf(accessToken, idToken).forEach { jwt ->
            val obj = decodeJwtPayload(jwt) ?: return@forEach
            if (accountId.isBlank()) {
                val authObj = obj.optJSONObject("https://api.openai.com/auth")
                accountId = authObj?.optString("chatgpt_account_id", "").orEmpty()
                    .ifBlank { obj.optString("chatgpt_account_id", "") }
                    .ifBlank { obj.optString("account_id", "") }
            }
            if (label.isBlank()) {
                val profileObj = obj.optJSONObject("https://api.openai.com/profile")
                label = obj.optString("email", "")
                    .ifBlank { profileObj?.optString("email", "").orEmpty() }
                    .ifBlank { obj.optString("name", "") }
            }
        }
        return accountId to label
    }

    private fun decodeJwtPayload(jwt: String): JSONObject? = Companion.decodeJwtPayload(jwt)

    fun isAccessTokenExpiringSoon(jwt: String, bufferSeconds: Long = 60L): Boolean =
        Companion.isAccessTokenExpiringSoon(jwt, bufferSeconds)

    private fun generateRandomUrlSafe(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun sha256UrlSafe(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }
}
