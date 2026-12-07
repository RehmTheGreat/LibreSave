package com.example.ai

import android.content.Intent
import android.net.Uri
import android.util.Base64
import com.example.data.prefs.AppSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

data class ChatGptTokenResult(
    val accessToken: String,
    val refreshToken: String,
    val accountLabel: String
)

/**
 * Implements OpenAI's official "Sign in with ChatGPT" OAuth 2.0 + PKCE (OIDC) flow:
 * - Authorization endpoint: https://auth.openai.com/api/accounts/authorize
 * - Token endpoint: https://auth.openai.com/api/accounts/oauth/token
 * - Redirect URI: libresave://auth/openai/callback
 */
class ChatGptOAuthManager(private val settingsRepo: AppSettingsRepository) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    companion object {
        const val AUTH_ENDPOINT = "https://auth.openai.com/api/accounts/authorize"
        const val TOKEN_ENDPOINT = "https://auth.openai.com/api/accounts/oauth/token"
        const val REDIRECT_URI = "libresave://auth/openai/callback"
        const val SCOPES = "openid profile email offline_access"
    }

    suspend fun buildAuthorizationIntent(clientId: String): Result<Intent> = runCatching {
        val cleanClientId = clientId.trim()
        require(cleanClientId.isNotBlank()) {
            "Enter your OpenAI OAuth Client ID (e.g. oaiapp_...) first."
        }
        val verifier = generateRandomUrlSafe(64)
        val challenge = sha256UrlSafe(verifier)
        val state = generateRandomUrlSafe(24)

        settingsRepo.update {
            it.copy(
                chatGptClientId = cleanClientId,
                pendingOAuthCodeVerifier = verifier,
                pendingOAuthState = state
            )
        }

        val uri = Uri.parse(AUTH_ENDPOINT).buildUpon()
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("client_id", cleanClientId)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()

        Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    suspend fun handleCallbackUri(uri: Uri): Result<ChatGptTokenResult> = withContext(Dispatchers.IO) {
        runCatching {
            val error = uri.getQueryParameter("error")
            if (!error.isNullOrBlank()) {
                val desc = uri.getQueryParameter("error_description") ?: error
                error("ChatGPT sign-in cancelled or failed: $desc")
            }
            val code = uri.getQueryParameter("code")
                ?: error("Missing OAuth authorization code in callback.")
            val returnedState = uri.getQueryParameter("state").orEmpty()

            val settings = settingsRepo.getSettingsOnce()
            require(returnedState.isNotBlank() && returnedState == settings.pendingOAuthState) {
                "OAuth state mismatch. Please start Sign in with ChatGPT again."
            }
            val verifier = settings.pendingOAuthCodeVerifier
            require(verifier.isNotBlank()) { "Missing PKCE verifier. Please retry sign-in." }

            val form = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("client_id", settings.chatGptClientId)
                .add("code", code)
                .add("redirect_uri", REDIRECT_URI)
                .add("code_verifier", verifier)
                .build()

            val req = Request.Builder()
                .url(TOKEN_ENDPOINT)
                .post(form)
                .header("Accept", "application/json")
                .build()

            val tokenResult = client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("Token exchange failed (HTTP ${resp.code}): $body")
                }
                val json = JSONObject(body)
                val access = json.getString("access_token")
                val refresh = json.optString("refresh_token", "")
                val idToken = json.optString("id_token", "")
                val label = parseJwtAccountLabel(idToken).ifBlank { "ChatGPT Connected" }
                ChatGptTokenResult(access, refresh, label)
            }

            settingsRepo.update {
                it.copy(
                    chatGptAccessToken = tokenResult.accessToken,
                    chatGptRefreshToken = tokenResult.refreshToken,
                    chatGptAccountLabel = tokenResult.accountLabel,
                    pendingOAuthCodeVerifier = "",
                    pendingOAuthState = ""
                )
            }
            tokenResult
        }
    }

    suspend fun refreshAccessToken(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val settings = settingsRepo.getSettingsOnce()
            require(settings.chatGptRefreshToken.isNotBlank() && settings.chatGptClientId.isNotBlank()) {
                "No refresh token available. Please sign in with ChatGPT again."
            }
            val form = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("client_id", settings.chatGptClientId)
                .add("refresh_token", settings.chatGptRefreshToken)
                .build()
            val req = Request.Builder()
                .url(TOKEN_ENDPOINT)
                .post(form)
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Token refresh failed (HTTP ${resp.code})")
                val json = JSONObject(body)
                val newAccess = json.getString("access_token")
                val newRefresh = json.optString("refresh_token", settings.chatGptRefreshToken)
                settingsRepo.update {
                    it.copy(chatGptAccessToken = newAccess, chatGptRefreshToken = newRefresh)
                }
                newAccess
            }
        }
    }

    private fun parseJwtAccountLabel(jwt: String): String {
        val parts = jwt.split(".")
        if (parts.size < 2) return ""
        return runCatching {
            val decoded = String(Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
            val obj = JSONObject(decoded)
            obj.optString("email").ifBlank { obj.optString("name", "") }
        }.getOrDefault("")
    }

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
