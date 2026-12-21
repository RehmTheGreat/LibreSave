package com.example

import android.app.Application
import com.example.ai.AiProviderRouter
import com.example.ai.ChatGptOAuthManager
import com.example.ai.FinancialAgentEngine
import com.example.ai.LocalModelManager
import com.example.ai.ModelCatalogFetcher
import com.example.capture.AlertIngestionManager
import com.example.capture.NotificationProxyManager
import com.example.capture.ProxyKeepAliveService
import com.example.data.local.LibreSaveDatabase
import com.example.data.prefs.AppSettingsRepository
import com.example.data.repository.LedgerRepository
import com.example.data.sync.ServerBackupClient
import com.example.notifications.LibreSaveNotificationCenter
import com.example.notifications.SubscriptionReminderWorker
import com.example.updater.AppUpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class LibreSaveApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: LibreSaveDatabase
        private set
    lateinit var settingsRepository: AppSettingsRepository
        private set
    lateinit var ledgerRepository: LedgerRepository
        private set
    lateinit var notificationCenter: LibreSaveNotificationCenter
        private set
    lateinit var serverBackupClient: ServerBackupClient
        private set
    lateinit var alertIngestionManager: AlertIngestionManager
        private set
    lateinit var notificationProxyManager: NotificationProxyManager
        private set
    lateinit var localModelManager: LocalModelManager
        private set
    lateinit var chatGptOAuthManager: ChatGptOAuthManager
        private set
    lateinit var modelCatalogFetcher: ModelCatalogFetcher
        private set
    lateinit var aiProviderRouter: AiProviderRouter
        private set
    lateinit var financialAgentEngine: FinancialAgentEngine
        private set
    lateinit var appUpdateManager: AppUpdateManager
        private set

    override fun onCreate() {
        super.onCreate()
        database = LibreSaveDatabase.getInstance(this)
        settingsRepository = AppSettingsRepository(this)
        ledgerRepository = LedgerRepository(database, settingsRepository)
        notificationCenter = LibreSaveNotificationCenter(this, settingsRepository).apply {
            ensureAllChannels()
        }
        serverBackupClient = ServerBackupClient()
        alertIngestionManager = AlertIngestionManager(
            repository = ledgerRepository,
            settingsRepository = settingsRepository,
            notificationCenter = notificationCenter
        )
        notificationProxyManager = NotificationProxyManager(this, settingsRepository)
        localModelManager = LocalModelManager(this, ledgerRepository, notificationCenter)
        chatGptOAuthManager = ChatGptOAuthManager(settingsRepository)
        modelCatalogFetcher = ModelCatalogFetcher(settingsRepository, chatGptOAuthManager)
        aiProviderRouter = AiProviderRouter(
            repository = ledgerRepository,
            localModelManager = localModelManager,
            chatGptOAuthManager = chatGptOAuthManager,
            modelCatalogFetcher = modelCatalogFetcher
        )
        financialAgentEngine = FinancialAgentEngine(ledgerRepository, settingsRepository, aiProviderRouter)
        appUpdateManager = AppUpdateManager(this, settingsRepository, notificationCenter)

        appScope.launch {
            ledgerRepository.ensureSeeded()
            val settings = settingsRepository.getSettingsOnce()
            appUpdateManager.schedulePeriodicChecks(settings.autoCheckUpdates)
            SubscriptionReminderWorker.scheduleDaily(this@LibreSaveApplication)
            SubscriptionReminderWorker.runImmediateCheck(this@LibreSaveApplication)
        }
        // Ensure 24/7 notification proxy keepalive starts as soon as the app process exists.
        ProxyKeepAliveService.start(this)
    }
}

