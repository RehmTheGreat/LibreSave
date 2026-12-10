package com.example.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.CategoryEntity
import com.example.data.model.ClassificationMemoryEntity
import com.example.data.model.IgnoreMatchType
import com.example.data.model.IgnoredAlertRuleEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TxType
import com.example.data.prefs.AccentPalette
import com.example.data.prefs.AppSettings
import com.example.data.prefs.ThemeMode
import com.example.data.sync.ServerBackupClient
import com.example.ui.components.MarkdownText
import com.example.ui.components.ResetWorkspaceDialog
import com.example.ui.components.SectionCard
import com.example.ui.components.WorkspaceResetCounts
import com.example.ui.components.incomeColor
import com.example.ui.components.rememberShakeController
import com.example.ui.components.rubberBandOverscroll
import com.example.ui.components.shakeOnError
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.LibreSaveViewModel
import com.example.updater.AppUpdateManager
import com.example.updater.AppUpdateState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppearanceSubScreen(
    settings: AppSettings,
    viewModel: LibreSaveViewModel
) {
    val appScaleOptions = remember {
        listOf(
            0.85f to "85%",
            0.92f to "92%",
            1.0f to "100%",
            1.12f to "112%",
            1.25f to "125%",
            1.35f to "135%"
        )
    }
    val agentFontOptions = remember { listOf(14f, 15f, 16f, 18f, 20f, 22f) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionCard {
                Text("Theme", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { idx, mode ->
                        SegmentedButton(
                            selected = settings.themeMode == mode,
                            onClick = { viewModel.setThemeMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(idx, ThemeMode.entries.size),
                            modifier = Modifier.testTag("theme_${mode.name.lowercase()}")
                        ) { Text(mode.name.lowercase().replaceFirstChar { it.uppercase() }) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SettingsToggleRow(
                        title = "Material You Dynamic Color",
                        subtitle = "Match wallpaper colors",
                        checked = settings.useDynamicColor,
                        onCheckedChange = viewModel::setDynamicColor
                    )
                }
                SettingsToggleRow(
                    title = "AMOLED Pure Black",
                    subtitle = "True #000000 in dark mode",
                    checked = settings.amoledBlack,
                    onCheckedChange = viewModel::setAmoledBlack
                )
                SettingsToggleRow(
                    title = "Compact Ledger Rows",
                    subtitle = "Show more entries per screen",
                    checked = settings.compactMode,
                    onCheckedChange = viewModel::setCompactMode
                )
            }
        }

        if (!settings.useDynamicColor || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            item {
                SectionCard {
                    Text("Accent Palette", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.rubberBandOverscroll()
                    ) {
                        items(AccentPalette.entries) { palette ->
                            FilterChip(
                                selected = settings.accentPalette == palette,
                                onClick = { viewModel.setAccentPalette(palette) },
                                label = { Text(palette.name.lowercase().replaceFirstChar { it.uppercase() }) }
                            )
                        }
                    }
                }
            }
        }

        item(key = "card_text_size") {
            SectionCard {
                Text("Text Size", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "App Text Size · multiplies with Android system font size",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.rubberBandOverscroll()
                ) {
                    items(appScaleOptions) { (scale, label) ->
                        FilterChip(
                            selected = abs(settings.appFontScale - scale) < 0.02f,
                            onClick = { viewModel.setAppFontScale(scale) },
                            label = { Text(label) },
                            modifier = Modifier.testTag("font_scale_${(scale * 100).toInt()}")
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    text = "Agent Chat Text Size (${settings.agentFontSizeSp.toInt()}sp)",
                    style = MaterialTheme.typography.labelLarge
                )
                Spacer(Modifier.height(8.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.rubberBandOverscroll()
                ) {
                    items(agentFontOptions) { sizeSp ->
                        FilterChip(
                            selected = abs(settings.agentFontSizeSp - sizeSp) < 0.5f,
                            onClick = { viewModel.setAgentFontSizeSp(sizeSp) },
                            label = { Text("${sizeSp.toInt()}sp") },
                            modifier = Modifier.testTag("agent_font_${sizeSp.toInt()}")
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MarkdownText(
                        markdown = "Your **Groceries** spend is `${settings.currencySymbol}42` today — *on track*.",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = settings.agentFontSizeSp.sp,
                            lineHeight = (settings.agentFontSizeSp * 1.45f).sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }

        item(key = "card_agent_chat_meta") {
            SectionCard {
                Text("Agent Chat", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                SettingsToggleRow(
                    title = "Show message timestamps",
                    subtitle = "Display send time below chat bubbles",
                    checked = settings.showMessageTimestamps,
                    onCheckedChange = viewModel::setShowMessageTimestamps
                )
                SettingsToggleRow(
                    title = "Show speed (tok/s)",
                    subtitle = "Display generation throughput after replies",
                    checked = settings.showTokenSpeed,
                    onCheckedChange = viewModel::setShowTokenSpeed
                )
            }
        }
    }
}

@Composable
internal fun NotificationsSubScreen(
    settings: AppSettings,
    viewModel: LibreSaveViewModel
) {
    val context = LocalContext.current
    fun checkGranted(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }

    var permissionGranted by remember { mutableStateOf(checkGranted()) }

    LifecycleResumeEffect(Unit) {
        permissionGranted = checkGranted()
        onPauseOrDispose {}
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionGranted = granted || checkGranted()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!permissionGranted) {
            item(key = "notif_perm_banner") {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.NotificationsActive,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Notifications are disabled",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Text(
                            text = "Grant notification permission for live download progress, budget caps, trial reminders, and captured alerts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                Button(
                                    onClick = { permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                                    modifier = Modifier.testTag("grant_notifications_btn")
                                ) { Text("Grant Permission") }
                            }
                            OutlinedButton(
                                onClick = {
                                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    }
                                    runCatching { context.startActivity(intent) }
                                }
                            ) { Text("System Settings") }
                        }
                    }
                }
            }
        }

        item(key = "notif_channels_card") {
            SectionCard {
                Text("Notification Channels", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                SettingsToggleRow(
                    title = "Active Downloads",
                    subtitle = "Silent progress bar for GGUF models and APK updates",
                    checked = settings.notifyDownloads,
                    onCheckedChange = viewModel::setNotifyDownloads
                )
                SettingsToggleRow(
                    title = "Live Captured Transactions",
                    subtitle = "Instant alert with 1-tap Not Expense action",
                    checked = settings.notifyLiveTransactions,
                    onCheckedChange = viewModel::setNotifyLiveTransactions
                )
                SettingsToggleRow(
                    title = "Budget Caps & Subscriptions",
                    subtitle = "80% / 100% monthly cap warnings and trial renewal reminders",
                    checked = settings.notifyBudgetAndSubs,
                    onCheckedChange = viewModel::setNotifyBudgetAndSubs
                )
                SettingsToggleRow(
                    title = "App Updates",
                    subtitle = "Alert when a new LibreSave release is published",
                    checked = settings.notifyUpdates,
                    onCheckedChange = viewModel::setNotifyUpdates
                )
                SettingsToggleRow(
                    title = "Review Digest & Backup Alerts",
                    subtitle = "Unreviewed transaction summaries and cloud backup errors",
                    checked = settings.notifyReviewDigest,
                    onCheckedChange = viewModel::setNotifyReviewDigest
                )
            }
        }
    }
}

@Composable
internal fun AccountBackupSubScreen(
    settings: AppSettings,
    viewModel: LibreSaveViewModel
) {
    val context = LocalContext.current
    val transactions by viewModel.transactions.collectAsStateWithLifecycle()
    val recentAlerts by viewModel.recentAlerts.collectAsStateWithLifecycle()
    val subscriptions by viewModel.subscriptions.collectAsStateWithLifecycle()
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val ignoredRules by viewModel.ignoredAlertRules.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val chatMessages by viewModel.chatMessages.collectAsStateWithLifecycle()

    var signIn16Input by remember { mutableStateOf("") }
    var signInError by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }
    val signInShake = rememberShakeController()

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) viewModel.exportJsonToUri(uri) }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri -> if (uri != null) viewModel.exportCsvToUri(uri) }

    val importJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.importJsonFromUri(uri) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (settings.lastBackupError.isNotBlank()) {
            item(key = "backup_error_banner") {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Last auto-backup failed",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Text(
                            text = settings.lastBackupError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        FilledTonalButton(
                            onClick = viewModel::pushServerBackup,
                            modifier = Modifier.testTag("retry_backup_btn")
                        ) { Text("Retry Back Up") }
                    }
                }
            }
        }

        item {
            SectionCard {
                Text("Cloud Account (Optional)", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))

                if (settings.accountNumber16.length == 16) {
                    val formatted16 = ServerBackupClient.format16Digits(settings.accountNumber16)
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "16-DIGIT ACCOUNT",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = formatted16,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontFamily = MonoFontFamily,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            IconButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("LibreSave Account", settings.accountNumber16))
                                Toast.makeText(context, "Copied account number", Toast.LENGTH_SHORT).show()
                            }) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = "Copy account number")
                            }
                        }
                    }

                    if (settings.lastServerSyncMillis > 0L) {
                        Spacer(Modifier.height(6.dp))
                        val formatted = remember(settings.lastServerSyncMillis) {
                            SimpleDateFormat("MMM dd, HH:mm", Locale.US).format(Date(settings.lastServerSyncMillis))
                        }
                        Text(
                            text = "Last backup: $formatted",
                            style = MaterialTheme.typography.labelSmall,
                            color = incomeColor()
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = viewModel::pushServerBackup,
                            modifier = Modifier.weight(1f).testTag("push_backup_btn")
                        ) {
                            Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Back Up")
                        }
                        FilledTonalButton(
                            onClick = viewModel::pullServerBackup,
                            modifier = Modifier.weight(1f).testTag("pull_backup_btn")
                        ) {
                            Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Restore")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    SettingsToggleRow(
                        title = "Auto-Backup",
                        subtitle = "Back up automatically after changes",
                        checked = settings.autoBackupEnabled,
                        onCheckedChange = { on -> viewModel.updateSettings { it.copy(autoBackupEnabled = on) } }
                    )
                    TextButton(onClick = viewModel::signOut16DigitAccount) {
                        Text("Sign Out")
                    }
                } else {
                    Button(
                        onClick = viewModel::create16DigitServerAccount,
                        modifier = Modifier.fillMaxWidth().testTag("create_16digit_btn")
                    ) {
                        Icon(Icons.Filled.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sign Up · Generate 16-Digit Account")
                    }

                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = signIn16Input,
                        onValueChange = { raw ->
                            signIn16Input = raw.filter { it.isDigit() }.take(16)
                            signInError = false
                        },
                        label = { Text("16-Digit Account Number") },
                        placeholder = { Text("1234567890123456") },
                        isError = signInError,
                        supportingText = if (signInError) {
                            { Text("Enter all 16 digits (${signIn16Input.length}/16)") }
                        } else null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .shakeOnError(signInShake)
                            .testTag("signin_16digit_input")
                    )
                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(
                        onClick = {
                            if (signIn16Input.length == 16) {
                                signInError = false
                                viewModel.signIn16DigitAccount(signIn16Input)
                            } else {
                                signInError = true
                                signInShake.shake()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("signin_16digit_btn")
                    ) { Text("Sign In") }
                }
            }
        }

        item {
            SectionCard {
                Text("Local Export & Restore", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { exportJsonLauncher.launch("libresave_backup.json") },
                        modifier = Modifier.weight(1f).testTag("export_json_btn")
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("JSON")
                    }
                    FilledTonalButton(
                        onClick = { exportCsvLauncher.launch("libresave_ledger.csv") },
                        modifier = Modifier.weight(1f).testTag("export_csv_btn")
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("CSV")
                    }
                    OutlinedButton(
                        onClick = { importJsonLauncher.launch(arrayOf("application/json", "*/*")) },
                        modifier = Modifier.weight(1f).testTag("import_json_btn")
                    ) {
                        Icon(Icons.Filled.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Import")
                    }
                }
            }
        }

        item(key = "reset_workspace_card") {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.DeleteSweep,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Reset & Start Fresh", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Clear all ledger history and alert logs, or wipe everything to re-upload clean statements. AI keys and downloaded models stay safe.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { showResetDialog = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_reset_workspace_btn")
                ) {
                    Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Clear Ledger & History")
                }
            }
        }
    }

    if (showResetDialog) {
        ResetWorkspaceDialog(
            counts = WorkspaceResetCounts(
                transactions = transactions.size,
                alertLogs = recentAlerts.size,
                subscriptions = subscriptions.size,
                merchantRules = rules.size,
                memories = memories.size,
                ignoreRules = ignoredRules.size,
                customCategories = categories.count { !it.isDefault },
                chatMessages = chatMessages.size
            ),
            onDismiss = { showResetDialog = false },
            onConfirm = { clearTxs, clearAlerts, clearRules, clearMems, clearIgnore, clearSubs, clearCats, clearChat ->
                showResetDialog = false
                viewModel.resetWorkspace(
                    clearTransactions = clearTxs,
                    clearAlertLogs = clearAlerts,
                    clearMerchantRules = clearRules,
                    clearMemories = clearMems,
                    clearIgnoreRules = clearIgnore,
                    clearSubscriptions = clearSubs,
                    clearCustomCategories = clearCats,
                    clearChatHistory = clearChat
                )
            }
        )
    }
}

