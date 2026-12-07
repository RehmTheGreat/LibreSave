package com.example.updater

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.LibreSaveApplication

class UpdateCheckWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? LibreSaveApplication ?: return Result.success()
        val settings = app.settingsRepository.getSettingsOnce()
        if (!settings.autoCheckUpdates) return Result.success()

        return app.appUpdateManager.checkForUpdates(
            manual = false,
            postNotificationIfNew = true
        ).fold(
            onSuccess = { Result.success() },
            onFailure = { Result.retry() }
        )
    }
}
