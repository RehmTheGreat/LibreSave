package com.example.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.LibreSaveApplication
import com.example.ai.AiChatTurn
import com.example.ai.ClarificationGroup
import com.example.ai.ProposedAgentAction
import com.example.capture.HistoricalSmsScanner
import com.example.data.model.CategoryEntity
import com.example.data.model.ChatMessageEntity
import com.example.data.model.LocalModelEntity
import com.example.data.model.LocalRuntimeType
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.ModelDownloadStatus
import com.example.data.model.RawAlertEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TxSource
import com.example.data.model.TxType
import com.example.data.prefs.AccentPalette
import com.example.data.prefs.AiProviderType
import com.example.data.prefs.AppSettings
import com.example.data.prefs.ThemeMode
import com.example.parser.StagedTransaction
import com.example.parser.StatementParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.roundToLong

data class ImportWizardState(
    val isProcessing: Boolean = false,
    val statusText: String = "",
    val errorText: String? = null,
    val stagedRows: List<StagedTransaction> = emptyList(),
    val clarificationQueue: List<ClarificationGroup> = emptyList(),
    val lastCommitSummary: String? = null
)

data class AgentUiState(
    val isStreaming: Boolean = false,
    val streamingBuffer: String = "",
    val errorMessage: String? = null
)

data class SyncBannerState(
    val isBusy: Boolean = false,
    val message: String? = null,
    val isError: Boolean = false
)

class LibreSaveViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as LibreSaveApplication
    private val repository = app.ledgerRepository
    private val settingsRepo = app.settingsRepository
    private val serverClient = app.serverBackupClient
    private val agentEngine = app.financialAgentEngine
    private val aiRouter = app.aiProviderRouter
    private val localModelManager = app.localModelManager
    private val chatGptOAuth = app.chatGptOAuthManager
    private val alertIngestion = app.alertIngestionManager

    val settings: StateFlow<AppSettings> = settingsRepo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    val transactions: StateFlow<List<TransactionEntity>> = repository.transactionsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val categories: StateFlow<List<CategoryEntity>> = repository.categoriesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val rules: StateFlow<List<MerchantRuleEntity>> = repository.rulesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentAlerts: StateFlow<List<RawAlertEntity>> = repository.alertsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val chatMessages: StateFlow<List<ChatMessageEntity>> = repository.chatMessagesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val localModels: StateFlow<List<LocalModelEntity>> = repository.localModelsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val nowCal = Calendar.getInstance()
    private val _selectedYear = MutableStateFlow(nowCal.get(Calendar.YEAR))
    val selectedYear: StateFlow<Int> = _selectedYear.asStateFlow()

    private val _selectedMonth = MutableStateFlow(nowCal.get(Calendar.MONTH))
    val selectedMonth: StateFlow<Int> = _selectedMonth.asStateFlow()

    private val _selectedCategoryFilter = MutableStateFlow<String?>(null)
    val selectedCategoryFilter: StateFlow<String?> = _selectedCategoryFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _importState = MutableStateFlow(ImportWizardState())
    val importState: StateFlow<ImportWizardState> = _importState.asStateFlow()

    private val _agentState = MutableStateFlow(AgentUiState())
    val agentState: StateFlow<AgentUiState> = _agentState.asStateFlow()

    private val _syncState = MutableStateFlow(SyncBannerState())
    val syncState: StateFlow<SyncBannerState> = _syncState.asStateFlow()

    fun activeModelBadge(s: AppSettings): String = aiRouter.activeModelBadge(s)

    fun shiftMonth(delta: Int) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, _selectedYear.value)
            set(Calendar.MONTH, _selectedMonth.value)
            set(Calendar.DAY_OF_MONTH, 1)
            add(Calendar.MONTH, delta)
        }
        _selectedYear.value = cal.get(Calendar.YEAR)
        _selectedMonth.value = cal.get(Calendar.MONTH)
    }

    fun setCategoryFilter(categoryId: String?) {
        _selectedCategoryFilter.value = categoryId
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun clearSyncBanner() {
        _syncState.value = SyncBannerState()
    }

    // --- Manual Transaction CRUD ---

    fun saveTransaction(
        existingId: Long?,
        amountMajor: Double,
        type: String,
        merchant: String,
        categoryId: String,
        note: String,
        timestampMillis: Long
    ) {
        if (amountMajor <= 0.0) return
        viewModelScope.launch {
            val minor = (amountMajor * 100.0).roundToLong()
            if (existingId != null && existingId > 0L) {
                val existing = transactions.value.firstOrNull { it.id == existingId }
                if (existing != null) {
                    repository.updateTransaction(
                        existing.copy(
                            amountMinor = minor,
                            type = type,
                            merchant = merchant.trim().ifBlank { "Entry" },
                            categoryId = categoryId,
                            note = note.trim(),
                            timestampMillis = timestampMillis,
                            needsReview = false
                        )
                    )
                }
            } else {
                repository.addTransaction(
                    amountMinor = minor,
                    type = type,
                    merchant = merchant.trim().ifBlank { "Entry" },
                    categoryId = categoryId,
                    note = note.trim(),
                    timestampMillis = timestampMillis,
                    source = TxSource.MANUAL
                )
            }
            maybeAutoBackup()
        }
    }

    fun deleteTransaction(id: Long) {
        viewModelScope.launch {
            repository.deleteTransaction(id)
            maybeAutoBackup()
        }
    }

    fun addCustomCategory(name: String, type: String, colorHex: Long) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.addCustomCategory(name, type, colorHex)
        }
    }

    fun deleteMerchantRule(id: Long) {
        viewModelScope.launch { repository.deleteRule(id) }
    }

    // --- Statement Import (CSV / PDF) + Interactive AI Clarification ---

    fun importCsvStatement(uri: Uri) {
        viewModelScope.launch {
            _importState.value = ImportWizardState(isProcessing = true, statusText = "Parsing CSV statement...")
            val parsed = StatementParser.parseCsvUri(app, uri)
            parsed.onFailure { err ->
                _importState.value = ImportWizardState(errorText = err.localizedMessage ?: "Failed to parse CSV")
            }.onSuccess { rows ->
                if (rows.isEmpty()) {
                    _importState.value = ImportWizardState(errorText = "No valid transaction rows found in CSV.")
                    return@onSuccess
                }
                runAiClassificationOnStaged(rows)
            }
        }
    }

    fun importPdfStatement(uri: Uri) {
        viewModelScope.launch {
            _importState.value = ImportWizardState(isProcessing = true, statusText = "Extracting PDF statement...")
            val extracted = StatementParser.extractPdfUri(app, uri)
            extracted.onFailure { err ->
                _importState.value = ImportWizardState(errorText = err.localizedMessage ?: "Failed to read PDF")
            }.onSuccess { pdf ->
                val rows = if (pdf.heuristicRows.isNotEmpty()) {
                    pdf.heuristicRows
                } else {
                    _importState.value = ImportWizardState(
                        isProcessing = true,
                        statusText = "Using active AI model to extract transactions from PDF..."
                    )
                    val s = settingsRepo.getSettingsOnce()
                    val aiExtracted = agentEngine.extractTransactionsFromPdfWithAi(
                        extractedText = pdf.extractedText,
                        pageJpegs = pdf.renderedPageJpegs,
                        settings = s
                    )
                    aiExtracted.getOrElse { err ->
                        _importState.value = ImportWizardState(
                            errorText = "PDF had no plain-text table and AI extraction failed: ${err.localizedMessage}. Configure an AI key or on-device model in Settings."
                        )
                        return@onSuccess
                    }
                }
                if (rows.isEmpty()) {
                    _importState.value = ImportWizardState(errorText = "No transactions could be extracted from this PDF.")
                    return@onSuccess
                }
                runAiClassificationOnStaged(rows)
            }
        }
    }

    private suspend fun runAiClassificationOnStaged(rows: List<StagedTransaction>) {
        _importState.value = ImportWizardState(
            isProcessing = true,
            statusText = "Running AI classifier & grouping ambiguous merchants (${rows.size} rows)..."
        )
        val s = settingsRepo.getSettingsOnce()
        val (classified, questions) = agentEngine.classifyStatementRowsWithAi(rows, s)
        _importState.value = ImportWizardState(
            isProcessing = false,
            statusText = "Ready to review ${classified.size} transactions (${questions.size} group${if (questions.size == 1) "" else "s"} need your input)",
            stagedRows = classified,
            clarificationQueue = questions
        )
    }

    fun answerClarification(
        group: ClarificationGroup,
        displayMerchant: String,
        categoryId: String,
        userExplanation: String
    ) {
        viewModelScope.launch {
            val cleanMerchant = displayMerchant.trim().ifBlank { group.sampleMerchant }
            repository.saveMerchantRuleAndApply(
                rawPattern = group.patternKey,
                displayMerchant = cleanMerchant,
                categoryId = categoryId,
                explanation = userExplanation,
                createdFrom = "AI_CLARIFY"
            )
            _importState.update { state ->
                val updatedRows = state.stagedRows.map { row ->
                    if (row.patternKey == group.patternKey) {
                        row.copy(
                            merchant = cleanMerchant,
                            categoryId = categoryId,
                            confidence = 1.0f,
                            needsClarification = false
                        )
                    } else row
                }
                val remainingQ = state.clarificationQueue.filterNot { it.patternKey == group.patternKey }
                state.copy(
                    stagedRows = updatedRows,
                    clarificationQueue = remainingQ,
                    statusText = "Saved permanent rule for \"$cleanMerchant\" (${group.count} rows updated)"
                )
            }
        }
    }

    fun skipClarification(patternKey: String) {
        _importState.update { state ->
            state.copy(clarificationQueue = state.clarificationQueue.filterNot { it.patternKey == patternKey })
        }
    }

    fun commitStagedImport() {
        viewModelScope.launch {
            val staged = _importState.value.stagedRows
            if (staged.isEmpty()) return@launch
            var inserted = 0
            var skipped = 0
            staged.forEach { row ->
                val id = repository.addTransaction(
                    amountMinor = row.amountMinor,
                    type = row.type,
                    merchant = row.merchant,
                    categoryId = row.categoryId,
                    note = "Imported from ${row.source}",
                    rawDescription = row.rawDescription,
                    timestampMillis = row.timestampMillis,
                    source = row.source,
                    needsReview = row.needsClarification
                )
                if (id > 0L) inserted++ else skipped++
            }
            _importState.value = ImportWizardState(
                lastCommitSummary = "Imported $inserted transaction(s) into your ledger ($skipped duplicate(s) skipped)."
            )
            maybeAutoBackup()
        }
    }

    fun clearStagedImport() {
        _importState.value = ImportWizardState()
    }

    // --- Bank Notifications & Direct SMS Capture ---

    fun testSampleAlert(sourceType: String, senderOrApp: String, messageBody: String) {
        if (messageBody.isBlank()) return
        viewModelScope.launch {
            val res = alertIngestion.ingest(
                sourceType = sourceType,
                sourceOrigin = senderOrApp.ifBlank { if (sourceType == "SMS") "BANK-SMS" else "com.bank.app" },
                title = senderOrApp.ifBlank { "Bank Alert" },
                body = messageBody
            )
            _syncState.value = SyncBannerState(message = res.summary, isError = res.status == "IGNORED")
            maybeAutoBackup()
        }
    }

    fun scanHistoricalSms(daysBack: Int = 60) {
        viewModelScope.launch {
            _syncState.value = SyncBannerState(isBusy = true, message = "Scanning past $daysBack days of bank SMS...")
            val res = HistoricalSmsScanner.scanInbox(app, alertIngestion, daysBack)
            res.onSuccess { sum ->
                _syncState.value = SyncBannerState(
                    message = "Scanned ${sum.scannedMessages} SMS: imported ${sum.importedCount}, review ${sum.needsReviewCount}, skipped ${sum.duplicateCount} duplicates."
                )
                maybeAutoBackup()
            }.onFailure { err ->
                _syncState.value = SyncBannerState(
                    message = err.localizedMessage ?: "SMS scan failed.",
                    isError = true
                )
            }
        }
    }

    fun clearAlertLogs() {
        viewModelScope.launch { repository.clearAlerts() }
    }

    // --- AI Financial Agent ---

    fun sendAgentPrompt(userText: String) {
        val clean = userText.trim()
        if (clean.isEmpty() || _agentState.value.isStreaming) return

        viewModelScope.launch {
            _agentState.value = AgentUiState(isStreaming = true, streamingBuffer = "")
            val historySnapshot = chatMessages.value.takeLast(12).map {
                AiChatTurn(role = if (it.role == "USER") "user" else "assistant", content = it.content)
            }
            repository.addChatMessage(
                ChatMessageEntity(role = "USER", content = clean)
            )

            try {
                val s = settingsRepo.getSettingsOnce()
                val systemPrompt = agentEngine.buildSystemContextPrompt(s)
                val result = aiRouter.streamChat(
                    settings = s,
                    systemPrompt = systemPrompt,
                    history = historySnapshot,
                    userPrompt = clean,
                    onToken = { delta ->
                        _agentState.update { it.copy(streamingBuffer = it.streamingBuffer + delta) }
                    }
                )
                val (cleanReply, action) = agentEngine.extractProposedAction(result.text)
                val actionJson = action?.let {
                    JSONObject().apply {
                        put("actionType", it.actionType)
                        put("summary", it.summary)
                        put("payload", it.payload)
                    }.toString()
                }
                repository.addChatMessage(
                    ChatMessageEntity(
                        role = "ASSISTANT",
                        content = cleanReply.ifBlank { action?.summary ?: result.text },
                        modelLabel = result.modelLabel,
                        tokensPerSec = result.tokensPerSec,
                        proposedActionJson = actionJson
                    )
                )
                _agentState.value = AgentUiState()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _agentState.value = AgentUiState(
                    isStreaming = false,
                    errorMessage = e.localizedMessage ?: "AI request failed. Check your active provider in Settings."
                )
            }
        }
    }

    fun applyAgentAction(message: ChatMessageEntity) {
        val raw = message.proposedActionJson ?: return
        viewModelScope.launch {
            val parsed = runCatching {
                val obj = JSONObject(raw)
                ProposedAgentAction(
                    actionType = obj.getString("actionType"),
                    summary = obj.getString("summary"),
                    payload = obj.getJSONObject("payload")
                )
            }.getOrNull() ?: return@launch

            val res = agentEngine.executeProposedAction(parsed)
            res.onSuccess { msg ->
                repository.updateChatActionState(message.id, applied = true, dismissed = false)
                _syncState.value = SyncBannerState(message = msg)
                maybeAutoBackup()
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "Action failed", isError = true)
            }
        }
    }

    fun dismissAgentAction(message: ChatMessageEntity) {
        viewModelScope.launch {
            repository.updateChatActionState(message.id, applied = false, dismissed = true)
        }
    }

    fun clearChatHistory() {
        viewModelScope.launch { repository.clearChat() }
    }

    // --- Settings, Providers, ChatGPT OAuth & On-Device Local Models ---

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch { settingsRepo.update(transform) }
    }

    fun setThemeMode(mode: ThemeMode) = updateSettings { it.copy(themeMode = mode) }
    fun setDynamicColor(enabled: Boolean) = updateSettings { it.copy(useDynamicColor = enabled) }
    fun setAmoledBlack(enabled: Boolean) = updateSettings { it.copy(amoledBlack = enabled) }
    fun setAccentPalette(palette: AccentPalette) = updateSettings { it.copy(accentPalette = palette) }
    fun setCompactMode(enabled: Boolean) = updateSettings { it.copy(compactMode = enabled) }
    fun setMonthlyCap(capMajor: Double) {
        if (capMajor <= 0.0) return
        updateSettings { it.copy(monthlyCapMinor = (capMajor * 100.0).roundToLong()) }
    }
    fun setCurrencySymbol(symbol: String) {
        if (symbol.isBlank()) return
        updateSettings { it.copy(currencySymbol = symbol.trim().take(4)) }
    }
    fun setActiveProvider(provider: AiProviderType) = updateSettings { it.copy(activeProvider = provider) }

    fun toggleWatchedPackage(pkg: String) {
        updateSettings { s ->
            val next = s.watchedPackages.toMutableSet()
            if (pkg in next) next.remove(pkg) else next.add(pkg)
            s.copy(watchedPackages = next)
        }
    }

    fun startChatGptOAuth(clientId: String, onLaunchIntent: (Intent) -> Unit) {
        viewModelScope.launch {
            val res = chatGptOAuth.buildAuthorizationIntent(clientId)
            res.onSuccess { intent -> onLaunchIntent(intent) }
                .onFailure { err ->
                    _syncState.value = SyncBannerState(message = err.localizedMessage ?: "OAuth launch failed", isError = true)
                }
        }
    }

    fun handleChatGptCallback(uri: Uri) {
        viewModelScope.launch {
            _syncState.value = SyncBannerState(isBusy = true, message = "Completing Sign in with ChatGPT...")
            val res = chatGptOAuth.handleCallbackUri(uri)
            res.onSuccess { tok ->
                _syncState.value = SyncBannerState(message = "Signed in with ChatGPT (${tok.accountLabel})")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "ChatGPT sign-in failed", isError = true)
            }
        }
    }

    fun disconnectChatGpt() {
        updateSettings {
            it.copy(chatGptAccessToken = "", chatGptRefreshToken = "", chatGptAccountLabel = "")
        }
    }

    fun downloadLocalModel(model: LocalModelEntity, url: String) {
        viewModelScope.launch {
            _syncState.value = SyncBannerState(isBusy = true, message = "Downloading ${model.displayName}...")
            val res = localModelManager.downloadModelFromUrl(model, url)
            res.onSuccess { file ->
                updateSettings {
                    it.copy(
                        activeLocalModelId = model.id,
                        activeProvider = AiProviderType.LOCAL_MEDIAPIPE
                    )
                }
                _syncState.value = SyncBannerState(message = "Downloaded ${model.displayName} (${file.length() / (1024 * 1024)} MB)")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "Download failed", isError = true)
            }
        }
    }

    fun importLocalModelFromUri(model: LocalModelEntity, uri: Uri) {
        viewModelScope.launch {
            _syncState.value = SyncBannerState(isBusy = true, message = "Importing ${model.displayName}...")
            val res = localModelManager.importLocalModelFile(model, uri)
            res.onSuccess { file ->
                updateSettings {
                    it.copy(
                        activeLocalModelId = model.id,
                        activeProvider = AiProviderType.LOCAL_MEDIAPIPE
                    )
                }
                _syncState.value = SyncBannerState(message = "Imported ${model.displayName} (${file.length() / (1024 * 1024)} MB)")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "Import failed", isError = true)
            }
        }
    }

    fun deleteLocalModelFile(model: LocalModelEntity) {
        viewModelScope.launch {
            localModelManager.deleteDownloadedFile(model)
            _syncState.value = SyncBannerState(message = "Removed local model file for ${model.displayName}")
        }
    }

    fun addCustomLocalModel(
        displayName: String,
        modelIdentifier: String,
        runtimeType: String,
        downloadUrl: String
    ) {
        if (displayName.isBlank()) return
        viewModelScope.launch {
            val id = "custom_${System.currentTimeMillis()}"
            repository.upsertLocalModel(
                LocalModelEntity(
                    id = id,
                    displayName = displayName.trim(),
                    variantTag = "Custom Uncensored / Local",
                    quantization = "4-bit",
                    runtimeType = runtimeType,
                    modelIdentifier = modelIdentifier.trim().ifBlank { displayName.trim() },
                    downloadUrl = downloadUrl.trim(),
                    status = if (runtimeType == LocalRuntimeType.LOCALHOST_GGUF) ModelDownloadStatus.READY else ModelDownloadStatus.NOT_DOWNLOADED
                )
            )
            _syncState.value = SyncBannerState(message = "Added local model preset: $displayName")
        }
    }

    // --- 16-Digit Account Self-Hosted Server Backup & Local JSON/CSV ---

    fun testBackupServer(url: String) {
        viewModelScope.launch {
            updateSettings { it.copy(serverBaseUrl = url.trim()) }
            _syncState.value = SyncBannerState(isBusy = true, message = "Checking LibreSave server...")
            serverClient.checkHealth(url).onSuccess { ok ->
                _syncState.value = SyncBannerState(message = ok)
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "Server unreachable", isError = true)
            }
        }
    }

    fun create16DigitServerAccount(url: String) {
        viewModelScope.launch {
            _syncState.value = SyncBannerState(isBusy = true, message = "Creating 16-digit account on server...")
            serverClient.createAccount(url).onSuccess { account16 ->
                settingsRepo.update { it.copy(serverBaseUrl = url.trim(), accountNumber16 = account16) }
                _syncState.value = SyncBannerState(message = "Created 16-digit account! Save it safely.")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "Account creation failed", isError = true)
            }
        }
    }

    fun signIn16DigitAccount(url: String, account16: String) {
        viewModelScope.launch {
            _syncState.value = SyncBannerState(isBusy = true, message = "Verifying 16-digit account...")
            serverClient.verifyAccount(url, account16).onSuccess { info ->
                settingsRepo.update {
                    it.copy(
                        serverBaseUrl = url.trim(),
                        accountNumber16 = info.accountNumber16,
                        lastServerSyncMillis = info.lastBackupAt ?: it.lastServerSyncMillis
                    )
                }
                _syncState.value = SyncBannerState(
                    message = if (info.lastBackupAt != null) "Signed in! Server backup found — tap Restore to pull." else "Signed in! Ready to back up."
                )
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "Sign-in failed", isError = true)
            }
        }
    }

    fun pushServerBackup() {
        viewModelScope.launch {
            val s = settingsRepo.getSettingsOnce()
            if (s.serverBaseUrl.isBlank() || s.accountNumber16.length != 16) {
                _syncState.value = SyncBannerState(message = "Configure server URL and 16-digit account first.", isError = true)
                return@launch
            }
            _syncState.value = SyncBannerState(isBusy = true, message = "Uploading full backup to your server...")
            val json = repository.exportFullBackupJson()
            serverClient.pushBackup(s.serverBaseUrl, s.accountNumber16, json).onSuccess { updatedAt ->
                settingsRepo.update { it.copy(lastServerSyncMillis = updatedAt) }
                _syncState.value = SyncBannerState(message = "Server backup complete (ledger, keys & model settings saved).")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "Backup failed", isError = true)
            }
        }
    }

    fun pullServerBackup() {
        viewModelScope.launch {
            val s = settingsRepo.getSettingsOnce()
            if (s.serverBaseUrl.isBlank() || s.accountNumber16.length != 16) {
                _syncState.value = SyncBannerState(message = "Enter server URL and 16-digit account first.", isError = true)
                return@launch
            }
            _syncState.value = SyncBannerState(isBusy = true, message = "Downloading backup from your server...")
            serverClient.pullBackup(s.serverBaseUrl, s.accountNumber16).onSuccess { json ->
                val summary = repository.importFullBackupJson(json)
                settingsRepo.update { it.copy(lastServerSyncMillis = System.currentTimeMillis()) }
                _syncState.value = SyncBannerState(
                    message = "Restored ${summary.transactionsImported} new transactions, ${summary.rulesRestored} rules & API settings."
                )
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "Restore failed", isError = true)
            }
        }
    }

    fun signOut16DigitAccount() {
        updateSettings { it.copy(accountNumber16 = "", autoBackupEnabled = false) }
    }

    private suspend fun maybeAutoBackup() {
        val s = settingsRepo.getSettingsOnce()
        if (s.autoBackupEnabled && s.serverBaseUrl.isNotBlank() && s.accountNumber16.length == 16) {
            runCatching {
                val json = repository.exportFullBackupJson()
                serverClient.pushBackup(s.serverBaseUrl, s.accountNumber16, json).onSuccess { ts ->
                    settingsRepo.update { it.copy(lastServerSyncMillis = ts) }
                }
            }
        }
    }

    fun exportJsonToUri(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val json = repository.exportFullBackupJson()
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
                        ?: error("Could not open file for writing.")
                }
            }.onSuccess {
                _syncState.value = SyncBannerState(message = "Exported full JSON backup.")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "JSON export failed", isError = true)
            }
        }
    }

    fun exportCsvToUri(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val csv = repository.exportTransactionsCsv()
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray()) }
                        ?: error("Could not open CSV file for writing.")
                }
            }.onSuccess {
                _syncState.value = SyncBannerState(message = "Exported ledger CSV.")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "CSV export failed", isError = true)
            }
        }
    }

    fun importJsonFromUri(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val text = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("Could not read JSON file.")
                }
                repository.importFullBackupJson(text)
            }.onSuccess { sum ->
                _syncState.value = SyncBannerState(
                    message = "Imported ${sum.transactionsImported} transaction(s) & ${sum.rulesRestored} merchant rule(s)."
                )
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "JSON import failed", isError = true)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        localModelManager.closeEngine()
    }
}
