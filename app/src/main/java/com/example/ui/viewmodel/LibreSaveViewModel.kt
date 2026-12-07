package com.example.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.LibreSaveApplication
import com.example.ai.AiChatTurn
import com.example.ai.ClarificationGroup
import com.example.ai.LocalEngineState
import com.example.ai.ModelDownloadLiveState
import com.example.ai.ProposedAgentAction
import com.example.capture.HistoricalSmsScanner
import com.example.data.model.CategoryEntity
import com.example.data.model.ChatMessageEntity
import com.example.data.model.ClassificationMemoryEntity
import com.example.data.model.IgnoredAlertRuleEntity
import com.example.data.model.LocalModelEntity
import com.example.data.model.MerchantRuleEntity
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
import com.example.updater.AppUpdateState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

data class LedgerDayGroup(
    val header: String,
    val dayNetMinor: Long,
    val items: List<TransactionEntity>
)

data class LedgerDerivedState(
    val monthLabel: String = "",
    val monthCount: Int = 0,
    val spendingCount: Int = 0,
    val nonExpenseCount: Int = 0,
    val dayGroups: List<LedgerDayGroup> = emptyList(),
    val nonExpenseDayGroups: List<LedgerDayGroup> = emptyList(),
    val totalSpentMinor: Long = 0L,
    val totalIncomeMinor: Long = 0L,
    val totalNonExpenseMinor: Long = 0L,
    val netMinor: Long = 0L,
    val capMinor: Long = 200_000L,
    val capRatio: Float = 0f,
    val remainingCapMinor: Long = 200_000L,
    val daysLeftInMonth: Int = 30,
    val dailySafeMinor: Long = 0L,
    val reviewCount: Int = 0,
    val nonExpenseReviewCount: Int = 0,
    val topCategories: List<Pair<String, Long>> = emptyList(),
    val categoryMap: Map<String, CategoryEntity> = emptyMap()
)

data class ImportFileReport(
    val fileName: String,
    val parsedRows: Int,
    val method: String // "Deterministic", "AI Safeguard", "Needs AI Setup", "Failed"
)

