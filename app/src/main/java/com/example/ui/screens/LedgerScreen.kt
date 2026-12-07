package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.example.data.model.TransactionEntity
import com.example.data.model.TxType
import com.example.ui.components.AnimatedCapProgressBar
import com.example.ui.components.categoryIcon
import com.example.ui.components.expenseColor
import com.example.ui.components.formatMoney
import com.example.ui.components.incomeColor
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.LibreSaveViewModel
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

    var showSearch by remember { mutableStateOf(false) }
    var editingTx by remember { mutableStateOf<TransactionEntity?>(null) }
    var showEntrySheet by remember { mutableStateOf(false) }
    var showCapDialog by remember { mutableStateOf(false) }
    var showCustomCatDialog by remember { mutableStateOf(false) }

    val currency = settings.currencySymbol
    val isNonExpenseTab = ledgerTab == 1
    val activeGroups = if (isNonExpenseTab) ledger.nonExpenseDayGroups else ledger.dayGroups
    val activeReviewCount = if (isNonExpenseTab) ledger.nonExpenseReviewCount else ledger.reviewCount
    val activeCategories = remember(categories, isNonExpenseTab) {
        if (isNonExpenseTab) {
            categories.filter { it.type == TxType.NON_EXPENSE }
        } else {
            categories.filter { it.type != TxType.NON_EXPENSE }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "header", contentType = "header") {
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
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { viewModel.shiftMonth(-1) },
                                modifier = Modifier.size(36.dp).testTag("prev_month_btn")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month")
                            }
                            Text(
                                text = ledger.monthLabel,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            IconButton(
                                onClick = { viewModel.shiftMonth(1) },
                                modifier = Modifier.size(36.dp).testTag("next_month_btn")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month")
                            }
                        }
                    }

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
            }

            // Segmented Tab Switcher: Spending & Income vs Non-Expenses & Transfers
            item(key = "ledger_tab_switcher", contentType = "switcher") {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = !isNonExpenseTab,
                        onClick = { viewModel.setLedgerTab(0) },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                        modifier = Modifier.testTag("ledger_tab_spending")
                    ) {
                        Text("Spending (${ledger.spendingCount})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    SegmentedButton(
                        selected = isNonExpenseTab,
                        onClick = { viewModel.setLedgerTab(1) },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                        modifier = Modifier.testTag("ledger_tab_non_expense")
                    ) {
                        Text("Non-Expenses (${ledger.nonExpenseCount})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            if (showSearch) {
                item(key = "search_bar", contentType = "search") {
                    AnimatedVisibility(visible = showSearch) {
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
            }

            if (!isNonExpenseTab) {
                // Monthly Spending Cap Hero Card (real EXPENSE only)
                item(key = "hero_cap", contentType = "hero") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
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

                            Text(
                                text = if (ledger.remainingCapMinor >= 0) {
                                    "${formatMoney(ledger.remainingCapMinor, currency)} left · ${formatMoney(ledger.dailySafeMinor, currency)}/day (${ledger.daysLeftInMonth}d left)"
                                } else {
                                    "Over cap by ${formatMoney(-ledger.remainingCapMinor, currency)}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (ledger.remainingCapMinor < 0) expenseColor() else MaterialTheme.colorScheme.onSurfaceVariant
                            )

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
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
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

            item(key = "filter_strip", contentType = "filters") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "all_chip") {
                        FilterChip(
                            selected = selectedCategoryFilter == null,
                            onClick = { viewModel.setCategoryFilter(null) },
                            label = {
                                Text("All (${if (isNonExpenseTab) ledger.nonExpenseCount else ledger.spendingCount})")
                            }
                        )
                    }
                    if (activeReviewCount > 0) {
                        item(key = "review_chip") {
                            FilterChip(
                                selected = selectedCategoryFilter == "__REVIEW__",
                                onClick = { viewModel.setCategoryFilter("__REVIEW__") },
                                label = { Text("Needs Review ($activeReviewCount)") }
                            )
                        }
                    }
                    items(activeCategories, key = { it.id }) { cat ->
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

            if (activeGroups.isEmpty()) {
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
                                text = if (isNonExpenseTab) {
                                    "No transfers or non-expenses for ${ledger.monthLabel}"
                                } else {
                                    "No transactions for ${ledger.monthLabel}"
                                },
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (isNonExpenseTab) {
                                    "Self-transfers, wallet reloads, card payments & repayments show up here automatically."
                                } else {
                                    "Add an entry manually or import CSV/PDF statements."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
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
                                FilledTonalButton(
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
                activeGroups.forEach { group ->
                    item(key = "header_${if (isNonExpenseTab) "ne_" else ""}${group.header}", contentType = "day_header") {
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
                                text = if (isNonExpenseTab) {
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
                            onClick = {
                                editingTx = tx
                                showEntrySheet = true
                            }
                        )
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = {
                editingTx = null
                showEntrySheet = true
            },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .testTag("fab_add_transaction")
        ) {
            Icon(Icons.Filled.Add, contentDescription = "Add transaction")
        }
    }

    if (showEntrySheet) {
        TransactionEditorSheet(
            existing = editingTx,
            defaultType = if (isNonExpenseTab) TxType.NON_EXPENSE else TxType.EXPENSE,
            categories = categories,
            currency = currency,
            onDismiss = { showEntrySheet = false },
            onSave = { amount, type, merchant, catId, note, ts, saveRule ->
                viewModel.saveTransaction(
                    existingId = editingTx?.id,
                    amountMajor = amount,
                    type = type,
                    merchant = merchant,
                    categoryId = catId,
                    note = note,
                    timestampMillis = ts,
                    saveAsRule = saveRule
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

    if (showCapDialog) {
        MonthlyCapDialog(
            currentCapMinor = settings.monthlyCapMinor,
            currency = currency,
            onDismiss = { showCapDialog = false },
            onConfirm = { newCap ->
                viewModel.setMonthlyCap(newCap)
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = verticalPad),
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
    onSave: (Double, String, String, String, String, Long, Boolean) -> Unit,
    onDelete: (Long) -> Unit,
    onRequestNewCategory: () -> Unit
) {
    var txType by remember { mutableStateOf(existing?.type ?: defaultType) }
    var amountText by remember {
        mutableStateOf(
            if (existing != null) String.format(Locale.US, "%.2f", existing.amountMinor / 100.0) else ""
        )
    }
    var merchant by remember { mutableStateOf(existing?.merchant ?: "") }
    var note by remember { mutableStateOf(existing?.note ?: "") }
    var saveAsRule by remember { mutableStateOf(false) }
    var selectedCatId by remember {
        mutableStateOf(
            existing?.categoryId ?: when (txType) {
                TxType.INCOME -> "salary"
                TxType.NON_EXPENSE -> "transfer"
                else -> "food"
            }
        )
    }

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
                    if (input.matches(Regex("^\\d*\\.?\\d{0,2}$"))) amountText = input
                },
                label = { Text("Amount ($currency)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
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

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        .clickable { saveAsRule = !saveAsRule }
                ) {
                    Checkbox(checked = saveAsRule, onCheckedChange = { saveAsRule = it })
                    Text(
                        text = "Remember rule for future matching transactions",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Button(
                onClick = {
                    val amt = amountText.toDoubleOrNull() ?: return@Button
                    if (amt > 0.0) {
                        onSave(
                            amt,
                            txType,
                            merchant.ifBlank { filteredCats.firstOrNull { it.id == selectedCatId }?.name ?: "Entry" },
                            selectedCatId,
                            note,
                            existing?.timestampMillis ?: System.currentTimeMillis(),
                            saveAsRule
                        )
                    }
                },
                enabled = (amountText.toDoubleOrNull() ?: 0.0) > 0.0,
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
}

@Composable
private fun MonthlyCapDialog(
    currentCapMinor: Long,
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (Double) -> Unit
) {
    var text by remember { mutableStateOf(String.format(Locale.US, "%.0f", currentCapMinor / 100.0)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Monthly Spending Cap") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.matches(Regex("^\\d*\\.?\\d{0,2}$"))) text = it },
                label = { Text("Limit ($currency)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true
            )
        },
        confirmButton = {
            Button(onClick = { text.toDoubleOrNull()?.takeIf { it > 0.0 }?.let(onConfirm) }) {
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
