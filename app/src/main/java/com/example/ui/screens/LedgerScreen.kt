package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.CategoryEntity
import com.example.data.model.SubscriptionEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TxType
import com.example.ui.components.AnimatedCapProgressBar
import com.example.ui.components.DirectionalSlideContent
import com.example.ui.components.ResetWorkspaceDialog
import com.example.ui.components.TactileAccordion
import com.example.ui.components.TactileAnimatedVisibility
import com.example.ui.components.TactileButton
import com.example.ui.components.TactileTonalButton
import com.example.ui.components.TactileTooltip
import com.example.ui.components.WorkspaceResetCounts
import com.example.ui.components.categoryIcon
import com.example.ui.components.expenseColor
import com.example.ui.components.formatMoney
import com.example.ui.components.incomeColor
import com.example.ui.components.pressScale
import com.example.ui.components.rememberShakeController
import com.example.ui.components.rubberBandOverscroll
import com.example.ui.components.shakeOnError
import com.example.ui.components.tactileEntrance
import com.example.ui.components.velocitySpringSwipe
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.WarningAmberDark
import com.example.ui.viewmodel.LibreSaveViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LedgerScreen(
    viewModel: LibreSaveViewModel,
    onNavigateToImport: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val ledger by viewModel.ledgerState.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val ledgerTab by viewModel.ledgerTab.collectAsStateWithLifecycle()
    val selectedCategoryFilter by viewModel.selectedCategoryFilter.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val subscriptions by viewModel.subscriptions.collectAsStateWithLifecycle()
    val detectedSubs by viewModel.detectedSubscriptions.collectAsStateWithLifecycle()
    val hasUrgentSubs by viewModel.hasUrgentSubs.collectAsStateWithLifecycle()
    val allTransactions by viewModel.transactions.collectAsStateWithLifecycle()
    val recentAlerts by viewModel.recentAlerts.collectAsStateWithLifecycle()
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val ignoredAlertRules by viewModel.ignoredAlertRules.collectAsStateWithLifecycle()
    val chatMessages by viewModel.chatMessages.collectAsStateWithLifecycle()

    var previousTab by remember { mutableIntStateOf(ledgerTab) }
    var tabSlideDir by remember { mutableIntStateOf(1) }
    var monthSlideDir by remember { mutableIntStateOf(1) }

    var showSearch by remember { mutableStateOf(false) }
    var editingTx by remember { mutableStateOf<TransactionEntity?>(null) }
    var showEntrySheet by remember { mutableStateOf(false) }
    var editingSub by remember { mutableStateOf<SubscriptionEntity?>(null) }
    var showSubSheet by remember { mutableStateOf(false) }
    var showCapDialog by remember { mutableStateOf(false) }
    var showCustomCatDialog by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }

    val currency = settings.currencySymbol
    val isNonExpenseTab = ledgerTab == 1
    val isSubsTab = ledgerTab == 2
    val activeGroups = if (isNonExpenseTab) ledger.nonExpenseDayGroups else ledger.dayGroups
    val activeReviewCount = if (isNonExpenseTab) ledger.nonExpenseReviewCount else ledger.reviewCount
    val activeCategories = remember(categories, isNonExpenseTab) {
        if (isNonExpenseTab) {
            categories.filter { it.type == TxType.NON_EXPENSE }
        } else {
            categories.filter { it.type != TxType.NON_EXPENSE }
        }
    }

    fun selectTab(next: Int) {
        if (next != ledgerTab) {
            tabSlideDir = if (next > ledgerTab) 1 else -1
            previousTab = ledgerTab
            viewModel.setLedgerTab(next)
        }
    }

    fun shiftMonthDirectional(delta: Int) {
        monthSlideDir = if (delta >= 0) 1 else -1
        viewModel.shiftMonth(delta)
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Sticky Header + 3-Tab Switcher
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "LibreSave",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        if (!isSubsTab) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.velocitySpringSwipe(
                                    onSwipeLeft = { shiftMonthDirectional(1) },
                                    onSwipeRight = { shiftMonthDirectional(-1) }
                                )
                            ) {
                                IconButton(
                                    onClick = { shiftMonthDirectional(-1) },
                                    modifier = Modifier.size(36.dp).testTag("prev_month_btn")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month")
                                }
                                DirectionalSlideContent(
                                    targetState = ledger.monthLabel,
                                    direction = monthSlideDir,
                                    label = "month_label_slide"
                                ) { label ->
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(
                                    onClick = { shiftMonthDirectional(1) },
                                    modifier = Modifier.size(36.dp).testTag("next_month_btn")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month")
                                }
                            }
                        } else {
                            Text(
                                text = "Subscriptions & Free Trials",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!isSubsTab) {
                            IconButton(
                                onClick = {
                                    showSearch = !showSearch
                                    if (!showSearch) viewModel.setSearchQuery("")
                                },
                                modifier = Modifier.testTag("toggle_search_btn")
                            ) {
                                Icon(
                                    imageVector = if (showSearch) Icons.Filled.Close else Icons.Filled.Search,
                                    contentDescription = "Search transactions"
                                )
                            }
                        }
                        IconButton(
                            onClick = { showResetDialog = true },
                            modifier = Modifier.testTag("ledger_reset_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteSweep,
                                contentDescription = "Reset ledger and history",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // 3-Tab Segmented Switcher: Spending | Transfers | Subs
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = ledgerTab == 0,
                        onClick = { selectTab(0) },
                        shape = SegmentedButtonDefaults.itemShape(0, 3),
                        modifier = Modifier.testTag("ledger_tab_spending")
                    ) {
                        Text("Spending", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    SegmentedButton(
                        selected = ledgerTab == 1,
                        onClick = { selectTab(1) },
                        shape = SegmentedButtonDefaults.itemShape(1, 3),
                        modifier = Modifier.testTag("ledger_tab_non_expense")
                    ) {
                        Text("Transfers", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    SegmentedButton(
                        selected = ledgerTab == 2,
                        onClick = { selectTab(2) },
                        shape = SegmentedButtonDefaults.itemShape(2, 3),
                        modifier = Modifier.testTag("ledger_tab_subs")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("Subs", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (hasUrgentSubs) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(WarningAmberDark)
                                )
                            }
                        }
                    }
                }

                TactileAnimatedVisibility(visible = showSearch && !isSubsTab) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = viewModel::setSearchQuery,
                        placeholder = { Text("Search merchant or note...") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ledger_search_input")
                    )
                }
            }

            // Direction-aware tab body
            DirectionalSlideContent(
                targetState = ledgerTab,
                direction = tabSlideDir,
                modifier = Modifier.weight(1f),
                label = "ledger_tab_slide"
            ) { activeTab ->
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (activeTab == 2) {
                        subscriptionsTabItems(
                            subscriptions = subscriptions,
                            detectedCandidates = detectedSubs,
                            currency = currency,
                            onAddSubscription = {
                                editingSub = null
                                showSubSheet = true
                            },
                            onEditSubscription = { sub ->
                                editingSub = sub
                                showSubSheet = true
                            },
                            onTogglePause = viewModel::toggleSubscriptionStatus,
                            onCancelSubscription = viewModel::cancelSubscription,
                            onTrackCandidate = viewModel::trackDetectedSubscription,
                            onDismissCandidate = viewModel::dismissDetectedSubscription
                        )
                    } else {
                        val nonExpTab = activeTab == 1
                        val groups = if (nonExpTab) ledger.nonExpenseDayGroups else ledger.dayGroups
                        val revCount = if (nonExpTab) ledger.nonExpenseReviewCount else ledger.reviewCount
                        val catsForTab = if (nonExpTab) {
                            categories.filter { it.type == TxType.NON_EXPENSE }
                        } else {
                            categories.filter { it.type != TxType.NON_EXPENSE }
                        }

                        if (!nonExpTab) {
                            // Monthly Spending Cap Hero Card (real EXPENSE only) — swipeable left/right for months!
                            item(key = "hero_cap", contentType = "hero") {
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .velocitySpringSwipe(
                                            onSwipeLeft = { shiftMonthDirectional(1) },
                                            onSwipeRight = { shiftMonthDirectional(-1) }
                                        )
                                        .tactileEntrance(),
                                    shape = RoundedCornerShape(24.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                    )
                                ) {
                                    Column(modifier = Modifier.padding(20.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "MONTHLY SPENDING CAP",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Surface(
                                                shape = CircleShape,
                                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .testTag("edit_cap_chip")
                                                    .clickable { showCapDialog = true }
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Icon(
                                                        Icons.Filled.Edit,
                                                        contentDescription = "Edit monthly cap",
                                                        modifier = Modifier.size(13.dp),
                                                        tint = MaterialTheme.colorScheme.primary
                                                    )
                                                    Spacer(Modifier.width(4.dp))
                                                    Text(
                                                        text = "Cap ${formatMoney(ledger.capMinor, currency)}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = MonoFontFamily
                                                    )
                                                }
                                            }
                                        }

                                        Spacer(Modifier.height(8.dp))

                                        Text(
                                            text = formatMoney(ledger.totalSpentMinor, currency),
                                            style = MaterialTheme.typography.displayLarge,
                                            fontFamily = MonoFontFamily,
                                            color = if (ledger.capRatio > 1f) expenseColor() else MaterialTheme.colorScheme.onSurface
                                        )

                                        Spacer(Modifier.height(4.dp))

                                        TactileTooltip(
                                            text = "Daily safe pace = remaining cap divided by ${ledger.daysLeftInMonth} remaining days in ${ledger.monthLabel}."
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Text(
                                                    text = if (ledger.remainingCapMinor >= 0) {
                                                        "${formatMoney(ledger.remainingCapMinor, currency)} left · ${formatMoney(ledger.dailySafeMinor, currency)}/day (${ledger.daysLeftInMonth}d left)"
                                                    } else {
                                                        "Over cap by ${formatMoney(-ledger.remainingCapMinor, currency)}"
                                                    },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (ledger.remainingCapMinor < 0) expenseColor() else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Icon(
                                                    Icons.Filled.Info,
                                                    contentDescription = "Daily safe pace info",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                                    modifier = Modifier.size(13.dp)
                                                )
                                            }
                                        }

                                        Spacer(Modifier.height(14.dp))
                                        AnimatedCapProgressBar(ratio = ledger.capRatio)
                                        Spacer(Modifier.height(16.dp))

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            SummaryPill(
                                                label = "Income",
                                                value = formatMoney(ledger.totalIncomeMinor, currency, showPlus = true),
                                                accent = incomeColor(),
                                                modifier = Modifier.weight(1f)
                                            )
                                            SummaryPill(
                                                label = "Net Flow",
                                                value = formatMoney(ledger.netMinor, currency, showPlus = ledger.netMinor > 0),
                                                accent = if (ledger.netMinor >= 0) incomeColor() else expenseColor(),
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }

                            if (ledger.topCategories.isNotEmpty() && ledger.totalSpentMinor > 0L) {
                                item(key = "top_categories", contentType = "top_cats") {
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(18.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(16.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Text(
                                                text = "Top Categories",
                                                style = MaterialTheme.typography.titleSmall
                                            )
                                            ledger.topCategories.forEach { (catId, amt) ->
                                                val cat = ledger.categoryMap[catId]
                                                val pct = (amt.toFloat() / ledger.totalSpentMinor.toFloat()).coerceIn(0f, 1f)
                                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Text(
                                                            text = cat?.name ?: catId,
                                                            style = MaterialTheme.typography.bodySmall
                                                        )
                                                        Text(
                                                            text = "${formatMoney(amt, currency)} (${(pct * 100).toInt()}%)",
                                                            style = MaterialTheme.typography.bodySmall,
                                                            fontFamily = MonoFontFamily,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .height(6.dp)
                                                            .clip(CircleShape)
                                                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxWidth(pct)
                                                                .height(6.dp)
                                                                .clip(CircleShape)
                                                                .background(Color(cat?.colorHex ?: 0xFF4ADE80L))
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            // Non-Expenses & Transfers Summary Card
                            item(key = "hero_non_expense", contentType = "hero_non_expense") {
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .velocitySpringSwipe(
                                            onSwipeLeft = { shiftMonthDirectional(1) },
                                            onSwipeRight = { shiftMonthDirectional(-1) }
                                        )
                                        .tactileEntrance(),
                                    shape = RoundedCornerShape(24.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                    )
                                ) {
                                    Column(modifier = Modifier.padding(20.dp)) {
                                        TactileTooltip(
                                            text = "Non-expenses never count against your Monthly Spending Cap."
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Icon(
                                                    Icons.Filled.SwapHoriz,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Text(
                                                    text = "NON-EXPENSES & TRANSFERS",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Icon(
                                                    Icons.Filled.Info,
                                                    contentDescription = "Transfer info",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            text = formatMoney(ledger.totalNonExpenseMinor, currency),
                                            style = MaterialTheme.typography.displayMedium,
                                            fontFamily = MonoFontFamily,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = "Self-transfers, wallet reloads, card payments & repayments. Excluded from Monthly Spending Cap.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        // Needs-Review Quick Triage Banner
                        if (revCount > 0 && selectedCategoryFilter != "__REVIEW__") {
                            item(key = "review_banner") {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable { viewModel.setCategoryFilter("__REVIEW__") }
                                        .testTag("needs_review_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                Icons.Filled.NotificationsActive,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = "Review $revCount uncategorized / variable item${if (revCount == 1) "" else "s"}",
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.onTertiaryContainer
                                            )
                                        }
                                        Text(
                                            text = "Triage",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }

                        item(key = "filter_strip", contentType = "filters") {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.rubberBandOverscroll()
                            ) {
                                item(key = "all_chip") {
                                    FilterChip(
                                        selected = selectedCategoryFilter == null,
                                        onClick = { viewModel.setCategoryFilter(null) },
                                        label = {
                                            Text("All (${if (nonExpTab) ledger.nonExpenseCount else ledger.spendingCount})")
                                        }
                                    )
                                }
                                if (revCount > 0) {
                                    item(key = "review_chip") {
                                        FilterChip(
                                            selected = selectedCategoryFilter == "__REVIEW__",
                                            onClick = { viewModel.setCategoryFilter("__REVIEW__") },
                                            label = { Text("Needs Review ($revCount)") }
                                        )
                                    }
                                }
                                items(catsForTab, key = { it.id }) { cat ->
                                    FilterChip(
                                        selected = selectedCategoryFilter == cat.id,
                                        onClick = {
                                            viewModel.setCategoryFilter(if (selectedCategoryFilter == cat.id) null else cat.id)
                                        },
                                        label = { Text(cat.name) }
                                    )
                                }
                            }
                        }

                        if (groups.isEmpty()) {
                            item(key = "empty_state", contentType = "empty") {
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(20.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            text = if (nonExpTab) {
                                                "No transfers or non-expenses for ${ledger.monthLabel}"
                                            } else {
                                                "No transactions for ${ledger.monthLabel}"
                                            },
                                            style = MaterialTheme.typography.titleMedium
                                        )
                                        Text(
                                            text = if (nonExpTab) {
                                                "Self-transfers, wallet reloads, card payments & repayments show up here automatically."
                                            } else {
                                                "Add an entry manually or import CSV/PDF statements."
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            TactileButton(
                                                onClick = {
                                                    editingTx = null
                                                    showEntrySheet = true
                                                },
                                                modifier = Modifier.testTag("empty_add_entry_btn")
                                            ) {
                                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Add Entry")
                                            }
                                            TactileTonalButton(
                                                onClick = onNavigateToImport,
                                                modifier = Modifier.testTag("empty_import_btn")
                                            ) {
                                                Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Import")
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            groups.forEach { group ->
                                item(key = "header_${if (nonExpTab) "ne_" else ""}${group.header}", contentType = "day_header") {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 6.dp, bottom = 2.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = group.header,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = if (nonExpTab) {
                                                formatMoney(group.dayNetMinor, currency)
                                            } else {
                                                formatMoney(group.dayNetMinor, currency, showPlus = group.dayNetMinor > 0)
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = MonoFontFamily,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                items(group.items, key = { it.id }, contentType = { "tx_row" }) { tx ->
                                    val cat = ledger.categoryMap[tx.categoryId]
                                    TransactionRowCard(
                                        tx = tx,
                                        category = cat,
                                        currency = currency,
                                        compact = settings.compactMode,
                                        showQuickTriage = selectedCategoryFilter == "__REVIEW__" && tx.needsReview,
                                        onQuickClassify = { newType, newCat ->
                                            viewModel.quickClassifyTransaction(tx, newType, newCat)
                                        },
                                        onClick = {
                                            editingTx = tx
                                            showEntrySheet = true
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        val fabInteraction = remember { MutableInteractionSource() }
        FloatingActionButton(
            onClick = {
                if (isSubsTab) {
                    editingSub = null
                    showSubSheet = true
                } else {
                    editingTx = null
                    showEntrySheet = true
                }
            },
            interactionSource = fabInteraction,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .pressScale(fabInteraction)
                .testTag(if (isSubsTab) "fab_add_subscription" else "fab_add_transaction")
        ) {
            Icon(
                Icons.Filled.Add,
                contentDescription = if (isSubsTab) "Add subscription" else "Add transaction"
            )
        }
    }

    if (showEntrySheet) {
        TransactionEditorSheet(
            existing = editingTx,
            defaultType = if (isNonExpenseTab) TxType.NON_EXPENSE else TxType.EXPENSE,
            categories = categories,
            currency = currency,
            onDismiss = { showEntrySheet = false },
            onSave = { amountMinor, type, merchant, catId, note, ts, saveRule, alwaysAsk ->
                viewModel.saveTransaction(
                    existingId = editingTx?.id,
                    amountMinor = amountMinor,
                    type = type,
                    merchant = merchant,
                    categoryId = catId,
                    note = note,
                    timestampMillis = ts,
                    saveAsRule = saveRule,
                    alwaysAsk = alwaysAsk
                )
                showEntrySheet = false
            },
            onDelete = { id ->
                viewModel.deleteTransaction(id)
                showEntrySheet = false
            },
            onRequestNewCategory = { showCustomCatDialog = true }
        )
    }

    if (showSubSheet) {
        SubscriptionEditorSheet(
            existing = editingSub,
            currency = currency,
            onDismiss = { showSubSheet = false },
            onSave = { name, amountMinor, cycle, customDays, isTrial, trialEnd, nextBill, remindDays, url, notes ->
                viewModel.saveSubscription(
                    existingId = editingSub?.id,
                    name = name,
                    amountMinor = amountMinor,
                    billingCycle = cycle,
                    customCycleDays = customDays,
                    isFreeTrial = isTrial,
                    trialEndMillis = trialEnd,
                    nextBillingMillis = nextBill,
                    remindDaysBefore = remindDays,
                    cancelUrl = url,
                    notes = notes
                )
                showSubSheet = false
            },
            onCancelSubscription = { sub ->
                viewModel.cancelSubscription(sub)
                showSubSheet = false
            },
            onDelete = { id ->
                viewModel.deleteSubscription(id)
                showSubSheet = false
            }
        )
    }

    if (showCapDialog) {
        MonthlyCapDialog(
            currentCapMinor = settings.monthlyCapMinor,
            currency = currency,
            onDismiss = { showCapDialog = false },
            onConfirm = { newCapMinor ->
                viewModel.setMonthlyCapMinor(newCapMinor)
                showCapDialog = false
            }
        )
    }

    if (showCustomCatDialog) {
        CustomCategoryDialog(
            onDismiss = { showCustomCatDialog = false },
            onCreate = { name, type ->
                viewModel.addCustomCategory(name, type, 0xFF38BDF8L)
                showCustomCatDialog = false
            }
        )
    }

    if (showResetDialog) {
        ResetWorkspaceDialog(
            counts = WorkspaceResetCounts(
                transactions = allTransactions.size,
                alertLogs = recentAlerts.size,
                subscriptions = subscriptions.size,
                merchantRules = rules.size,
                memories = memories.size,
                ignoreRules = ignoredAlertRules.size,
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
private fun SummaryPill(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontFamily = MonoFontFamily,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TransactionRowCard(
    tx: TransactionEntity,
    category: CategoryEntity?,
    currency: String,
    compact: Boolean,
    showQuickTriage: Boolean = false,
    onQuickClassify: (String, String) -> Unit = { _, _ -> },
    onClick: () -> Unit
) {
    val isIncome = tx.type == TxType.INCOME
    val isNonExpense = tx.type == TxType.NON_EXPENSE
    val accent = Color(category?.colorHex ?: 0xFF64748BL)
    val verticalPad = if (compact) 8.dp else 12.dp

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .testTag("tx_row_${tx.id}")
            .clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = verticalPad)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = categoryIcon(category?.iconKey ?: "label"),
                        contentDescription = category?.name ?: "Category",
                        tint = accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tx.merchant,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = category?.name ?: tx.categoryId,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (tx.source != "MANUAL") {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest
                            ) {
                                Text(
                                    text = tx.source,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                        if (tx.needsReview) {
                            Icon(
                                Icons.Filled.NotificationsActive,
                                contentDescription = "Needs review",
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = when {
                        isIncome -> formatMoney(tx.amountMinor, currency, showPlus = true)
                        isNonExpense -> formatMoney(tx.amountMinor, currency)
                        else -> "-${formatMoney(tx.amountMinor, currency)}"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    color = when {
                        isIncome -> incomeColor()
                        isNonExpense -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                )
            }

            if (showQuickTriage) {
                Spacer(Modifier.height(8.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.rubberBandOverscroll()
                ) {
                    item {
                        FilterChip(
                            selected = false,
                            onClick = { onQuickClassify(TxType.EXPENSE, "food") },
                            label = { Text("Food") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = false,
                            onClick = { onQuickClassify(TxType.EXPENSE, "shopping") },
                            label = { Text("Shopping") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = false,
                            onClick = { onQuickClassify(TxType.NON_EXPENSE, "transfer") },
                            label = { Text("Transfer") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = false,
                            onClick = { onQuickClassify(TxType.NON_EXPENSE, "loan_repayment") },
                            label = { Text("Loan") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = false,
                            onClick = onClick,
                            label = { Text("Edit...") }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TransactionEditorSheet(
    existing: TransactionEntity?,
    defaultType: String,
    categories: List<CategoryEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onSave: (Long, String, String, String, String, Long, Boolean, Boolean) -> Unit,
    onDelete: (Long) -> Unit,
    onRequestNewCategory: () -> Unit
) {
    var txType by remember { mutableStateOf(existing?.type ?: defaultType) }
    var amountText by remember {
        mutableStateOf(
            if (existing != null) com.example.data.MoneyMath.formatMinorDecimal(existing.amountMinor) else ""
        )
    }
    var amountError by remember { mutableStateOf(false) }
    var merchant by remember { mutableStateOf(existing?.merchant ?: "") }
    var note by remember { mutableStateOf(existing?.note ?: "") }
    var timestampMillis by remember { mutableLongStateOf(existing?.timestampMillis ?: System.currentTimeMillis()) }
    var showDatePicker by remember { mutableStateOf(false) }
    var rawExpanded by remember { mutableStateOf(false) }
    var saveAsRule by remember { mutableStateOf(false) }
    var alwaysAsk by remember { mutableStateOf(false) }
    var selectedCatId by remember {
        mutableStateOf(
            existing?.categoryId ?: when (txType) {
                TxType.INCOME -> "salary"
                TxType.NON_EXPENSE -> "transfer"
                else -> "food"
            }
        )
    }

    val shakeController = rememberShakeController()
    val dateFmt = remember { SimpleDateFormat("EEE, MMM dd, yyyy", Locale.US) }

    val filteredCats = remember(categories, txType) {
        categories.filter { it.type == txType }.ifEmpty { categories }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (existing == null) "New Entry" else "Edit Entry",
                    style = MaterialTheme.typography.titleLarge
                )
                if (existing != null) {
                    IconButton(
                        onClick = { onDelete(existing.id) },
                        modifier = Modifier.testTag("delete_tx_btn")
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete transaction", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = txType == TxType.EXPENSE,
                    onClick = {
                        txType = TxType.EXPENSE
                        if (categories.none { it.id == selectedCatId && it.type == TxType.EXPENSE }) {
                            selectedCatId = "food"
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(0, 3),
                    modifier = Modifier.testTag("type_expense_btn")
                ) { Text("Expense", maxLines = 1) }
                SegmentedButton(
                    selected = txType == TxType.INCOME,
                    onClick = {
                        txType = TxType.INCOME
                        if (categories.none { it.id == selectedCatId && it.type == TxType.INCOME }) {
                            selectedCatId = "salary"
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(1, 3),
                    modifier = Modifier.testTag("type_income_btn")
                ) { Text("Income", maxLines = 1) }
                SegmentedButton(
                    selected = txType == TxType.NON_EXPENSE,
                    onClick = {
                        txType = TxType.NON_EXPENSE
                        if (categories.none { it.id == selectedCatId && it.type == TxType.NON_EXPENSE }) {
                            selectedCatId = "transfer"
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(2, 3),
                    modifier = Modifier.testTag("type_non_expense_btn")
                ) { Text("Transfer", maxLines = 1) }
            }

            OutlinedTextField(
                value = amountText,
                onValueChange = { input ->
                    if (input.matches(Regex("^\\d*\\.?\\d{0,2}$"))) {
                        amountText = input
                        amountError = false
                    }
                },
                label = { Text("Amount ($currency)") },
                isError = amountError,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .shakeOnError(shakeController)
                    .testTag("tx_amount_input")
            )

            OutlinedTextField(
                value = merchant,
                onValueChange = { merchant = it },
                label = { Text("Merchant / Title") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tx_merchant_input")
            )

            // Editable Transaction Date Picker Row
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { showDatePicker = true }
                    .testTag("tx_date_picker_row")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.CalendarMonth,
                            contentDescription = "Transaction date",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = dateFmt.format(Date(timestampMillis)),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    Text("Change Date", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }

            // Collapsible Original Bank Narration (when non-blank)
            if (existing != null && existing.rawDescription.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TactileAccordion(
                        expanded = rawExpanded,
                        onToggle = { rawExpanded = !rawExpanded },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                        headerContent = {
                            Text(
                                text = "Original Bank Narration",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                        },
                        bodyContent = {
                            SelectionContainer {
                                Text(
                                    text = existing.rawDescription,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = MonoFontFamily,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 10.dp)
                                )
                            }
                        }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Category", style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = onRequestNewCategory) {
                    Text("+ Custom")
                }
            }

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.rubberBandOverscroll()
            ) {
                items(filteredCats, key = { it.id }) { cat ->
                    FilterChip(
                        selected = selectedCatId == cat.id,
                        onClick = { selectedCatId = cat.id },
                        label = { Text(cat.name) }
                    )
                }
            }

            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Note (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            if (existing != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            saveAsRule = !saveAsRule
                            if (saveAsRule) alwaysAsk = false
                        }
                ) {
                    Checkbox(
                        checked = saveAsRule,
                        onCheckedChange = {
                            saveAsRule = it
                            if (it) alwaysAsk = false
                        }
                    )
                    Text(
                        text = "Remember rule for future matching transactions",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            alwaysAsk = !alwaysAsk
                            if (alwaysAsk) saveAsRule = false
                        }
                ) {
                    Checkbox(
                        checked = alwaysAsk,
                        onCheckedChange = {
                            alwaysAsk = it
                            if (it) saveAsRule = false
                        }
                    )
                    Text(
                        text = "Always ask for this contact (variable purpose)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            TactileButton(
                onClick = {
                    val amtMinor = com.example.data.MoneyMath.parseMajorToMinor(amountText, allowZero = false)
                    if (amtMinor == null) {
                        amountError = true
                        shakeController.shake()
                        return@TactileButton
                    }
                    onSave(
                        amtMinor,
                        txType,
                        merchant.ifBlank { filteredCats.firstOrNull { it.id == selectedCatId }?.name ?: "Entry" },
                        selectedCatId,
                        note,
                        timestampMillis,
                        saveAsRule,
                        alwaysAsk
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("save_tx_button")
            ) {
                Text(if (existing == null) "Save to Ledger" else "Update Entry")
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    if (showDatePicker) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = com.example.data.MoneyMath.localMillisToUtcDatePickerMillis(timestampMillis)
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        pickerState.selectedDateMillis?.let {
                            timestampMillis = com.example.data.MoneyMath.utcDatePickerMillisToLocalNoon(it)
                        }
                        showDatePicker = false
                    }
                ) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("Cancel") }
            }
        ) {
            DatePicker(state = pickerState)
        }
    }
}

@Composable
private fun MonthlyCapDialog(
    currentCapMinor: Long,
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit
) {
    var text by remember { mutableStateOf(com.example.data.MoneyMath.formatMinorEditable(currentCapMinor)) }
    var isError by remember { mutableStateOf(false) }
    val shakeController = rememberShakeController()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Monthly Spending Cap") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = {
                    if (it.matches(Regex("^\\d*\\.?\\d{0,2}$"))) {
                        text = it
                        isError = false
                    }
                },
                label = { Text("Limit ($currency)") },
                isError = isError,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier.shakeOnError(shakeController)
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val valueMinor = com.example.data.MoneyMath.parseMajorToMinor(text, allowZero = false)
                    if (valueMinor == null) {
                        isError = true
                        shakeController.shake()
                    } else {
                        onConfirm(valueMinor)
                    }
                }
            ) {
                Text("Save Cap")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun CustomCategoryDialog(
    onDismiss: () -> Unit,
    onCreate: (String, String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(TxType.EXPENSE) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Category") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Category Name") },
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = type == TxType.EXPENSE, onClick = { type = TxType.EXPENSE }, label = { Text("Expense") })
                    FilterChip(selected = type == TxType.INCOME, onClick = { type = TxType.INCOME }, label = { Text("Income") })
                    FilterChip(selected = type == TxType.NON_EXPENSE, onClick = { type = TxType.NON_EXPENSE }, label = { Text("Transfer") })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { if (name.isNotBlank()) onCreate(name, type) },
                enabled = name.isNotBlank()
            ) { Text("Add") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