@Composable
internal fun BudgetCaptureSubScreen(
    settings: AppSettings,
    categories: List<CategoryEntity>,
    rules: List<MerchantRuleEntity>,
    memories: List<ClassificationMemoryEntity>,
    ignoredRules: List<IgnoredAlertRuleEntity>,
    viewModel: LibreSaveViewModel
) {
    val context = LocalContext.current
    var capInput by remember(settings.monthlyCapMinor) {
        mutableStateOf(com.example.data.MoneyMath.formatMinorEditable(settings.monthlyCapMinor))
    }
    var capError by remember { mutableStateOf(false) }
    val capShake = rememberShakeController()
    var newCategoryName by remember { mutableStateOf("") }
    var newCategoryType by remember { mutableStateOf(TxType.EXPENSE) }
    var newMemoryText by remember { mutableStateOf("") }
    var newIgnorePattern by remember { mutableStateOf("") }
    var newIgnoreType by remember { mutableStateOf(IgnoreMatchType.SENDER) }
    var purgeMatching by remember { mutableStateOf(true) }
    val currencyPresets = remember { listOf("$", "€", "£", "₹", "Rs", "AED", "¥") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionCard {
                Text("Monthly Cap & Currency", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = capInput,
                        onValueChange = {
                            if (it.matches(Regex("^\\d*\\.?\\d{0,2}$"))) {
                                capInput = it
                                capError = false
                            }
                        },
                        label = { Text("Monthly Cap (${settings.currencySymbol})") },
                        isError = capError,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .shakeOnError(capShake)
                    )
                    Button(
                        onClick = {
                            val parsedMinor = com.example.data.MoneyMath.parseMajorToMinor(capInput, allowZero = false)
                            if (parsedMinor != null) {
                                capError = false
                                viewModel.setMonthlyCapMinor(parsedMinor)
                                Toast.makeText(context, "Monthly cap updated", Toast.LENGTH_SHORT).show()
                            } else {
                                capError = true
                                capShake.shake()
                            }
                        }
                    ) { Text("Save") }
                }
                Spacer(Modifier.height(12.dp))
                Text("Currency", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.rubberBandOverscroll()
                ) {
                    items(currencyPresets) { sym ->
                        FilterChip(
                            selected = settings.currencySymbol == sym,
                            onClick = { viewModel.setCurrencySymbol(sym) },
                            label = { Text(sym) }
                        )
                    }
                }
            }
        }

        item {
            SectionCard {
                Text("Auto-Capture & Classification", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                SettingsToggleRow(
                    title = "Bank App Notifications",
                    checked = settings.autoCaptureNotifications,
                    onCheckedChange = { on -> viewModel.updateSettings { it.copy(autoCaptureNotifications = on) } }
                )
                SettingsToggleRow(
                    title = "Direct Bank SMS",
                    checked = settings.autoCaptureSms,
                    onCheckedChange = { on -> viewModel.updateSettings { it.copy(autoCaptureSms = on) } }
                )
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = viewModel::reclassifyUncategorized,
                    modifier = Modifier.fillMaxWidth().testTag("reclassify_uncategorized_btn")
                ) {
                    Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Reclassify Uncategorized Entries")
                }
            }
        }

        item {
            SectionCard {
                Text("Custom Categories (${categories.size})", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = newCategoryType == TxType.EXPENSE,
                        onClick = { newCategoryType = TxType.EXPENSE },
                        label = { Text("Expense") }
                    )
                    FilterChip(
                        selected = newCategoryType == TxType.INCOME,
                        onClick = { newCategoryType = TxType.INCOME },
                        label = { Text("Income") }
                    )
                    FilterChip(
                        selected = newCategoryType == TxType.NON_EXPENSE,
                        onClick = { newCategoryType = TxType.NON_EXPENSE },
                        label = { Text("Transfer") }
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = newCategoryName,
                        onValueChange = { newCategoryName = it },
                        label = { Text("New category name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = {
                            if (newCategoryName.isNotBlank()) {
                                viewModel.addCustomCategory(newCategoryName, newCategoryType, 0xFF38BDF8L)
                                newCategoryName = ""
                            }
                        },
                        enabled = newCategoryName.isNotBlank()
                    ) { Text("Add") }
                }
            }
        }

        // Personal Classification Memories (also taught conversationally via Agent)
        item {
            SectionCard {
                Text("Classification Memories (${memories.size})", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Personal notes learned from Agent chat or added here to tailor classification to you.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = newMemoryText,
                        onValueChange = { newMemoryText = it },
                        label = { Text("e.g. Transfers to Ali are rent") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = {
                            if (newMemoryText.isNotBlank()) {
                                viewModel.addClassificationMemory(newMemoryText)
                                newMemoryText = ""
                            }
                        },
                        enabled = newMemoryText.isNotBlank()
                    ) { Text("Save") }
                }
                if (memories.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    memories.take(15).forEach { mem ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = mem.memoryText,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { viewModel.deleteClassificationMemory(mem.id) }) {
                                Icon(Icons.Filled.Delete, contentDescription = "Delete memory", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }

        // Blocked Spam / Promo Senders & Keywords
        item {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Block, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(6.dp))
                    Text("Blocked Promo / Spam Alerts (${ignoredRules.size})", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = newIgnoreType == IgnoreMatchType.SENDER,
                        onClick = { newIgnoreType = IgnoreMatchType.SENDER },
                        label = { Text("Sender") }
                    )
                    FilterChip(
                        selected = newIgnoreType == IgnoreMatchType.KEYWORD,
                        onClick = { newIgnoreType = IgnoreMatchType.KEYWORD },
                        label = { Text("Keyword") }
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = newIgnorePattern,
                        onValueChange = { newIgnorePattern = it },
                        label = { Text("Sender or promo word (e.g. ZONG)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("ignore_rule_input")
                    )
                    FilledTonalButton(
                        onClick = {
                            if (newIgnorePattern.trim().length >= 2) {
                                viewModel.addIgnoredAlertRule(newIgnorePattern, newIgnoreType, purgeMatching)
                                newIgnorePattern = ""
                            }
                        },
                        enabled = newIgnorePattern.trim().length >= 2
                    ) { Text("Block") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = purgeMatching, onCheckedChange = { purgeMatching = it })
                    Text(
                        text = "Also delete existing matching transactions",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (ignoredRules.isNotEmpty()) {
                    ignoredRules.take(15).forEach { rule ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${rule.matchType}: ${rule.displayLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { viewModel.deleteIgnoredAlertRule(rule.id) }) {
                                Icon(Icons.Filled.Delete, contentDescription = "Unblock", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }

        if (rules.isNotEmpty()) {
            item {
                SectionCard {
                    Text("Learned Merchant Rules (${rules.size})", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    rules.take(25).forEach { rule ->
                        val typeBadge = rule.targetTxType?.let { " [$it]" }.orEmpty()
                        val dirBadge = rule.directionFilter?.let { " · $it" }.orEmpty()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = if (rule.alwaysAsk) {
                                            "${rule.displayMerchant} (Variable)"
                                        } else {
                                            "${rule.displayMerchant} → ${rule.categoryId}$typeBadge"
                                        },
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    if (rule.alwaysAsk) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.tertiaryContainer
                                        ) {
                                            Text(
                                                text = "ALWAYS ASK",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = "${rule.normalizedPattern}$dirBadge",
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
    }
}

@Composable
internal fun AppUpdatesSubScreen(
    settings: AppSettings,
    viewModel: LibreSaveViewModel
) {
    val context = LocalContext.current
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()

    fun checkCanInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    var canInstallUnknownApps by remember { mutableStateOf(checkCanInstall()) }

    LifecycleResumeEffect(Unit) {
        canInstallUnknownApps = checkCanInstall()
        onPauseOrDispose {}
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.setAutoCheckUpdates(true)
        } else {
            viewModel.setAutoCheckUpdates(true)
            Toast.makeText(context, "Auto-check enabled (enable Notifications to receive update alerts).", Toast.LENGTH_SHORT).show()
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text("LibreSave v${viewModel.currentVersionName}", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Direct updates from GitHub Releases",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                when (val st = updateState) {
                    AppUpdateState.Idle -> {
                        Text(
                            text = "Tap below to check for the latest release on GitHub.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    AppUpdateState.Checking -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("Checking GitHub Releases...", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    is AppUpdateState.UpToDate -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = incomeColor(), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "You're on the latest version (v${st.currentVersion}).",
                                style = MaterialTheme.typography.bodySmall,
                                color = incomeColor()
                            )
                        }
                    }
                    is AppUpdateState.UpdateAvailable -> {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val sizeLabel = if (st.release.apkSizeBytes > 0L) {
                                    " · ${st.release.apkSizeBytes / (1024L * 1024L)} MB"
                                } else ""
                                Text(
                                    text = "New Release: ${st.release.tagName}$sizeLabel",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                if (st.release.releaseNotes.isNotBlank()) {
                                    Text(
                                        text = st.release.releaseNotes.take(400),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Button(
                                    onClick = viewModel::downloadAndInstallUpdate,
                                    modifier = Modifier.fillMaxWidth().testTag("download_install_update_btn")
                                ) {
                                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Download & Install ${st.release.tagName}")
                                }
                            }
                        }
                    }
                    is AppUpdateState.Downloading -> {
                        Text(
                            text = "Downloading ${st.release.tagName}...",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Spacer(Modifier.height(8.dp))
                        if (st.totalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { (st.progressPercent / 100f).coerceIn(0.01f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val doneMb = st.downloadedBytes / (1024L * 1024L)
                            val label = if (st.totalBytes > 0L) {
                                val totalMb = (st.totalBytes / (1024L * 1024L)).coerceAtLeast(1L)
                                "$doneMb / $totalMb MB · ${st.progressPercent}%"
                            } else {
                                "$doneMb MB downloaded"
                            }
                            Text(label, style = MaterialTheme.typography.labelSmall, fontFamily = MonoFontFamily)
                            TextButton(onClick = viewModel::cancelUpdateDownload) {
                                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Cancel")
                            }
                        }
                    }
                    is AppUpdateState.ReadyToInstall -> {
                        val stillNeedsPerm = st.needsUnknownSourcesPermission && !canInstallUnknownApps
                        Text(
                            text = if (stillNeedsPerm) {
                                "Allow LibreSave to install unknown apps in Android Settings, then tap Install below."
                            } else {
                                "${st.release.tagName} downloaded and ready to install."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (stillNeedsPerm) MaterialTheme.colorScheme.primary else incomeColor()
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = viewModel::downloadAndInstallUpdate,
                            modifier = Modifier.fillMaxWidth().testTag("install_downloaded_apk_btn")
                        ) {
                            Text("Install ${st.release.tagName}")
                        }
                    }
                    is AppUpdateState.Error -> {
                        Text(
                            text = st.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { viewModel.checkForUpdates(manual = true) },
                        enabled = updateState !is AppUpdateState.Checking && updateState !is AppUpdateState.Downloading,
                        modifier = Modifier.weight(1f).testTag("check_updates_now_btn")
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Check Now")
                    }
                    OutlinedButton(
                        onClick = {
                            val url = settings.latestReleaseUrl.ifBlank { AppUpdateManager.RELEASES_PAGE_URL }
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("GitHub")
                    }
                }
            }
        }

        item {
            SectionCard {
                SettingsToggleRow(
                    title = "Auto-Check & Notify",
                    subtitle = "Periodically check GitHub Releases and post a notification when a new update is ready",
                    checked = settings.autoCheckUpdates,
                    onCheckedChange = { enabled ->
                        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            val granted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.POST_NOTIFICATIONS
                            ) == PackageManager.PERMISSION_GRANTED
                            if (!granted) {
                                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                return@SettingsToggleRow
                            }
                        }
                        viewModel.setAutoCheckUpdates(enabled)
                    }
                )
            }
        }
    }
}