data class ImportWizardState(
    val isProcessing: Boolean = false,
    val statusText: String = "",
    val errorText: String? = null,
    val fileReports: List<ImportFileReport> = emptyList(),
    val filesNeedingAiSetup: List<String> = emptyList(),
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
    private val modelCatalogFetcher = app.modelCatalogFetcher
    private val alertIngestion = app.alertIngestionManager
    private val appUpdateManager = app.appUpdateManager

    val settings: StateFlow<AppSettings> = settingsRepo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    val transactions: StateFlow<List<TransactionEntity>> = repository.transactionsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val categories: StateFlow<List<CategoryEntity>> = repository.categoriesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val rules: StateFlow<List<MerchantRuleEntity>> = repository.rulesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val memories: StateFlow<List<ClassificationMemoryEntity>> = repository.memoriesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val ignoredAlertRules: StateFlow<List<IgnoredAlertRuleEntity>> = repository.ignoredAlertRulesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentAlerts: StateFlow<List<RawAlertEntity>> = repository.alertsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val chatMessages: StateFlow<List<ChatMessageEntity>> = repository.chatMessagesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val localModels: StateFlow<List<LocalModelEntity>> = repository.localModelsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val localEngineState: StateFlow<LocalEngineState> = localModelManager.engineState
    val activeDownloads: StateFlow<Map<String, ModelDownloadLiveState>> = localModelManager.activeDownloads
    val updateState: StateFlow<AppUpdateState> = appUpdateManager.state

    private val nowCal = Calendar.getInstance()
    private val _selectedYearMonth = MutableStateFlow(nowCal.get(Calendar.YEAR) to nowCal.get(Calendar.MONTH))

    private val _ledgerTab = MutableStateFlow(0) // 0 = Spending & Income, 1 = Non-Expenses & Transfers
    val ledgerTab: StateFlow<Int> = _ledgerTab.asStateFlow()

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

    private val _codexLoginPending = MutableStateFlow(false)
    val codexLoginPending: StateFlow<Boolean> = _codexLoginPending.asStateFlow()

    private val _fetchingModelsFor = MutableStateFlow<AiProviderType?>(null)
    val fetchingModelsFor: StateFlow<AiProviderType?> = _fetchingModelsFor.asStateFlow()

    private var codexLoginJob: Job? = null
    private var updateDownloadJob: Job? = null

    val currentVersionName: String
        get() = appUpdateManager.currentVersionName()

    /**
     * Off-main-thread precomputed ledger state separating Spending/Income from Non-Expenses/Transfers
     * so scrolling stays locked at 60/120fps and transfers never distort the Monthly Spending Cap.
     */
    val ledgerState: StateFlow<LedgerDerivedState> = combine(
        transactions,
        categories,
        settings,
        _selectedYearMonth,
        combine(_selectedCategoryFilter, _searchQuery) { cat, query -> cat to query }
    ) { allTxs, cats, s, ym, filterPair ->
        val (year, month) = ym
        val (catFilter, query) = filterPair
        val catMap = cats.associateBy { it.id }

        val cal = Calendar.getInstance()
        val nowYear = cal.get(Calendar.YEAR)
        val nowMonth = cal.get(Calendar.MONTH)
        val nowDay = cal.get(Calendar.DAY_OF_MONTH)

        val spendingTxs = ArrayList<TransactionEntity>(allTxs.size.coerceAtMost(64))
        val nonExpenseTxs = ArrayList<TransactionEntity>(allTxs.size.coerceAtMost(32))
        var totalSpent = 0L
        var totalIncome = 0L
        var totalNonExpense = 0L
        var reviewCount = 0
        var nonExpenseReviewCount = 0
        val catSpend = HashMap<String, Long>()

        for (tx in allTxs) {
            cal.timeInMillis = tx.timestampMillis
            if (cal.get(Calendar.YEAR) == year && cal.get(Calendar.MONTH) == month) {
                if (tx.type == TxType.NON_EXPENSE) {
                    nonExpenseTxs.add(tx)
                    totalNonExpense += tx.amountMinor
                    if (tx.needsReview) nonExpenseReviewCount++
                } else {
                    spendingTxs.add(tx)
                    if (tx.type == TxType.EXPENSE) {
                        totalSpent += tx.amountMinor
                        catSpend[tx.categoryId] = (catSpend[tx.categoryId] ?: 0L) + tx.amountMinor
                    } else {
                        totalIncome += tx.amountMinor
                    }
                    if (tx.needsReview) reviewCount++
                }
            }
        }

        fun applyFilters(list: List<TransactionEntity>): List<TransactionEntity> {
            if (catFilter == null && query.isBlank()) return list
            return list.filter { tx ->
                val matchesCat = when (catFilter) {
                    null -> true
                    "__REVIEW__" -> tx.needsReview
                    else -> tx.categoryId == catFilter
                }
                val matchesQuery = query.isBlank() ||
                    tx.merchant.contains(query, ignoreCase = true) ||
                    tx.note.contains(query, ignoreCase = true) ||
                    tx.rawDescription.contains(query, ignoreCase = true)
                matchesCat && matchesQuery
            }
        }

        fun groupByDay(list: List<TransactionEntity>, isNonExpenseList: Boolean): List<LedgerDayGroup> {
            val dayFmt = SimpleDateFormat("EEE, MMM dd", Locale.US)
            val groupedMap = LinkedHashMap<String, MutableList<TransactionEntity>>()
            for (tx in list) {
                val key = dayFmt.format(Date(tx.timestampMillis))
                groupedMap.getOrPut(key) { ArrayList() }.add(tx)
            }
            return groupedMap.map { (header, items) ->
                var dayNet = 0L
                for (item in items) {
                    dayNet += when {
                        isNonExpenseList -> item.amountMinor
                        item.type == TxType.INCOME -> item.amountMinor
                        else -> -item.amountMinor
                    }
                }
                LedgerDayGroup(header = header, dayNetMinor = dayNet, items = items)
            }
        }

        val spendingGroups = groupByDay(applyFilters(spendingTxs), isNonExpenseList = false)
        val nonExpenseGroups = groupByDay(applyFilters(nonExpenseTxs), isNonExpenseList = true)

        cal.set(Calendar.YEAR, year)
        cal.set(Calendar.MONTH, month)
        cal.set(Calendar.DAY_OF_MONTH, 1)
        val monthLabel = SimpleDateFormat("MMMM yyyy", Locale.US).format(cal.time)
        val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val daysLeft = if (nowYear == year && nowMonth == month) {
            (maxDay - nowDay + 1).coerceAtLeast(1)
        } else {
            maxDay
        }

        val capMinor = s.monthlyCapMinor.coerceAtLeast(100L)
        val remainingCap = capMinor - totalSpent
        val dailySafe = (remainingCap / daysLeft).coerceAtLeast(0L)
        val topCats = catSpend.entries
            .sortedByDescending { it.value }
            .take(4)
            .map { it.key to it.value }

        LedgerDerivedState(
            monthLabel = monthLabel,
            monthCount = spendingTxs.size + nonExpenseTxs.size,
            spendingCount = spendingTxs.size,
            nonExpenseCount = nonExpenseTxs.size,
            dayGroups = spendingGroups,
            nonExpenseDayGroups = nonExpenseGroups,
            totalSpentMinor = totalSpent,
            totalIncomeMinor = totalIncome,
            totalNonExpenseMinor = totalNonExpense,
            netMinor = totalIncome - totalSpent,
            capMinor = capMinor,
            capRatio = totalSpent.toFloat() / capMinor.toFloat(),
            remainingCapMinor = remainingCap,
            daysLeftInMonth = daysLeft,
            dailySafeMinor = dailySafe,
            reviewCount = reviewCount,
            nonExpenseReviewCount = nonExpenseReviewCount,
            topCategories = topCats,
            categoryMap = catMap
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LedgerDerivedState())

    fun activeModelBadge(s: AppSettings, models: List<LocalModelEntity> = localModels.value): String {
        val localName = models.firstOrNull { it.id == s.activeLocalModelId }?.displayName
        return aiRouter.activeModelBadge(s, localName)
    }

    fun setLedgerTab(tab: Int) {
        if (_ledgerTab.value != tab) {
            _ledgerTab.value = tab
            _selectedCategoryFilter.value = null
        }
    }

    fun shiftMonth(delta: Int) {
        val (y, m) = _selectedYearMonth.value
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, y)
            set(Calendar.MONTH, m)
            set(Calendar.DAY_OF_MONTH, 1)
            add(Calendar.MONTH, delta)
        }
        _selectedYearMonth.value = cal.get(Calendar.YEAR) to cal.get(Calendar.MONTH)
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

    /**
     * Battery-saving lifecycle hooks: unload native GGUF model whenever leaving Agent or backgrounding app.
     */
    fun onTabChanged(selectedTab: Int) {
        if (selectedTab != 2 && !_agentState.value.isStreaming) {
            localModelManager.unloadNow()
        }
    }

    fun onAppBackgrounded() {
        if (!_agentState.value.isStreaming) {
            localModelManager.unloadNow()
        }
    }

    // --- Manual Transaction CRUD & Rule Learning ---

    fun saveTransaction(
        existingId: Long?,
        amountMajor: Double,
        type: String,
        merchant: String,
        categoryId: String,
        note: String,
        timestampMillis: Long,
        saveAsRule: Boolean = false
    ) {
        if (amountMajor <= 0.0) return
        viewModelScope.launch {
            val minor = (amountMajor * 100.0).roundToLong()
            val cleanMerchant = merchant.trim().ifBlank { "Entry" }
            if (existingId != null && existingId > 0L) {
                val existing = transactions.value.firstOrNull { it.id == existingId }
                if (existing != null) {
                    repository.updateTransaction(
                        existing.copy(
                            amountMinor = minor,
                            type = type,
                            merchant = cleanMerchant,
                            categoryId = categoryId,
                            note = note.trim(),
                            timestampMillis = timestampMillis,
                            needsReview = false
                        )
                    )
                    if (saveAsRule) {
                        val pattern = existing.rawDescription.ifBlank { cleanMerchant }
                        repository.saveMerchantRuleAndApply(
                            rawPattern = pattern,
                            displayMerchant = cleanMerchant,
                            categoryId = categoryId,
                            targetTxType = type,
                            explanation = "Learned from manual edit",
                            createdFrom = "MANUAL_EDIT"
                        )
                    }
                }
            } else {
                repository.addTransaction(
                    amountMinor = minor,
                    type = type,
                    merchant = cleanMerchant,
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

    fun addClassificationMemory(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            repository.addClassificationMemory(text, createdFrom = "MANUAL")
            _syncState.value = SyncBannerState(message = "Saved classification memory.")
        }
    }

    fun deleteClassificationMemory(id: Long) {
        viewModelScope.launch { repository.deleteClassificationMemory(id) }
    }

    fun addIgnoredAlertRule(pattern: String, matchType: String, deleteExisting: Boolean = false) {
        if (pattern.trim().length < 2) return
        viewModelScope.launch {
            repository.addIgnoredAlertRule(pattern = pattern, matchType = matchType)
            val removed = if (deleteExisting) repository.deleteTransactionsMatchingPattern(pattern) else 0
            _syncState.value = SyncBannerState(
                message = if (removed > 0) {
                    "Blocked \"$pattern\" & removed $removed transaction(s)."
                } else {
                    "Blocked alerts matching \"$pattern\"."
                }
            )
        }
    }

    fun deleteIgnoredAlertRule(id: Long) {
        viewModelScope.launch { repository.deleteIgnoredAlertRule(id) }
    }

    fun reclassifyUncategorized() {
        viewModelScope.launch {
            _syncState.value = SyncBannerState(isBusy = true, message = "Reclassifying uncategorized entries...")
            val count = runCatching { agentEngine.reclassifyExistingUncategorized() }.getOrElse { 0 }
            _syncState.value = SyncBannerState(
                message = if (count > 0) "Reclassified $count transaction(s)." else "All transactions are already up to date."
            )
            maybeAutoBackup()
        }
    }

    // --- Multi-File Statement Import (CSV / PDF) + AI Safeguard + Clarification ---

    fun importCsvStatements(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _importState.value = ImportWizardState(
                isProcessing = true,
                statusText = "Parsing ${uris.size} CSV file${if (uris.size == 1) "" else "s"}..."
            )
            val currentSettings = settingsRepo.getSettingsOnce()
            val usableAi = aiRouter.resolveUsableSettings(currentSettings)

            val allRows = mutableListOf<StagedTransaction>()
            val reports = mutableListOf<ImportFileReport>()
            val needingAiSetup = mutableListOf<String>()
            val errors = mutableListOf<String>()

            uris.forEachIndexed { idx, uri ->
                _importState.update {
                    it.copy(statusText = "Reading CSV ${idx + 1} of ${uris.size}...")
                }
                val parsed = StatementParser.parseCsvUriDetailed(app, uri)
                parsed.onFailure { err ->
                    val msg = err.localizedMessage ?: "Failed to read file #${idx + 1}"
                    errors.add(msg)
                    reports.add(ImportFileReport("CSV #${idx + 1}", 0, "Failed"))
                }.onSuccess { outcome ->
                    if (outcome.rows.isNotEmpty()) {
                        allRows.addAll(outcome.rows)
                        reports.add(ImportFileReport(outcome.fileName, outcome.rows.size, "Deterministic"))
                    } else if (usableAi != null) {
                        // AI Safeguard fallback for unconventional CSV formats
                        _importState.update {
                            it.copy(statusText = "Deterministic parse missed ${outcome.fileName} — running AI safeguard...")
                        }
                        val aiRes = agentEngine.extractTransactionsFromCsvWithAi(
                            fileName = outcome.fileName,
                            rawCsvText = outcome.rawText,
                            settings = usableAi
                        )
                        aiRes.onSuccess { aiRows ->
                            if (aiRows.isNotEmpty()) {
                                allRows.addAll(aiRows)
                                reports.add(ImportFileReport(outcome.fileName, aiRows.size, "AI Safeguard"))
                            } else {
                                errors.add("${outcome.fileName}: AI safeguard found 0 transactions.")
                                reports.add(ImportFileReport(outcome.fileName, 0, "Failed"))
                            }
                        }.onFailure { err ->
                            errors.add("${outcome.fileName}: AI safeguard failed (${err.localizedMessage}).")
                            reports.add(ImportFileReport(outcome.fileName, 0, "Failed"))
                        }
                    } else {
                        // No AI configured: explicitly ask the user to add an AI provider
                        needingAiSetup.add(outcome.fileName)
                        reports.add(ImportFileReport(outcome.fileName, 0, "Needs AI Setup"))
                    }
                }
            }

            if (allRows.isEmpty()) {
                val errText = when {
                    needingAiSetup.isNotEmpty() -> null // Handled by dedicated AI Safeguard prompt card
                    errors.isNotEmpty() -> errors.joinToString("\n")
                    else -> "No valid transaction rows found in the selected CSV file(s)."
                }
                _importState.value = ImportWizardState(
                    isProcessing = false,
                    statusText = if (needingAiSetup.isNotEmpty()) {
                        "${needingAiSetup.size} statement(s) need AI parsing"
                    } else "",
                    errorText = errText,
                    fileReports = reports,
                    filesNeedingAiSetup = needingAiSetup
                )
                return@launch
            }

            runAiClassificationOnStaged(
                rows = allRows,
                reports = reports,
                filesNeedingAiSetup = needingAiSetup,
                warningText = errors.takeIf { it.isNotEmpty() }?.joinToString("\n")
            )
        }
    }

    fun importPdfStatements(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _importState.value = ImportWizardState(
                isProcessing = true,
                statusText = "Extracting ${uris.size} PDF file${if (uris.size == 1) "" else "s"}..."
            )
            val currentSettings = settingsRepo.getSettingsOnce()
            val usableAi = aiRouter.resolveUsableSettings(currentSettings)

            val allRows = mutableListOf<StagedTransaction>()
            val reports = mutableListOf<ImportFileReport>()
            val needingAiSetup = mutableListOf<String>()
            val errors = mutableListOf<String>()

            uris.forEachIndexed { idx, uri ->
                _importState.update {
                    it.copy(statusText = "Reading PDF ${idx + 1} of ${uris.size}...")
                }
                val extracted = StatementParser.extractPdfUri(app, uri)
                extracted.onFailure { err ->
                    errors.add(err.localizedMessage ?: "Failed to read PDF #${idx + 1}")
                    reports.add(ImportFileReport("PDF #${idx + 1}", 0, "Failed"))
                }.onSuccess { pdf ->
                    if (pdf.heuristicRows.isNotEmpty()) {
                        allRows.addAll(pdf.heuristicRows)
                        reports.add(ImportFileReport(pdf.fileName, pdf.heuristicRows.size, "Deterministic"))
                    } else if (usableAi != null) {
                        _importState.update {
                            it.copy(statusText = "Using AI to extract ${pdf.fileName}...")
                        }
                        val aiRes = agentEngine.extractTransactionsFromPdfWithAi(
                            extractedText = pdf.extractedText,
                            pageJpegs = pdf.renderedPageJpegs,
                            settings = usableAi
                        )
                        aiRes.onSuccess { rows ->
                            if (rows.isNotEmpty()) {
                                allRows.addAll(rows)
                                reports.add(ImportFileReport(pdf.fileName, rows.size, "AI Safeguard"))
                            } else {
                                errors.add("${pdf.fileName}: No transactions extracted.")
                                reports.add(ImportFileReport(pdf.fileName, 0, "Failed"))
                            }
                        }.onFailure { err ->
                            errors.add("${pdf.fileName}: ${err.localizedMessage}")
                            reports.add(ImportFileReport(pdf.fileName, 0, "Failed"))
                        }
                    } else {
                        needingAiSetup.add(pdf.fileName)
                        reports.add(ImportFileReport(pdf.fileName, 0, "Needs AI Setup"))
                    }
                }
            }

            if (allRows.isEmpty()) {
                _importState.value = ImportWizardState(
                    isProcessing = false,
                    statusText = if (needingAiSetup.isNotEmpty()) {
                        "${needingAiSetup.size} PDF statement(s) need AI extraction"
                    } else "",
                    errorText = if (needingAiSetup.isEmpty()) {
                        errors.ifEmpty { listOf("No transactions found in selected PDF(s).") }.joinToString("\n")
                    } else null,
                    fileReports = reports,
                    filesNeedingAiSetup = needingAiSetup
                )
                return@launch
            }

            runAiClassificationOnStaged(
                rows = allRows,
                reports = reports,
                filesNeedingAiSetup = needingAiSetup,
                warningText = errors.takeIf { it.isNotEmpty() }?.joinToString("\n")
            )
        }
    }

    private suspend fun runAiClassificationOnStaged(
        rows: List<StagedTransaction>,
        reports: List<ImportFileReport> = emptyList(),
        filesNeedingAiSetup: List<String> = emptyList(),
        warningText: String? = null
    ) {
        _importState.value = ImportWizardState(
            isProcessing = true,
            statusText = "Classifying ${rows.size} rows (Expense / Income / Non-Expense)...",
            fileReports = reports,
            filesNeedingAiSetup = filesNeedingAiSetup
        )
        val s = settingsRepo.getSettingsOnce()
        val (classified, questions) = agentEngine.classifyStatementRowsWithAi(rows, s)
        _importState.value = ImportWizardState(
            isProcessing = false,
            statusText = "${classified.size} rows ready (${questions.size} group${if (questions.size == 1) "" else "s"} to clarify)",
            errorText = warningText,
            fileReports = reports,
            filesNeedingAiSetup = filesNeedingAiSetup,
            stagedRows = classified,
            clarificationQueue = questions
        )
    }

    fun answerClarification(
        group: ClarificationGroup,
        displayMerchant: String,
        txType: String,
        categoryId: String,
        userExplanation: String
    ) {
        viewModelScope.launch {
            val cleanMerchant = displayMerchant.trim().ifBlank { group.sampleMerchant }
            repository.saveMerchantRuleAndApply(
                rawPattern = group.patternKey,
                displayMerchant = cleanMerchant,
                categoryId = categoryId,
                targetTxType = txType,
                explanation = userExplanation,
                createdFrom = "AI_CLARIFY"
            )
            if (userExplanation.isNotBlank()) {
                repository.addClassificationMemory(
                    text = "$cleanMerchant -> $txType ($categoryId): ${userExplanation.trim()}",
                    createdFrom = "AI_CLARIFY"
                )
            }
            _importState.update { state ->
                val updatedRows = state.stagedRows.map { row ->
                    if (row.patternKey == group.patternKey) {
                        row.copy(
                            merchant = cleanMerchant,
                            type = txType,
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
                    statusText = "Saved rule for \"$cleanMerchant\" ($txType)"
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
                lastCommitSummary = "Imported $inserted transaction(s) ($skipped duplicate(s) skipped)."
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
            _syncState.value = SyncBannerState(isBusy = true, message = "Scanning past $daysBack days of SMS...")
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
                    errorMessage = e.localizedMessage ?: "AI request failed. Check your provider in Settings."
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

    // --- Settings, Dynamic Model Fetching, 1-Tap Codex Auth & Native Local Models ---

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

    fun toggleWatchedPackage(pkg: String) {
        updateSettings { s ->
            val next = s.watchedPackages.toMutableSet()
            if (pkg in next) next.remove(pkg) else next.add(pkg)
            s.copy(watchedPackages = next)
        }
    }

    fun refreshChatGptModels(silent: Boolean = false) {
        viewModelScope.launch {
            _fetchingModelsFor.value = AiProviderType.CHATGPT_OAUTH
            val res = modelCatalogFetcher.fetchChatGptModels()
            _fetchingModelsFor.value = null
            res.onSuccess { list ->
                if (!silent) {
                    _syncState.value = SyncBannerState(message = "Loaded ${list.size} live ChatGPT model(s).")
                }
            }.onFailure { err ->
                if (!silent) {
                    _syncState.value = SyncBannerState(
                        message = err.localizedMessage ?: "Failed to fetch ChatGPT models.",
                        isError = true
                    )
                }
            }
        }
    }

    fun refreshGeminiModels(apiKey: String) {
        viewModelScope.launch {
            _fetchingModelsFor.value = AiProviderType.GEMINI_BYOK
            val res = modelCatalogFetcher.fetchGeminiModels(apiKey)
            _fetchingModelsFor.value = null
            res.onSuccess { list ->
                _syncState.value = SyncBannerState(message = "Loaded ${list.size} Gemini model(s).")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(
                    message = err.localizedMessage ?: "Failed to fetch Gemini models.",
                    isError = true
                )
            }
        }
    }

    fun refreshGroqModels(apiKey: String) {
        viewModelScope.launch {
            _fetchingModelsFor.value = AiProviderType.GROQ_BYOK
            val res = modelCatalogFetcher.fetchGroqModels(apiKey)
            _fetchingModelsFor.value = null
            res.onSuccess { list ->
                _syncState.value = SyncBannerState(message = "Loaded ${list.size} Groq model(s).")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(
                    message = err.localizedMessage ?: "Failed to fetch Groq models.",
                    isError = true
                )
            }
        }
    }

    fun refreshCustomModels(baseUrl: String, apiKey: String) {
        viewModelScope.launch {
            _fetchingModelsFor.value = AiProviderType.CUSTOM_OPENAI
            val res = modelCatalogFetcher.fetchCustomModels(baseUrl, apiKey)
            _fetchingModelsFor.value = null
            res.onSuccess { list ->
                _syncState.value = SyncBannerState(message = "Loaded ${list.size} custom model(s).")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(
                    message = err.localizedMessage ?: "Failed to fetch custom models.",
                    isError = true
                )
            }
        }
    }

    fun loginWithChatGpt(onLaunchBrowser: (Intent) -> Unit) {
        codexLoginJob?.cancel()
        codexLoginJob = viewModelScope.launch {
            _codexLoginPending.value = true
            val res = chatGptOAuth.loginWithCodex(onLaunchBrowser)
            _codexLoginPending.value = false
            res.onSuccess { tok ->
                _syncState.value = SyncBannerState(message = "Signed in to ChatGPT (${tok.accountLabel}) — fetching live models...")
                refreshChatGptModels(silent = false)
            }.onFailure { err ->
                if (err !is CancellationException) {
                    _syncState.value = SyncBannerState(
                        message = err.localizedMessage ?: "ChatGPT sign-in failed",
                        isError = true
                    )
                }
            }
        }
    }

    fun cancelChatGptLogin() {
        chatGptOAuth.cancelPendingLogin()
        codexLoginJob?.cancel()
        _codexLoginPending.value = false
    }

    fun disconnectChatGpt() {
        updateSettings {
            it.copy(
                chatGptAccessToken = "",
                chatGptRefreshToken = "",
                chatGptAccountId = "",
                chatGptAccountLabel = "",
                chatGptModelId = "",
                cachedChatGptModelsJson = "[]"
            )
        }
        _syncState.value = SyncBannerState(message = "Signed out of ChatGPT")
    }

    fun selectModelFromPicker(provider: AiProviderType, localModelId: String? = null, chatGptModelId: String? = null) {
        updateSettings { s ->
            s.copy(
                activeProvider = provider,
                activeLocalModelId = localModelId ?: s.activeLocalModelId,
                chatGptModelId = chatGptModelId ?: s.chatGptModelId
            )
        }
        if (provider != AiProviderType.LOCAL_GGUF) {
            localModelManager.unloadNow()
        }
    }

    fun downloadLocalModel(model: LocalModelEntity) {
        viewModelScope.launch {
            val res = localModelManager.downloadPresetModel(model)
            res.onSuccess { file ->
                updateSettings {
                    it.copy(
                        activeLocalModelId = model.id,
                        activeProvider = AiProviderType.LOCAL_GGUF
                    )
                }
                _syncState.value = SyncBannerState(
                    message = "${model.displayName} ready (${file.length() / (1024 * 1024)} MB)"
                )
            }.onFailure { err ->
                if (err !is CancellationException) {
                    _syncState.value = SyncBannerState(
                        message = err.localizedMessage ?: "Download failed",
                        isError = true
                    )
                }
            }
        }
    }

    fun cancelLocalModelDownload(modelId: String) {
        localModelManager.cancelDownload(modelId)
    }

    fun importGgufFromUri(uri: Uri) {
        viewModelScope.launch {
            _syncState.value = SyncBannerState(isBusy = true, message = "Importing .gguf model...")
            val res = localModelManager.importGgufFile(uri)
            res.onSuccess { entity ->
                updateSettings {
                    it.copy(
                        activeLocalModelId = entity.id,
                        activeProvider = AiProviderType.LOCAL_GGUF
                    )
                }
                _syncState.value = SyncBannerState(message = "Imported ${entity.displayName}")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(
                    message = err.localizedMessage ?: "Import failed",
                    isError = true
                )
            }
        }
    }

    fun deleteLocalModelFile(model: LocalModelEntity) {
        viewModelScope.launch {
            localModelManager.deleteDownloadedFile(model)
            _syncState.value = SyncBannerState(message = "Deleted ${model.displayName}")
        }
    }

    // --- In-App GitHub Release Updater ---

    fun checkForUpdates(manual: Boolean) {
        viewModelScope.launch {
            appUpdateManager.checkForUpdates(manual = manual, postNotificationIfNew = !manual)
        }
    }

    fun downloadAndInstallUpdate() {
        val current = updateState.value
        val release = when (current) {
            is AppUpdateState.UpdateAvailable -> current.release
            is AppUpdateState.ReadyToInstall -> {
                appUpdateManager.triggerInstall(current.apkFile, current.release)
                return
            }
            else -> return
        }
        updateDownloadJob?.cancel()
        updateDownloadJob = viewModelScope.launch {
            appUpdateManager.downloadAndInstall(release)
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        appUpdateManager.cancelDownload()
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        updateSettings { it.copy(autoCheckUpdates = enabled) }
        appUpdateManager.schedulePeriodicChecks(enabled)
    }

    // --- 16-Digit Account Cloud Backup (auto-connected to libresave.rehmthegreat.me) ---

    fun create16DigitServerAccount() {
        viewModelScope.launch {
            _syncState.value = SyncBannerState(isBusy = true, message = "Creating 16-digit account...")
            serverClient.createAccount(AppSettings.DEFAULT_SERVER_URL).onSuccess { account16 ->
                settingsRepo.update { it.copy(accountNumber16 = account16) }
                _syncState.value = SyncBannerState(message = "Account created — copy and save your 16-digit number.")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "Sign-up failed", isError = true)
            }
        }
    }

    fun signIn16DigitAccount(account16: String) {
        viewModelScope.launch {
            _syncState.value = SyncBannerState(isBusy = true, message = "Signing in...")
            serverClient.verifyAccount(AppSettings.DEFAULT_SERVER_URL, account16).onSuccess { info ->
                settingsRepo.update {
                    it.copy(
                        accountNumber16 = info.accountNumber16,
                        lastServerSyncMillis = info.lastBackupAt ?: it.lastServerSyncMillis
                    )
                }
                _syncState.value = SyncBannerState(
                    message = if (info.lastBackupAt != null) "Signed in. Backup available to restore." else "Signed in."
                )
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "Sign-in failed", isError = true)
            }
        }
    }

    fun pushServerBackup() {
        viewModelScope.launch {
            val s = settingsRepo.getSettingsOnce()
            if (s.accountNumber16.length != 16) {
                _syncState.value = SyncBannerState(message = "Sign in or create an account first.", isError = true)
                return@launch
            }
            _syncState.value = SyncBannerState(isBusy = true, message = "Backing up...")
            val json = repository.exportFullBackupJson()
            serverClient.pushBackup(AppSettings.DEFAULT_SERVER_URL, s.accountNumber16, json).onSuccess { updatedAt ->
                settingsRepo.update { it.copy(lastServerSyncMillis = updatedAt) }
                _syncState.value = SyncBannerState(message = "Backup complete.")
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "Backup failed", isError = true)
            }
        }
    }

    fun pullServerBackup() {
        viewModelScope.launch {
            val s = settingsRepo.getSettingsOnce()
            if (s.accountNumber16.length != 16) {
                _syncState.value = SyncBannerState(message = "Sign in first.", isError = true)
                return@launch
            }
            _syncState.value = SyncBannerState(isBusy = true, message = "Restoring backup...")
            serverClient.pullBackup(AppSettings.DEFAULT_SERVER_URL, s.accountNumber16).onSuccess { json ->
                val summary = repository.importFullBackupJson(json)
                settingsRepo.update { it.copy(lastServerSyncMillis = System.currentTimeMillis()) }
                _syncState.value = SyncBannerState(
                    message = "Restored ${summary.transactionsImported} transactions & ${summary.rulesRestored} rules."
                )
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "Restore failed", isError = true)
            }
        }
    }

    fun signOut16DigitAccount() {
        updateSettings { it.copy(accountNumber16 = "", autoBackupEnabled = false) }
        _syncState.value = SyncBannerState(message = "Signed out.")
    }

    private suspend fun maybeAutoBackup() {
        val s = settingsRepo.getSettingsOnce()
        if (s.autoBackupEnabled && s.accountNumber16.length == 16) {
            runCatching {
                val json = repository.exportFullBackupJson()
                serverClient.pushBackup(AppSettings.DEFAULT_SERVER_URL, s.accountNumber16, json).onSuccess { ts ->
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
                        ?: error("Could not open file.")
                }
            }.onSuccess {
                _syncState.value = SyncBannerState(message = "Exported JSON backup.")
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
                        ?: error("Could not open CSV file.")
                }
            }.onSuccess {
                _syncState.value = SyncBannerState(message = "Exported CSV.")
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
                    message = "Imported ${sum.transactionsImported} transactions & ${sum.rulesRestored} rules."
                )
            }.onFailure { err ->
                _syncState.value = SyncBannerState(message = err.localizedMessage ?: "JSON import failed", isError = true)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        chatGptOAuth.cancelPendingLogin()
        localModelManager.closeEngine()
    }
}
