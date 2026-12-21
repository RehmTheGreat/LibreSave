package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SyncAlt
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.notifications.LibreSaveNotificationCenter
import com.example.ui.screens.AgentScreen
import com.example.ui.screens.ImportSyncScreen
import com.example.ui.screens.LedgerScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.LibreSaveTheme
import com.example.ui.viewmodel.LibreSaveViewModel
import com.example.updater.AppUpdateManager
import com.example.updater.AppUpdateState
import kotlinx.coroutines.withTimeoutOrNull

private data class NavTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private enum class LaunchDestination {
    LEDGER,
    SUBS,
    UPDATES,
    ACCOUNT
}

class MainActivity : ComponentActivity() {

    private val viewModel: LibreSaveViewModel by viewModels()
    private val launchDestination = mutableStateOf<LaunchDestination?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.example.capture.ProxyKeepAliveService.start(this)
        handleLaunchIntent(intent)

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            LibreSaveTheme(
                themeMode = settings.themeMode,
                useDynamicColor = settings.useDynamicColor,
                amoledBlack = settings.amoledBlack,
                accentPalette = settings.accentPalette,
                appFontScale = settings.appFontScale
            ) {
                LibreSaveRoot(
                    viewModel = viewModel,
                    launchDestination = launchDestination.value,
                    onLaunchDestinationHandled = { launchDestination.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        if (intent == null) return
        when {
            intent.getBooleanExtra(LibreSaveNotificationCenter.EXTRA_OPEN_SUBS, false) -> {
                launchDestination.value = LaunchDestination.SUBS
                intent.removeExtra(LibreSaveNotificationCenter.EXTRA_OPEN_SUBS)
            }
            intent.getBooleanExtra(LibreSaveNotificationCenter.EXTRA_OPEN_LEDGER, false) -> {
                launchDestination.value = LaunchDestination.LEDGER
                intent.removeExtra(LibreSaveNotificationCenter.EXTRA_OPEN_LEDGER)
            }
            intent.getBooleanExtra(AppUpdateManager.EXTRA_OPEN_UPDATES, false) ||
                intent.getBooleanExtra(LibreSaveNotificationCenter.EXTRA_OPEN_UPDATES, false) -> {
                launchDestination.value = LaunchDestination.UPDATES
                intent.removeExtra(AppUpdateManager.EXTRA_OPEN_UPDATES)
                intent.removeExtra(LibreSaveNotificationCenter.EXTRA_OPEN_UPDATES)
            }
            intent.getBooleanExtra(LibreSaveNotificationCenter.EXTRA_OPEN_ACCOUNT, false) -> {
                launchDestination.value = LaunchDestination.ACCOUNT
                intent.removeExtra(LibreSaveNotificationCenter.EXTRA_OPEN_ACCOUNT)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshCurrentDate()
    }

    override fun onStop() {
        super.onStop()
        viewModel.onAppBackgrounded()
    }
}

@Composable
private fun LibreSaveRoot(
    viewModel: LibreSaveViewModel,
    launchDestination: LaunchDestination?,
    onLaunchDestinationHandled: () -> Unit
) {
    val tabs = remember {
        listOf(
            NavTab("Ledger", Icons.Filled.AccountBalanceWallet, Icons.Outlined.AccountBalanceWallet, "nav_ledger"),
            NavTab("Import", Icons.Filled.SyncAlt, Icons.Outlined.SyncAlt, "nav_import"),
            NavTab("Agent", Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome, "nav_agent"),
            NavTab("Settings", Icons.Filled.Settings, Icons.Outlined.Settings, "nav_settings")
        )
    }

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var openUpdatesInSettings by rememberSaveable { mutableStateOf(false) }
    var openAccountInSettings by rememberSaveable { mutableStateOf(false) }
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val hasUrgentSubs by viewModel.hasUrgentSubs.collectAsStateWithLifecycle()
    val lastDeletedTx by viewModel.lastDeletedTransaction.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val hasUpdateBadge = updateState is AppUpdateState.UpdateAvailable ||
        updateState is AppUpdateState.ReadyToInstall

    LaunchedEffect(Unit) {
        viewModel.checkForUpdates(manual = false)
    }

    LaunchedEffect(launchDestination) {
        when (launchDestination) {
            LaunchDestination.LEDGER -> {
                selectedTab = 0
                viewModel.setLedgerTab(0)
                onLaunchDestinationHandled()
            }
            LaunchDestination.SUBS -> {
                selectedTab = 0
                viewModel.setLedgerTab(2)
                onLaunchDestinationHandled()
            }
            LaunchDestination.UPDATES -> {
                selectedTab = 3
                openUpdatesInSettings = true
                onLaunchDestinationHandled()
            }
            LaunchDestination.ACCOUNT -> {
                selectedTab = 3
                openAccountInSettings = true
                onLaunchDestinationHandled()
            }
            null -> Unit
        }
    }

    LaunchedEffect(selectedTab) {
        viewModel.onTabChanged(selectedTab)
    }

    BackHandler(enabled = selectedTab != 0) {
        selectedTab = 0
    }

    LaunchedEffect(syncState.message) {
        val msg = syncState.message
        if (!msg.isNullOrBlank() && !syncState.isBusy) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSyncBanner()
        }
    }

    LaunchedEffect(lastDeletedTx?.id) {
        val deleted = lastDeletedTx ?: return@LaunchedEffect
        val result = withTimeoutOrNull(5_000L) {
            snackbarHostState.showSnackbar(
                message = "Deleted '${deleted.merchant}'",
                actionLabel = "Undo",
                withDismissAction = true,
                duration = SnackbarDuration.Indefinite
            )
        }
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.undoDeleteTransaction()
        } else {
            snackbarHostState.currentSnackbarData?.dismiss()
            viewModel.clearLastDeletedTransaction()
        }
    }

    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        if (useRail) {
            Scaffold(
                contentWindowInsets = WindowInsets.systemBars,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                containerColor = MaterialTheme.colorScheme.background
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                ) {
                    NavigationRail(modifier = Modifier.fillMaxHeight()) {
                        tabs.forEachIndexed { index, tab ->
                            NavigationRailItem(
                                selected = selectedTab == index,
                                onClick = { selectedTab = index },
                                icon = {
                                    NavTabIcon(
                                        tab = tab,
                                        selected = selectedTab == index,
                                        showDot = (index == 0 && hasUrgentSubs) || (index == 3 && hasUpdateBadge)
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        TabContent(
                            selectedTab = selectedTab,
                            viewModel = viewModel,
                            openUpdatesInSettings = openUpdatesInSettings,
                            onUpdatesOpened = { openUpdatesInSettings = false },
                            openAccountInSettings = openAccountInSettings,
                            onAccountOpened = { openAccountInSettings = false },
                            onSwitchTab = { selectedTab = it },
                            modifier = Modifier.widthIn(max = 760.dp)
                        )
                    }
                }
            }
        } else {
            // Hide bottom NavigationBar whenever the soft keyboard is visible on ANY tab
            // so bottom textboxes across Settings, Import, Ledger, and Agent are never covered.
            val showBottomBar = !isImeVisible
            Scaffold(
                contentWindowInsets = WindowInsets.systemBars,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                containerColor = MaterialTheme.colorScheme.background,
                bottomBar = {
                    if (showBottomBar) {
                        NavigationBar {
                            tabs.forEachIndexed { index, tab ->
                                NavigationBarItem(
                                    selected = selectedTab == index,
                                    onClick = { selectedTab = index },
                                    icon = {
                                        NavTabIcon(
                                            tab = tab,
                                            selected = selectedTab == index,
                                            showDot = (index == 0 && hasUrgentSubs) || (index == 3 && hasUpdateBadge)
                                        )
                                    },
                                    label = { Text(tab.label) },
                                    modifier = Modifier.testTag(tab.testTag)
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                TabContent(
                    selectedTab = selectedTab,
                    viewModel = viewModel,
                    openUpdatesInSettings = openUpdatesInSettings,
                    onUpdatesOpened = { openUpdatesInSettings = false },
                    openAccountInSettings = openAccountInSettings,
                    onAccountOpened = { openAccountInSettings = false },
                    onSwitchTab = { selectedTab = it },
                    modifier = Modifier
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                )
            }
        }
    }
}

@Composable
private fun NavTabIcon(
    tab: NavTab,
    selected: Boolean,
    showDot: Boolean
) {
    if (showDot) {
        BadgedBox(badge = { Badge() }) {
            Icon(
                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                contentDescription = tab.label
            )
        }
    } else {
        Icon(
            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
            contentDescription = tab.label
        )
    }
}

@Composable
private fun TabContent(
    selectedTab: Int,
    viewModel: LibreSaveViewModel,
    openUpdatesInSettings: Boolean,
    onUpdatesOpened: () -> Unit,
    openAccountInSettings: Boolean,
    onAccountOpened: () -> Unit,
    onSwitchTab: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    when (selectedTab) {
        0 -> LedgerScreen(
            viewModel = viewModel,
            onNavigateToImport = { onSwitchTab(1) },
            modifier = modifier
        )
        1 -> ImportSyncScreen(
            viewModel = viewModel,
            onNavigateToSettings = { onSwitchTab(3) },
            modifier = modifier
        )
        2 -> AgentScreen(
            viewModel = viewModel,
            onNavigateToSettings = { onSwitchTab(3) },
            modifier = modifier
        )
        else -> SettingsScreen(
            viewModel = viewModel,
            openUpdatesRequest = openUpdatesInSettings,
            onUpdatesRequestHandled = onUpdatesOpened,
            openAccountRequest = openAccountInSettings,
            onAccountRequestHandled = onAccountOpened,
            modifier = modifier
        )
    }
}
