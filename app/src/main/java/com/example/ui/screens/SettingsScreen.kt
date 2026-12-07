package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.ModelDownloadStatus
import com.example.ui.components.DirectionalSlideContent
import com.example.ui.components.formatMoney
import com.example.ui.viewmodel.LibreSaveViewModel
import com.example.updater.AppUpdateState

private enum class SettingsSubScreen(val title: String) {
    APPEARANCE("Appearance"),
    NOTIFICATIONS("Notifications"),
    ACCOUNT_BACKUP("Account & Backup"),
    CLOUD_AI("Cloud AI & ChatGPT"),
    ON_DEVICE_MODELS("On-Device Models"),
    BUDGET_CAPTURE("Budget & Capture"),
    UPDATES("App Updates")
}

@Composable
fun SettingsScreen(
    viewModel: LibreSaveViewModel,
    openUpdatesRequest: Boolean = false,
    onUpdatesRequestHandled: () -> Unit = {},
    openAccountRequest: Boolean = false,
    onAccountRequestHandled: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val localModels by viewModel.localModels.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val ignoredRules by viewModel.ignoredAlertRules.collectAsStateWithLifecycle()
    val engineState by viewModel.localEngineState.collectAsStateWithLifecycle()
    val codexLoginPending by viewModel.codexLoginPending.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()

    var activeSubScreen by rememberSaveable { mutableStateOf<SettingsSubScreen?>(null) }

    LaunchedEffect(openUpdatesRequest) {
        if (openUpdatesRequest) {
            activeSubScreen = SettingsSubScreen.UPDATES
            onUpdatesRequestHandled()
        }
    }

    LaunchedEffect(openAccountRequest) {
        if (openAccountRequest) {
            activeSubScreen = SettingsSubScreen.ACCOUNT_BACKUP
            onAccountRequestHandled()
        }
    }

    BackHandler(enabled = activeSubScreen != null) {
        activeSubScreen = null
    }

    DirectionalSlideContent(
        targetState = activeSubScreen,
        direction = if (activeSubScreen != null) 1 else -1,
        modifier = modifier.fillMaxSize(),
        label = "settings_nav"
    ) { sub ->
        if (sub != null) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Sub-screen Top Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { activeSubScreen = null },
                        modifier = Modifier.testTag("settings_back_btn")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Settings")
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = sub.title,
                        style = MaterialTheme.typography.titleLarge
                    )
                }

                when (sub) {
                    SettingsSubScreen.APPEARANCE -> AppearanceSubScreen(
                        settings = settings,
                        viewModel = viewModel
                    )
                    SettingsSubScreen.NOTIFICATIONS -> NotificationsSubScreen(
                        settings = settings,
                        viewModel = viewModel
                    )
                    SettingsSubScreen.ACCOUNT_BACKUP -> AccountBackupSubScreen(
                        settings = settings,
                        viewModel = viewModel
                    )
                    SettingsSubScreen.CLOUD_AI -> CloudAiSubScreen(
                        settings = settings,
                        codexLoginPending = codexLoginPending,
                        viewModel = viewModel
                    )
                    SettingsSubScreen.ON_DEVICE_MODELS -> OnDeviceModelsSubScreen(
                        settings = settings,
                        localModels = localModels,
                        engineState = engineState,
                        viewModel = viewModel,
                        onOpenCloudAi = { activeSubScreen = SettingsSubScreen.CLOUD_AI }
                    )
                    SettingsSubScreen.BUDGET_CAPTURE -> BudgetCaptureSubScreen(
                        settings = settings,
                        categories = categories,
                        rules = rules,
                        memories = memories,
                        ignoredRules = ignoredRules,
                        viewModel = viewModel
                    )
                    SettingsSubScreen.UPDATES -> AppUpdatesSubScreen(
                        settings = settings,
                        viewModel = viewModel
                    )
                }
            }
        } else {
            // Main Settings Hub — clean FOSS category tiles
            val downloadedCount = localModels.count {
                it.status == ModelDownloadStatus.READY && it.localFilePath.isNotBlank()
            }
            val configuredCloudCount = listOf(
                settings.chatGptAccessToken.isNotBlank(),
                settings.geminiApiKey.isNotBlank(),
                settings.groqApiKey.isNotBlank(),
                settings.customApiKey.isNotBlank()
            ).count { it }

            val hasBackupError = settings.lastBackupError.isNotBlank()
            val accountSubtitle = when {
                hasBackupError -> "Auto-backup issue · tap to retry"
                settings.accountNumber16.length == 16 -> {
                    val masked = "${settings.accountNumber16.take(4)} •••• ${settings.accountNumber16.takeLast(4)}"
                    "Signed in · $masked"
                }
                else -> "Optional 16-digit backup & local export"
            }

            val cloudSubtitle = buildList {
                if (settings.chatGptAccessToken.isNotBlank()) add("ChatGPT")
                if (settings.geminiApiKey.isNotBlank()) add("Gemini")
                if (settings.groqApiKey.isNotBlank()) add("Groq")
                if (settings.customApiKey.isNotBlank()) add(settings.customProviderName)
            }.joinToString(" · ").ifBlank {
                if (configuredCloudCount == 0) "ChatGPT, Gemini, Groq & Custom" else "$configuredCloudCount configured"
            }

            val localSubtitle = if (downloadedCount == 0) {
                "Download Qwen3-1.7B or LFM2.5-1.2B"
            } else {
                "$downloadedCount model${if (downloadedCount == 1) "" else "s"} downloaded"
            }

            val appearanceSubtitle = buildString {
                append(settings.themeMode.name.lowercase().replaceFirstChar { it.uppercase() })
                if (settings.amoledBlack) append(" · AMOLED")
                if (settings.useDynamicColor) append(" · Dynamic")
                if (settings.appFontScale != 1.0f) append(" · ${(settings.appFontScale * 100).toInt()}% text")
            }

            val enabledNotifChannels = listOf(
                settings.notifyDownloads,
                settings.notifyLiveTransactions,
                settings.notifyBudgetAndSubs,
                settings.notifyUpdates,
                settings.notifyReviewDigest
            ).count { it }
            val notificationsSubtitle = "$enabledNotifChannels of 5 alert channels enabled"

            val budgetSubtitle = "Cap ${formatMoney(settings.monthlyCapMinor, settings.currencySymbol)} · ${categories.size} categories"

            val updateSubtitle = when (val st = updateState) {
                is AppUpdateState.UpdateAvailable -> "Update available: ${st.release.tagName}"
                is AppUpdateState.Downloading -> "Downloading ${st.release.tagName} (${st.progressPercent}%)"
                is AppUpdateState.ReadyToInstall -> "Ready to install ${st.release.tagName}"
                else -> "v${viewModel.currentVersionName} · Auto-check ${if (settings.autoCheckUpdates) "on" else "off"}"
            }
            val highlightUpdate = updateState is AppUpdateState.UpdateAvailable || updateState is AppUpdateState.ReadyToInstall

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "settings_title") {
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                }

                item(key = "tile_appearance") {
                    SettingsCategoryRow(
                        icon = Icons.Filled.Palette,
                        title = "Appearance",
                        subtitle = appearanceSubtitle,
                        testTag = "settings_cat_appearance",
                        onClick = { activeSubScreen = SettingsSubScreen.APPEARANCE }
                    )
                }

                item(key = "tile_notifications") {
                    SettingsCategoryRow(
                        icon = Icons.Filled.Notifications,
                        title = "Notifications",
                        subtitle = notificationsSubtitle,
                        testTag = "settings_cat_notifications",
                        onClick = { activeSubScreen = SettingsSubScreen.NOTIFICATIONS }
                    )
                }

                item(key = "tile_account") {
                    SettingsCategoryRow(
                        icon = Icons.Filled.CloudQueue,
                        title = "Account & Backup",
                        subtitle = accountSubtitle,
                        highlightSubtitle = hasBackupError,
                        isErrorHighlight = hasBackupError,
                        testTag = "settings_cat_account",
                        onClick = { activeSubScreen = SettingsSubScreen.ACCOUNT_BACKUP }
                    )
                }

                item(key = "tile_cloud_ai") {
                    SettingsCategoryRow(
                        icon = Icons.Filled.AutoAwesome,
                        title = "Cloud AI & ChatGPT",
                        subtitle = cloudSubtitle,
                        testTag = "settings_cat_cloud_ai",
                        onClick = { activeSubScreen = SettingsSubScreen.CLOUD_AI }
                    )
                }

                item(key = "tile_local_models") {
                    SettingsCategoryRow(
                        icon = Icons.Filled.Memory,
                        title = "On-Device Models",
                        subtitle = localSubtitle,
                        testTag = "settings_cat_local_models",
                        onClick = { activeSubScreen = SettingsSubScreen.ON_DEVICE_MODELS }
                    )
                }

                item(key = "tile_budget") {
                    SettingsCategoryRow(
                        icon = Icons.Filled.AccountBalanceWallet,
                        title = "Budget & Capture",
                        subtitle = budgetSubtitle,
                        testTag = "settings_cat_budget",
                        onClick = { activeSubScreen = SettingsSubScreen.BUDGET_CAPTURE }
                    )
                }

                item(key = "tile_updates") {
                    SettingsCategoryRow(
                        icon = Icons.Filled.SystemUpdate,
                        title = "App Updates",
                        subtitle = updateSubtitle,
                        highlightSubtitle = highlightUpdate,
                        testTag = "settings_cat_updates",
                        onClick = { activeSubScreen = SettingsSubScreen.UPDATES }
                    )
                }

                item(key = "tile_about") {
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(14.dp))
                            Column {
                                Text("LibreSave v${viewModel.currentVersionName}", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "FOSS · Local-first · BYOK & On-Device",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCategoryRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    highlightSubtitle: Boolean = false,
    isErrorHighlight: Boolean = false,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .testTag(testTag)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        isErrorHighlight -> MaterialTheme.colorScheme.error
                        highlightSubtitle -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "Open $title",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun SettingsToggleRow(
    title: String,
    subtitle: String? = null,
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
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
