package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.prefs.AccentPalette
import com.example.data.prefs.ThemeMode
import com.example.data.sync.ServerBackupClient
import com.example.ui.components.ModelPickerBottomSheet
import com.example.ui.components.SectionCard
import com.example.ui.components.incomeColor
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.LibreSaveViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: LibreSaveViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val localModels by viewModel.localModels.collectAsStateWithLifecycle()

    var showModelPicker by remember { mutableStateOf(false) }
    var showServerScriptDialog by remember { mutableStateOf(false) }

    var serverUrlInput by remember(settings.serverBaseUrl) { mutableStateOf(settings.serverBaseUrl) }
    var signIn16Input by remember { mutableStateOf("") }
    var customCurrency by remember(settings.currencySymbol) { mutableStateOf(settings.currencySymbol) }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) viewModel.exportJsonToUri(uri) }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri -> if (uri != null) viewModel.exportCsvToUri(uri) }

    val importJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.importJsonFromUri(uri) }

    val currencyPresets = remember { listOf("$", "€", "£", "₹", "Rs", "AED", "¥") }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Settings", style = MaterialTheme.typography.headlineSmall)
            Text(
                text = "Customize LibreSave's native Material You UI, BYOK/local AI engines, and 16-digit self-hosted server backup.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 1. Appearance & FOSS UI Customization
        item {
            SectionCard {
                Text("Appearance & Native Android 12+ UI", style = MaterialTheme.typography.titleMedium)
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
                        subtitle = "Match Android 12+ wallpaper accent colors",
                        checked = settings.useDynamicColor,
                        onCheckedChange = viewModel::setDynamicColor
                    )
                }
                SettingsToggleRow(
                    title = "AMOLED Pure Black Dark Mode",
                    subtitle = "True #000000 OLED background in Dark Mode",
                    checked = settings.amoledBlack,
                    onCheckedChange = viewModel::setAmoledBlack
                )
                SettingsToggleRow(
                    title = "Compact Ledger Density",
                    subtitle = "Fit more transactions per screen",
                    checked = settings.compactMode,
                    onCheckedChange = viewModel::setCompactMode
                )

                if (!settings.useDynamicColor || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    Spacer(Modifier.height(8.dp))
                    Text("Accent Palette", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(AccentPalette.entries) { palette ->
                            FilterChip(
                                selected = settings.accentPalette == palette,
                                onClick = { viewModel.setAccentPalette(palette) },
                                label = { Text(palette.name.lowercase().replaceFirstChar { it.uppercase() }) }
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text("Currency Symbol", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(currencyPresets) { sym ->
                        FilterChip(
                            selected = settings.currencySymbol == sym,
                            onClick = {
                                customCurrency = sym
                                viewModel.setCurrencySymbol(sym)
                            },
                            label = { Text(sym) }
                        )
                    }
                }
            }
        }

        // 2. 16-Digit Account & Self-Hosted Server Backup
        item {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Dns, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("16-Digit Server Backup", style = MaterialTheme.typography.titleMedium)
                    }
                    IconButton(
                        onClick = { showServerScriptDialog = true },
                        modifier = Modifier.testTag("view_server_script_btn")
                    ) {
                        Icon(Icons.Filled.Terminal, contentDescription = "Self-hosted server setup guide")
                    }
                }
                Text(
                    text = "Mullvad-style 16-digit numbered login syncing full unencrypted JSON backups (ledger, rules, API keys & local model preferences) to your own server.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))

                OutlinedTextField(
                    value = serverUrlInput,
                    onValueChange = { serverUrlInput = it },
                    label = { Text("Your LibreSave Server URL (e.g. https://save.yourdomain.com)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("server_url_input")
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { viewModel.testBackupServer(serverUrlInput) },
                    enabled = serverUrlInput.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().testTag("test_server_btn")
                ) { Text("Test Server Connection") }

                Spacer(Modifier.height(12.dp))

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
                                    "YOUR 16-DIGIT ACCOUNT NUMBER",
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
                                Toast.makeText(context, "Copied 16-digit account number", Toast.LENGTH_SHORT).show()
                            }) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = "Copy 16-digit account number")
                            }
                        }
                    }

                    if (settings.lastServerSyncMillis > 0L) {
                        Spacer(Modifier.height(6.dp))
                        val fmt = SimpleDateFormat("MMM dd, HH:mm", Locale.US)
                        Text(
                            text = "Last synced: ${fmt.format(Date(settings.lastServerSyncMillis))}",
                            style = MaterialTheme.typography.labelSmall,
                            color = incomeColor()
                        )
                    }

                    Spacer(Modifier.height(10.dp))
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
                        title = "Auto-Backup After Ledger Changes",
                        subtitle = "Automatically upload fresh backup to your server",
                        checked = settings.autoBackupEnabled,
                        onCheckedChange = { on -> viewModel.updateSettings { it.copy(autoBackupEnabled = on) } }
                    )
                    TextButton(onClick = viewModel::signOut16DigitAccount) {
                        Text("Sign Out of 16-Digit Account")
                    }
                } else {
                    Button(
                        onClick = { viewModel.create16DigitServerAccount(serverUrlInput) },
                        enabled = serverUrlInput.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().testTag("create_16digit_btn")
                    ) {
                        Icon(Icons.Filled.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Generate New 16-Digit Account")
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = signIn16Input,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(16)
                            signIn16Input = digits
                        },
                        label = { Text("Existing 16-Digit Account Number") },
                        placeholder = { Text("1234567890123456") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("signin_16digit_input")
                    )
                    Spacer(Modifier.height(6.dp))
                    FilledTonalButton(
                        onClick = { viewModel.signIn16DigitAccount(serverUrlInput, signIn16Input) },
                        enabled = serverUrlInput.isNotBlank() && signIn16Input.length == 16,
                        modifier = Modifier.fillMaxWidth().testTag("signin_16digit_btn")
                    ) { Text("Sign In with 16-Digit Number") }
                }
            }
        }

        // 3. Local JSON & CSV Backup
        item {
            SectionCard {
                Text("Local On-Device JSON & CSV Backup", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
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
                        Text("Restore")
                    }
                }
            }
        }

        // 4. All AI Providers & Uncensored On-Device Models
        item {
            SettingsAiSection(
                settings = settings,
                localModels = localModels,
                viewModel = viewModel,
                onOpenModelPicker = { showModelPicker = true }
            )
        }
    }

    if (showModelPicker) {
        ModelPickerBottomSheet(
            settings = settings,
            localModels = localModels,
            onSelectProvider = { provider, localId ->
                viewModel.updateSettings { s ->
                    s.copy(
                        activeProvider = provider,
                        activeLocalModelId = localId ?: s.activeLocalModelId
                    )
                }
            },
            onDismiss = { showModelPicker = false }
        )
    }

    if (showServerScriptDialog) {
        val deployCmd = "sudo bash server/install_libresave_server.sh --domain save.yourdomain.com"
        AlertDialog(
            onDismissRequest = { showServerScriptDialog = false },
            title = { Text("Self-Hosted Server Setup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Copy the bundled server/ folder from this project to your Linux VPS (or hand it to your server AI agent) and run:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest
                    ) {
                        Text(
                            text = deployCmd,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = MonoFontFamily,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Text(
                        "Zero bloat: pure Python 3 + SQLite + systemd service + optional automatic HTTPS via Caddy, with an automatic health & signup self-test.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("LibreSave Server Install", deployCmd))
                    Toast.makeText(context, "Copied deploy command", Toast.LENGTH_SHORT).show()
                    showServerScriptDialog = false
                }) { Text("Copy Command") }
            },
            dismissButton = {
                TextButton(onClick = { showServerScriptDialog = false }) { Text("Close") }
            }
        )
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
