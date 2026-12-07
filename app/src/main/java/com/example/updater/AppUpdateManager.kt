package com.example.updater

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.MainActivity
import com.example.R
import com.example.data.prefs.AppSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class GitHubReleaseInfo(
    val versionName: String,
    val tagName: String,
    val releaseName: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long
)

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data class UpToDate(val currentVersion: String) : AppUpdateState
    data class UpdateAvailable(val currentVersion: String, val release: GitHubReleaseInfo) : AppUpdateState
    data class Downloading(
        val release: GitHubReleaseInfo,
        val progressPercent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : AppUpdateState
    data class ReadyToInstall(
        val release: GitHubReleaseInfo,
        val apkFile: File,
        val needsUnknownSourcesPermission: Boolean = false
    ) : AppUpdateState
    data class Error(val message: String) : AppUpdateState
}

object VersionComparator {
    fun normalize(version: String): String =
        version.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")

    fun parseSegments(version: String): List<Int> {
        val clean = normalize(version)
        if (clean.isBlank()) return listOf(0)
        return clean.split('.').map { seg ->
            seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
    }

    fun compare(a: String, b: String): Int {
        val segA = parseSegments(a)
        val segB = parseSegments(b)
        val maxLen = maxOf(segA.size, segB.size)
        for (i in 0 until maxLen) {
            val va = segA.getOrElse(i) { 0 }
            val vb = segB.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    fun isNewer(candidate: String, current: String): Boolean = compare(candidate, current) > 0
}

class AppUpdateManager(
    private val context: Context,
    private val settingsRepository: AppSettingsRepository,
    private val notificationCenter: com.example.notifications.LibreSaveNotificationCenter? = null
) {
    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    @Volatile
    private var activeDownloadCall: Call? = null

    fun currentVersionName(): String {
        return runCatching {
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            pkgInfo.versionName?.ifBlank { "0.2.0" } ?: "0.2.0"
        }.getOrDefault("0.2.0")
    }

    fun schedulePeriodicChecks(enabled: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (enabled) {
            val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(12, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            wm.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        } else {
            wm.cancelUniqueWork(WORK_NAME)
        }
    }

    suspend fun checkForUpdates(
        manual: Boolean,
        postNotificationIfNew: Boolean = true
    ): Result<AppUpdateState> = withContext(Dispatchers.IO) {
        val settings = settingsRepository.getSettingsOnce()
        val now = System.currentTimeMillis()
        if (!manual && (now - settings.lastUpdateCheckMillis) < LAUNCH_CHECK_THROTTLE_MS) {
            val current = currentVersionName()
            if (settings.latestKnownVersion.isNotBlank() &&
                VersionComparator.isNewer(settings.latestKnownVersion, current) &&
                settings.latestReleaseApkUrl.isNotBlank()
            ) {
                val cached = GitHubReleaseInfo(
                    versionName = VersionComparator.normalize(settings.latestKnownVersion),
                    tagName = "v${VersionComparator.normalize(settings.latestKnownVersion)}",
                    releaseName = "LibreSave v${VersionComparator.normalize(settings.latestKnownVersion)}",
                    releaseNotes = settings.latestReleaseNotes,
                    htmlUrl = settings.latestReleaseUrl,
                    apkDownloadUrl = settings.latestReleaseApkUrl,
                    apkFileName = "LibreSave-v${VersionComparator.normalize(settings.latestKnownVersion)}.apk",
                    apkSizeBytes = 0L
                )
                val next = AppUpdateState.UpdateAvailable(current, cached)
                _state.value = next
                return@withContext Result.success(next)
            }
            return@withContext Result.success(_state.value)
        }

        if (manual || _state.value is AppUpdateState.Idle) {
            _state.value = AppUpdateState.Checking
        }

        runCatching {
            val req = Request.Builder()
                .url(GITHUB_RELEASES_LATEST_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "LibreSave-Android/${currentVersionName()}")
                .get()
                .build()

            val body = apiClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    if (resp.code == 404) {
                        throw IllegalStateException("No GitHub release published yet.")
                    }
                    throw IllegalStateException("GitHub API HTTP ${resp.code}")
                }
                raw
            }

            val obj = JSONObject(body)
            val tagName = obj.optString("tag_name").trim()
            val versionName = VersionComparator.normalize(tagName)
            val releaseName = obj.optString("name", tagName).trim().ifBlank { tagName }
            val releaseNotes = obj.optString("body", "").trim()
            val htmlUrl = obj.optString("html_url", RELEASES_PAGE_URL).trim()

            val assets = obj.optJSONArray("assets")
            var apkUrl = ""
            var apkFileName = "LibreSave-$tagName.apk"
            var apkSize = 0L
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url")
                        apkFileName = name
                        apkSize = asset.optLong("size", 0L)
                        if (name.contains("libresave", ignoreCase = true)) break
                    }
                }
            }

            val prevKnown = settings.latestKnownVersion
            settingsRepository.update {
                it.copy(
                    lastUpdateCheckMillis = now,
                    latestKnownVersion = versionName,
                    latestReleaseUrl = htmlUrl,
                    latestReleaseApkUrl = apkUrl,
                    latestReleaseNotes = releaseNotes.take(1500)
                )
            }

            val current = currentVersionName()
            if (versionName.isNotBlank() && VersionComparator.isNewer(versionName, current)) {
                val info = GitHubReleaseInfo(
                    versionName = versionName,
                    tagName = tagName.ifBlank { "v$versionName" },
                    releaseName = releaseName,
                    releaseNotes = releaseNotes,
                    htmlUrl = htmlUrl,
                    apkDownloadUrl = apkUrl,
                    apkFileName = apkFileName,
                    apkSizeBytes = apkSize
                )
                val next = AppUpdateState.UpdateAvailable(current, info)
                _state.value = next
                val isFirstTimeSeeingThisRelease = VersionComparator.normalize(prevKnown) != versionName
                if (postNotificationIfNew && (isFirstTimeSeeingThisRelease || !manual)) {
                    if (notificationCenter != null) {
                        notificationCenter.postUpdateAvailable(info)
                    } else {
                        postUpdateNotification(info)
                    }
                }
                next
            } else {
                val next = AppUpdateState.UpToDate(current)
                _state.value = next
                next
            }
        }.onFailure { err ->
            if (manual) {
                _state.value = AppUpdateState.Error(err.localizedMessage ?: "Failed to check for updates.")
            } else if (_state.value is AppUpdateState.Checking) {
                _state.value = AppUpdateState.Idle
            }
        }
    }

    suspend fun downloadAndInstall(release: GitHubReleaseInfo): Result<File> = withContext(Dispatchers.IO) {
        if (release.apkDownloadUrl.isBlank()) {
            val err = IllegalStateException("This GitHub release has no APK asset attached.")
            _state.value = AppUpdateState.Error(err.message!!)
            return@withContext Result.failure(err)
        }

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        updatesDir.listFiles()?.forEach { old ->
            if (old.name != release.apkFileName) old.delete()
        }
        val destFile = File(updatesDir, release.apkFileName)
        val tmpFile = File(updatesDir, "${release.apkFileName}.part")

        _state.value = AppUpdateState.Downloading(
            release = release,
            progressPercent = 0,
            downloadedBytes = 0L,
            totalBytes = release.apkSizeBytes
        )
        com.example.notifications.DownloadForegroundService.updateProgress(
            context = context,
            taskId = com.example.notifications.DownloadForegroundService.TASK_APK_UPDATE,
            title = "Downloading LibreSave ${release.tagName}",
            detail = "Connecting to GitHub...",
            progressPercent = 0,
            indeterminate = true
        )

        try {
            val req = Request.Builder()
                .url(release.apkDownloadUrl)
                .header("User-Agent", "LibreSave-Android/${currentVersionName()}")
                .build()
            val call = downloadClient.newCall(req)
            activeDownloadCall = call

            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("Download failed (HTTP ${resp.code}).")
                }
                val body = resp.body ?: error("Empty APK response.")
                val total = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
                var downloaded = 0L
                var lastEmit = 0L
                var lastNotif = 0L
                var lastSpeedBytes = 0L
                var lastSpeedMs = System.currentTimeMillis()
                var speedBps = 0.0

                body.byteStream().use { input ->
                    FileOutputStream(tmpFile).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            val speedDt = now - lastSpeedMs
                            if (speedDt >= 600L) {
                                speedBps = ((downloaded - lastSpeedBytes) * 1000.0) / speedDt.coerceAtLeast(1L)
                                lastSpeedBytes = downloaded
                                lastSpeedMs = now
                            }
                            val pct = if (total > 0L) {
                                ((downloaded * 100L) / total).toInt().coerceIn(0, 99)
                            } else 0
                            if (now - lastEmit >= 160L) {
                                lastEmit = now
                                _state.value = AppUpdateState.Downloading(
                                    release = release,
                                    progressPercent = pct,
                                    downloadedBytes = downloaded,
                                    totalBytes = total
                                )
                            }
                            if (now - lastNotif >= 450L) {
                                lastNotif = now
                                com.example.notifications.DownloadForegroundService.updateProgress(
                                    context = context,
                                    taskId = com.example.notifications.DownloadForegroundService.TASK_APK_UPDATE,
                                    title = "Downloading LibreSave ${release.tagName}",
                                    detail = com.example.notifications.DownloadForegroundService.formatProgressDetail(
                                        downloadedBytes = downloaded,
                                        totalBytes = total,
                                        bytesPerSec = speedBps,
                                        fallbackStage = "Downloading APK..."
                                    ),
                                    progressPercent = pct,
                                    indeterminate = total <= 0L
                                )
                            }
                        }
                        out.flush()
                    }
                }
            }

            if (destFile.exists()) destFile.delete()
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.copyTo(destFile, overwrite = true)
                tmpFile.delete()
            }

            com.example.notifications.DownloadForegroundService.finishTask(
                context,
                com.example.notifications.DownloadForegroundService.TASK_APK_UPDATE
            )
            triggerInstall(destFile, release)
            Result.success(destFile)
        } catch (e: CancellationException) {
            tmpFile.delete()
            _state.value = AppUpdateState.UpdateAvailable(currentVersionName(), release)
            throw e
        } catch (e: Exception) {
            tmpFile.delete()
            val msg = e.localizedMessage ?: "APK download failed."
            _state.value = AppUpdateState.Error(msg)
            notificationCenter?.postDownloadResult(
                title = "Update download failed",
                message = msg,
                isError = true
            )
            Result.failure(e)
        } finally {
            activeDownloadCall = null
            com.example.notifications.DownloadForegroundService.finishTask(
                context,
                com.example.notifications.DownloadForegroundService.TASK_APK_UPDATE
            )
        }
    }

    fun cancelDownload() {
        activeDownloadCall?.cancel()
        activeDownloadCall = null
        com.example.notifications.DownloadForegroundService.finishTask(
            context,
            com.example.notifications.DownloadForegroundService.TASK_APK_UPDATE
        )
        val cur = _state.value
        if (cur is AppUpdateState.Downloading) {
            _state.value = AppUpdateState.UpdateAvailable(currentVersionName(), cur.release)
        }
    }

    fun triggerInstall(apkFile: File, release: GitHubReleaseInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            _state.value = AppUpdateState.ReadyToInstall(
                release = release,
                apkFile = apkFile,
                needsUnknownSourcesPermission = true
            )
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(settingsIntent) }
            return false
        }

        _state.value = AppUpdateState.ReadyToInstall(
            release = release,
            apkFile = apkFile,
            needsUnknownSourcesPermission = false
        )

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return true
    }

    fun postUpdateNotification(release: GitHubReleaseInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureNotificationChannel()

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_UPDATES, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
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
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_UPDATES,
                "App Updates",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifies when a new LibreSave release is published on GitHub."
            }
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val GITHUB_RELEASES_LATEST_URL = "https://api.github.com/repos/RehmTheGreat/LibreSave/releases/latest"
        const val RELEASES_PAGE_URL = "https://github.com/RehmTheGreat/LibreSave/releases"
        const val EXTRA_OPEN_UPDATES = "open_updates"
        const val CHANNEL_UPDATES = "libresave_updates"
        const val WORK_NAME = "libresave_update_check"
        private const val NOTIFICATION_ID = 4201
        private const val LAUNCH_CHECK_THROTTLE_MS = 4L * 60L * 60L * 1000L // 4 hours
    }
}

