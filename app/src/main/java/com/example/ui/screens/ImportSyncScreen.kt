package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ai.ClarificationGroup
import com.example.capture.BankNotificationListenerService
import com.example.data.model.CategoryEntity
import com.example.data.model.TxType
import com.example.parser.StagedTransaction
import com.example.ui.components.DirectionalSlideContent
import com.example.ui.components.SectionCard
import com.example.ui.components.TactileAccordion
import com.example.ui.components.TactileButton
import com.example.ui.components.TactileTonalButton
import com.example.ui.components.formatMoney
import com.example.ui.components.incomeColor
import com.example.ui.components.rememberShakeController
import com.example.ui.components.rubberBandOverscroll
import com.example.ui.components.shakeOnError
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.LibreSaveViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportSyncScreen(
    viewModel: LibreSaveViewModel,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val recentAlerts by viewModel.recentAlerts.collectAsStateWithLifecycle()

    var subTab by remember { mutableIntStateOf(0) } // 0 = Statements, 1 = Auto-Capture
    var subTabDir by remember { mutableIntStateOf(1) }
    var showAppPicker by remember { mutableStateOf(false) }

    val csvPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.importCsvStatements(uris)
    }
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.importPdfStatements(uris)
    }

    var smsGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        )
    }
    val smsPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        smsGranted = grants.values.all { it }
    }

    var notifEnabled by remember { mutableStateOf(BankNotificationListenerService.isEnabled(context)) }

    // Automatically refresh Android permission statuses whenever user returns from Settings
    LifecycleResumeEffect(Unit) {
        notifEnabled = BankNotificationListenerService.isEnabled(context)
        smsGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        onPauseOrDispose {}
    }

    var testSourceType by remember { mutableStateOf("SMS") }
    var testSender by remember { mutableStateOf("MEEZAN-BANK") }
    var testMessage by remember {
        mutableStateOf("PKR 1,450.00 debited from A/C ending 4821 at FOODPANDA PK on 12/07. Avail Bal PKR 32,000.")
    }

    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)
        ) {
            Text("Import & Auto-Capture", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Import CSV/PDF statements with per-item splitting, or capture live bank alerts & SMS automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = subTab == 0,
                    onClick = {
                        if (subTab != 0) {
                            subTabDir = -1
                            subTab = 0
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                    modifier = Modifier.testTag("tab_statements")
                ) { Text("CSV / PDF Import") }
                SegmentedButton(
                    selected = subTab == 1,
                    onClick = {
                        if (subTab != 1) {
                            subTabDir = 1
                            subTab = 1
                            notifEnabled = BankNotificationListenerService.isEnabled(context)
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                    modifier = Modifier.testTag("tab_autocapture")
                ) { Text("Bank Notifs & SMS") }
            }
        }

        DirectionalSlideContent(
            targetState = subTab,
            direction = subTabDir,
            modifier = Modifier.weight(1f),
            label = "import_subtab_slide"
        ) { activeSubTab ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (activeSubTab == 0) {
                    // Multi-File CSV / PDF Picker Card
                    item {
                        SectionCard {
                            Text("Bank Statement Import", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Supports global, Pakistani, Indian & wallet CSVs and PDFs. Select multiple files at once — non-standard files fall back to your configured AI.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(14.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                TactileButton(
                                    onClick = { csvPicker.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "*/*")) },
                                    modifier = Modifier.weight(1f).testTag("pick_csv_btn")
                                ) {
                                    Icon(Icons.Filled.TableChart, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Import CSVs")
                                }
                                TactileTonalButton(
                                    onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
                                    modifier = Modifier.weight(1f).testTag("pick_pdf_btn")
                                ) {
                                    Icon(Icons.Filled.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Import PDFs")
                                }
                            }

                            if (importState.isProcessing) {
                                Spacer(Modifier.height(12.dp))
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                Spacer(Modifier.height(6.dp))
                                Text(importState.statusText, style = MaterialTheme.typography.bodySmall)
                            }

                            if (importState.fileReports.isNotEmpty() && !importState.isProcessing) {
                                Spacer(Modifier.height(10.dp))
                                importState.fileReports.forEach { rep ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 2.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = rep.fileName,
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "${rep.parsedRows} rows · ${rep.method}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = MonoFontFamily,
                                            color = if (rep.parsedRows > 0) incomeColor() else MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }

                            importState.errorText?.let { err ->
                                Spacer(Modifier.height(10.dp))
                                Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            importState.lastCommitSummary?.let { msg ->
                                Spacer(Modifier.height(10.dp))
                                Text(msg, style = MaterialTheme.typography.bodySmall, color = incomeColor())
                            }
                        }
                    }

                    // AI Safeguard Prompt Card
                    if (importState.filesNeedingAiSetup.isNotEmpty()) {
                        item(key = "ai_safeguard_setup_card") {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Filled.Warning,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "AI Needed for Custom Statement Format",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer
                                        )
                                    }
                                    Text(
                                        text = "Could not parse ${importState.filesNeedingAiSetup.joinToString(", ")} deterministically, and no AI provider is configured yet. Add ChatGPT, Gemini, Groq, a custom API, or an on-device model.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer
                                    )
                                    Button(
                                        onClick = onNavigateToSettings,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("safeguard_setup_ai_btn")
                                    ) {
                                        Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Add an AI Provider in Settings")
                                    }
                                }
                            }
                        }
                    }

                    // Expandable & Splittable AI Clarification Cards
                    if (importState.clarificationQueue.isNotEmpty()) {
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Clarify Transactions (${importState.clarificationQueue.size} left)",
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                        }
                        items(importState.clarificationQueue.take(3), key = { it.patternKey }) { group ->
                            val groupRows = remember(importState.stagedRows, group.rowTempIds, group.patternKey) {
                                val idSet = group.rowTempIds.toSet()
                                if (idSet.isNotEmpty()) {
                                    importState.stagedRows.filter { it.tempId in idSet }
                                } else {
                                    importState.stagedRows.filter { it.patternKey == group.patternKey }
                                }
                            }
                            ClarificationCard(
                                group = group,
                                rows = groupRows,
                                categories = categories,
                                currency = settings.currencySymbol,
                                onConfirmGroup = { cleanMerchant, txType, catId, note, rememberRule ->
                                    viewModel.answerClarification(
                                        group = group,
                                        displayMerchant = cleanMerchant,
                                        txType = txType,
                                        categoryId = catId,
                                        userExplanation = note,
                                        rememberRule = rememberRule
                                    )
                                },
                                onMarkAlwaysAsk = { cleanMerchant ->
                                    viewModel.markClarificationAlwaysAsk(group, cleanMerchant)
                                },
                                onUpdateSingleRow = { tempId, merchant, txType, catId ->
                                    viewModel.updateSingleStagedRow(tempId, merchant, txType, catId)
                                },
                                onSkip = { viewModel.skipClarification(group.patternKey) }
                            )
                        }
                    }

                    // Staged Transactions Commit Banner
                    if (importState.stagedRows.isNotEmpty()) {
                        item {
                            SectionCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${importState.stagedRows.size} Staged Rows Ready",
                                            style = MaterialTheme.typography.titleMedium
                                        )
                                        Text(
                                            text = importState.statusText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    TextButton(onClick = viewModel::clearStagedImport) { Text("Clear") }
                                }
                                Spacer(Modifier.height(10.dp))
                                importState.stagedRows.take(6).forEach { row ->
                                    val sign = when (row.type) {
                                        TxType.INCOME -> "+"
                                        TxType.NON_EXPENSE -> "~"
                                        else -> "-"
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "${row.merchant} [${row.categoryId}]",
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "$sign${formatMoney(row.amountMinor, settings.currencySymbol)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = MonoFontFamily
                                        )
                                    }
                                }
                                if (importState.stagedRows.size > 6) {
                                    Text(
                                        text = "+ ${importState.stagedRows.size - 6} more rows...",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                TactileButton(
                                    onClick = viewModel::commitStagedImport,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("commit_import_btn")
                                ) {
                                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Import ${importState.stagedRows.size} Transactions to Ledger")
                                }
                            }
                        }
                    }

                    // Learned Merchant Rules
                    if (rules.isNotEmpty()) {
                        item {
                            SectionCard {
                                Text("Learned Classification Rules (${rules.size})", style = MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.height(6.dp))
                                rules.take(15).forEach { rule ->
                                    val badge = buildString {
                                        if (rule.alwaysAsk) append("ALWAYS ASK")
                                        else {
                                            append(rule.categoryId)
                                            rule.targetTxType?.let { append(" · $it") }
                                        }
                                        rule.directionFilter?.let { append(" · $it") }
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("${rule.displayMerchant} -> $badge", style = MaterialTheme.typography.bodyMedium)
                                            Text(
                                                text = "matches \"${rule.normalizedPattern}\"",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(onClick = { viewModel.deleteMerchantRule(rule.id) }) {
                                            Icon(Icons.Filled.Delete, contentDescription = "Delete rule", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // Auto-Capture Sub-Tab: Bank App Notification Reader
                    item {
                        SectionCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.NotificationsActive, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(10.dp))
                                    Column {
                                        Text("Bank App Notification Sync", style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            text = if (notifEnabled) "Listener active on Android" else "Requires Android Notification Access",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (notifEnabled) incomeColor() else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Switch(
                                    checked = settings.autoCaptureNotifications,
                                    onCheckedChange = { enabled ->
                                        viewModel.updateSettings { it.copy(autoCaptureNotifications = enabled) }
                                    }
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TactileButton(
                                    onClick = {
                                        context.startActivity(BankNotificationListenerService.openSettingsIntent())
                                    },
                                    modifier = Modifier.weight(1f).testTag("open_notif_settings_btn")
                                ) {
                                    Text(if (notifEnabled) "Manage Access" else "Grant Access")
                                }
                                TactileTonalButton(
                                    onClick = { showAppPicker = true },
                                    modifier = Modifier.weight(1f).testTag("pick_bank_apps_btn")
                                ) {
                                    Icon(Icons.Filled.Apps, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        if (settings.watchedPackages.isEmpty()) "All Bank Apps"
                                        else "${settings.watchedPackages.size} Selected"
                                    )
                                }
                            }
                        }
                    }

                    // Direct Bank SMS Reader Card
                    item {
                        SectionCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.Sms, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(10.dp))
                                    Column {
                                        Text("Direct Bank SMS Reader", style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            text = if (smsGranted) "SMS permissions granted" else "Grant SMS read/receive permissions",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (smsGranted) incomeColor() else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Switch(
                                    checked = settings.autoCaptureSms,
                                    onCheckedChange = { enabled ->
                                        viewModel.updateSettings { it.copy(autoCaptureSms = enabled) }
                                    }
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!smsGranted) {
                                    TactileButton(
                                        onClick = {
                                            smsPermLauncher.launch(
                                                arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
                                            )
                                        },
                                        modifier = Modifier.weight(1f).testTag("grant_sms_btn")
                                    ) { Text("Grant SMS Access") }
                                }
                                TactileTonalButton(
                                    onClick = {
                                        if (!smsGranted) {
                                            smsPermLauncher.launch(
                                                arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
                                            )
                                        } else {
                                            viewModel.scanHistoricalSms(60)
                                        }
                                    },
                                    modifier = Modifier.weight(1f).testTag("scan_sms_inbox_btn")
                                ) { Text("Scan Past 60d SMS") }
                            }
                        }
                    }

                    // Live Bank Alert Parser Tester
                    item {
                        SectionCard {
                            Text("Test Bank Alert Parser Live", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Test real bank alerts or telecom promo SMS (e.g. ZONG 5G) to verify anti-spam filtering and Expense vs Non-Expense classification.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = testSourceType == "SMS",
                                    onClick = { testSourceType = "SMS" },
                                    label = { Text("SMS") }
                                )
                                FilterChip(
                                    selected = testSourceType == "NOTIFICATION",
                                    onClick = { testSourceType = "NOTIFICATION" },
                                    label = { Text("Bank App Notif") }
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = testSender,
                                onValueChange = { testSender = it },
                                label = { Text("Sender / Bank App") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = testMessage,
                                onValueChange = { testMessage = it },
                                label = { Text("Alert Message Body") },
                                minLines = 2,
                                modifier = Modifier.fillMaxWidth().testTag("alert_tester_body")
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TactileButton(
                                    onClick = { viewModel.testSampleAlert(testSourceType, testSender, testMessage) },
                                    modifier = Modifier.weight(1f).testTag("run_alert_test_btn")
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Parse & Ingest")
                                }
                                OutlinedButton(
                                    onClick = {
                                        testSender = "ZONG"
                                        testMessage = "ZONG 5G Offer! Subscribe now and get Rs. 100 bonus balance + 20GB data. Dial *6464#"
                                    }
                                ) { Text("Promo Test") }
                            }
                        }
                    }

                    // Recent Captured Alerts Log
                    if (recentAlerts.isNotEmpty()) {
                        item {
                            SectionCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Recent Captured Alerts (${recentAlerts.size})", style = MaterialTheme.typography.titleMedium)
                                    TextButton(onClick = viewModel::clearAlertLogs) { Text("Clear Log") }
                                }
                                Spacer(Modifier.height(6.dp))
                                recentAlerts.take(15).forEach { alert ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text(
                                                    text = "${alert.sourceType} · ${alert.sourceOrigin}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = MonoFontFamily
                                                )
                                                Text(
                                                    text = alert.status,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (alert.status == "IMPORTED") incomeColor() else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Spacer(Modifier.height(2.dp))
                                            Text(alert.body, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAppPicker) {
        BankAppPickerDialog(
            selectedPackages = settings.watchedPackages,
            onTogglePackage = viewModel::toggleWatchedPackage,
            onClearAll = { viewModel.updateSettings { it.copy(watchedPackages = emptySet()) } },
            onDismiss = { showAppPicker = false }
        )
    }

    // Password-Protected PDF Unlock Dialog
    importState.pendingPasswordPdf?.let { pending ->
        var password by remember(pending.uri) { mutableStateOf("") }
        val shakeController = rememberShakeController()

        LaunchedEffect(pending.wrongPassword) {
            if (pending.wrongPassword) {
                shakeController.shake()
            }
        }

        AlertDialog(
            onDismissRequest = viewModel::cancelPdfPasswordPrompt,
            icon = { Icon(Icons.Filled.Lock, contentDescription = null) },
            title = { Text("Password-Protected PDF") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (pending.apiSupported) {
                            "\"${pending.fileName}\" is encrypted. Enter its password (often your account number, CNIC, or birth date) to unlock and extract."
                        } else {
                            "\"${pending.fileName}\" is password-protected. Native encrypted PDF unlocking requires Android 15+ — please export an unlocked PDF or CSV from your banking app."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (pending.apiSupported) {
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("PDF Password") },
                            isError = pending.wrongPassword,
                            supportingText = if (pending.wrongPassword) {
                                { Text("Incorrect password — please try again.") }
                            } else null,
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .shakeOnError(shakeController)
                                .testTag("pdf_password_input")
                        )
                    }
                }
            },
            confirmButton = {
                if (pending.apiSupported) {
                    Button(
                        onClick = {
                            if (password.isBlank()) {
                                shakeController.shake()
                            } else {
                                viewModel.submitPdfPassword(password)
                            }
                        },
                        modifier = Modifier.testTag("unlock_pdf_btn")
                    ) { Text("Unlock PDF") }
                } else {
                    Button(onClick = viewModel::cancelPdfPasswordPrompt) { Text("OK") }
                }
            },
            dismissButton = {
                if (pending.apiSupported) {
                    TextButton(onClick = viewModel::cancelPdfPasswordPrompt) { Text("Cancel") }
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClarificationCard(
    group: ClarificationGroup,
    rows: List<StagedTransaction>,
    categories: List<CategoryEntity>,
    currency: String,
    onConfirmGroup: (String, String, String, String, Boolean) -> Unit,
    onMarkAlwaysAsk: (String) -> Unit,
    onUpdateSingleRow: (String, String, String, String) -> Unit,
    onSkip: () -> Unit
) {
    var cleanName by remember(group.patternKey) { mutableStateOf(group.sampleMerchant) }
    var txType by remember(group.patternKey) { mutableStateOf(group.txType) }
    var selectedCat by remember(group.patternKey) {
        mutableStateOf(group.suggestedCategories.firstOrNull() ?: "other")
    }
    var explanation by remember(group.patternKey) { mutableStateOf("") }
    // Default OFF for person/P2P transfers so mixed-purpose family contacts never get blanket rules by accident!
    var rememberRule by remember(group.patternKey) { mutableStateOf(!group.isLikelyPersonTransfer) }
    var itemsExpanded by remember(group.patternKey) { mutableStateOf(false) }

    val orderedCats = remember(categories, txType, group.suggestedCategories) {
        val matchingType = categories.filter { it.type == txType }.ifEmpty { categories }
        matchingType.sortedByDescending { it.id in group.suggestedCategories }
    }
    val rowDateFmt = remember { SimpleDateFormat("MMM dd", Locale.US) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = group.question,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = "Raw: \"${group.sampleRawDescription.take(70)}\" · ${group.count}x · ${formatMoney(group.totalAmountMinor, currency)}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = MonoFontFamily,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Expandable Per-Item Split Accordion (especially useful for family/friends with mixed purposes)
            if (rows.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TactileAccordion(
                        expanded = itemsExpanded,
                        onToggle = { itemsExpanded = !itemsExpanded },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                        headerContent = {
                            Text(
                                text = "Expand ${rows.size} Item${if (rows.size == 1) "" else "s"} to Classify Individually",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f)
                            )
                        },
                        bodyContent = {
                            Column(
                                modifier = Modifier.padding(bottom = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rows.forEachIndexed { idx, row ->
                                    if (idx > 0) HorizontalDivider()
                                    IndividualStagedRowEditor(
                                        row = row,
                                        defaultMerchant = cleanName,
                                        categories = categories,
                                        currency = currency,
                                        dateLabel = rowDateFmt.format(Date(row.timestampMillis)),
                                        onApply = { m, t, c -> onUpdateSingleRow(row.tempId, m, t, c) }
                                    )
                                }
                            }
                        }
                    )
                }
            }

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = txType == TxType.EXPENSE,
                    onClick = {
                        txType = TxType.EXPENSE
                        if (categories.none { it.id == selectedCat && it.type == TxType.EXPENSE }) selectedCat = "food"
                    },
                    shape = SegmentedButtonDefaults.itemShape(0, 3)
                ) { Text("Expense", maxLines = 1) }
                SegmentedButton(
                    selected = txType == TxType.INCOME,
                    onClick = {
                        txType = TxType.INCOME
                        if (categories.none { it.id == selectedCat && it.type == TxType.INCOME }) selectedCat = "salary"
                    },
                    shape = SegmentedButtonDefaults.itemShape(1, 3)
                ) { Text("Income", maxLines = 1) }
                SegmentedButton(
                    selected = txType == TxType.NON_EXPENSE,
                    onClick = {
                        txType = TxType.NON_EXPENSE
                        if (categories.none { it.id == selectedCat && it.type == TxType.NON_EXPENSE }) selectedCat = "transfer"
                    },
                    shape = SegmentedButtonDefaults.itemShape(2, 3)
                ) { Text("Transfer", maxLines = 1) }
            }
            OutlinedTextField(
                value = cleanName,
                onValueChange = { cleanName = it },
                label = { Text("Clean Merchant / Contact Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.rubberBandOverscroll()
            ) {
                items(orderedCats, key = { it.id }) { cat ->
                    FilterChip(
                        selected = selectedCat == cat.id,
                        onClick = { selectedCat = cat.id },
                        label = { Text(cat.name) }
                    )
                }
            }
            OutlinedTextField(
                value = explanation,
                onValueChange = { explanation = it },
                label = { Text("Optional meaning (e.g. roommate rent split)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { rememberRule = !rememberRule }
            ) {
                Checkbox(
                    checked = rememberRule,
                    onCheckedChange = { rememberRule = it },
                    modifier = Modifier.testTag("clarify_remember_checkbox_${group.patternKey}")
                )
                Text(
                    text = if (group.isLikelyPersonTransfer) {
                        "Remember for future (off by default for person transfers)"
                    } else {
                        "Remember rule for future transactions"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TactileButton(
                    onClick = { onConfirmGroup(cleanName, txType, selectedCat, explanation, rememberRule) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (rememberRule) "Apply & Remember (${group.count})" else "Apply Once (${group.count})")
                }
                TextButton(onClick = onSkip) { Text("Skip") }
            }

            TactileTonalButton(
                onClick = {
                    onMarkAlwaysAsk(cleanName)
                    itemsExpanded = true
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("clarify_always_ask_btn_${group.patternKey}")
            ) {
                Icon(Icons.Filled.HelpOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Always Ask (Mixed Purpose Contact)")
            }
        }
    }
}

@Composable
private fun IndividualStagedRowEditor(
    row: StagedTransaction,
    defaultMerchant: String,
    categories: List<CategoryEntity>,
    currency: String,
    dateLabel: String,
    onApply: (String, String, String) -> Unit
) {
    var rowType by remember(row.tempId) { mutableStateOf(row.type) }
    var rowCat by remember(row.tempId) { mutableStateOf(row.categoryId) }
    val matchingCats = remember(categories, rowType) {
        categories.filter { it.type == rowType }.ifEmpty { categories }
    }
    val sign = when (rowType) {
        TxType.INCOME -> "+"
        TxType.NON_EXPENSE -> "~"
        else -> "-"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$dateLabel · $sign${formatMoney(row.amountMinor, currency)}",
                style = MaterialTheme.typography.labelLarge,
                fontFamily = MonoFontFamily
            )
            if (!row.needsClarification) {
                Text(
                    text = "Saved (${row.categoryId})",
                    style = MaterialTheme.typography.labelSmall,
                    color = incomeColor()
                )
            }
        }
        Text(
            text = row.rawDescription.take(90),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = rowType == TxType.EXPENSE,
                onClick = {
                    rowType = TxType.EXPENSE
                    if (categories.none { it.id == rowCat && it.type == TxType.EXPENSE }) rowCat = "food"
                },
                label = { Text("Expense") }
            )
            FilterChip(
                selected = rowType == TxType.INCOME,
                onClick = {
                    rowType = TxType.INCOME
                    if (categories.none { it.id == rowCat && it.type == TxType.INCOME }) rowCat = "refund"
                },
                label = { Text("Income") }
            )
            FilterChip(
                selected = rowType == TxType.NON_EXPENSE,
                onClick = {
                    rowType = TxType.NON_EXPENSE
                    if (categories.none { it.id == rowCat && it.type == TxType.NON_EXPENSE }) rowCat = "transfer"
                },
                label = { Text("Transfer") }
            )
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(matchingCats, key = { "${row.tempId}_${it.id}" }) { cat ->
                FilterChip(
                    selected = rowCat == cat.id,
                    onClick = {
                        rowCat = cat.id
                        onApply(defaultMerchant, rowType, cat.id)
                    },
                    label = { Text(cat.name) }
                )
            }
        }
    }
}

@Composable
private fun BankAppPickerDialog(
    selectedPackages: Set<String>,
    onTogglePackage: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val installedApps = remember {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .map { info ->
                val pkg = info.activityInfo.packageName
                val label = info.loadLabel(pm).toString()
                pkg to label
            }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Watched Banking & SMS Apps") },
        text = {
            Column {
                Text(
                    text = "Leave unchecked to automatically scan all financial alerts, or pick specific banking/wallet/SMS apps.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                LazyColumn(modifier = Modifier.height(280.dp)) {
                    items(installedApps, key = { it.first }) { (pkg, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onTogglePackage(pkg) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = pkg in selectedPackages, onCheckedChange = { onTogglePackage(pkg) })
                            Column {
                                Text(label, style = MaterialTheme.typography.bodyMedium)
                                Text(pkg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        },
        dismissButton = {
            if (selectedPackages.isNotEmpty()) {
                TextButton(onClick = onClearAll) { Text("Watch All") }
            }
        }
    )
}
