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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun LedgerScreen(
    viewModel: LibreSaveViewModel,
    onNavigateToImport: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val allTransactions by viewModel.transactions.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val selectedYear by viewModel.selectedYear.collectAsStateWithLifecycle()
    val selectedMonth by viewModel.selectedMonth.collectAsStateWithLifecycle()
    val selectedCategoryFilter by viewModel.selectedCategoryFilter.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()

    var showSearch by remember { mutableStateOf(false) }
    var editingTx by remember { mutableStateOf<TransactionEntity?>(null) }
    var showEntrySheet by remember { mutableStateOf(false) }
    var showCapDialog by remember { mutableStateOf(false) }
    var showCustomCatDialog by remember { mutableStateOf(false) }

    val categoryMap = remember(categories) { categories.associateBy { it.id } }

    val monthTransactions = remember(allTransactions, selectedYear, selectedMonth) {
        allTransactions.filter { tx ->
            val c = Calendar.getInstance().apply { timeInMillis = tx.timestampMillis }
            c.get(Calendar.YEAR) == selectedYear && c.get(Calendar.MONTH) == selectedMonth
        }
    }

    val filteredTransactions = remember(monthTransactions, selectedCategoryFilter, searchQuery) {
        monthTransactions.filter { tx ->
            val matchesCat = when (selectedCategoryFilter) {
                null -> true
                "__REVIEW__" -> tx.needsReview
                else -> tx.categoryId == selectedCategoryFilter
            }
            val matchesSearch = searchQuery.isBlank() ||
                tx.merchant.contains(searchQuery, ignoreCase = true) ||
                tx.note.contains(searchQuery, ignoreCase = true) ||
                tx.rawDescription.contains(searchQuery, ignoreCase = true)
            matchesCat && matchesSearch
        }
    }

    val totalSpentMinor = remember(monthTransactions) {
        monthTransactions.filter { it.type == TxType.EXPENSE }.sumOf { it.amountMinor }
    }
    val totalIncomeMinor = remember(monthTransactions) {
        monthTransactions.filter { it.type == TxType.INCOME }.sumOf { it.amountMinor }
    }
    val netMinor = totalIncomeMinor - totalSpentMinor
    val reviewCount = remember(monthTransactions) { monthTransactions.count { it.needsReview } }

    val capMinor = settings.monthlyCapMinor.coerceAtLeast(100L)
    val capRatio = totalSpentMinor.toFloat() / capMinor.toFloat()
    val remainingCapMinor = capMinor - totalSpentMinor

    val daysLeftInMonth = remember(selectedYear, selectedMonth) {
        val now = Calendar.getInstance()
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, selectedYear)
            set(Calendar.MONTH, selectedMonth)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        if (now.get(Calendar.YEAR) == selectedYear && now.get(Calendar.MONTH) == selectedMonth) {
            (maxDay - now.get(Calendar.DAY_OF_MONTH) + 1).coerceAtLeast(1)
        } else {
            maxDay
        }
    }
    val dailySafeMinor = (remainingCapMinor / daysLeftInMonth).coerceAtLeast(0L)

    val monthLabel = remember(selectedYear, selectedMonth) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, selectedYear)
            set(Calendar.MONTH, selectedMonth)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        SimpleDateFormat("MMMM yyyy", Locale.US).format(cal.time)
    }

    val groupedByDay = remember(filteredTransactions) {
        val dayFmt = SimpleDateFormat("EEE, MMM dd", Locale.US)
        filteredTransactions.groupBy { dayFmt.format(Date(it.timestampMillis)) }
    }

    val topCategories = remember(monthTransactions) {
        monthTransactions.filter { it.type == TxType.EXPENSE }
            .groupBy { it.categoryId }
            .mapValues { (_, list) -> list.sumOf { it.amountMinor } }
            .entries
            .sortedByDescending { it.value }
            .take(4)
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header: Brand + Month Switcher + Search
            item {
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
                                text = monthLabel,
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

            item {
                AnimatedVisibility(visible = showSearch) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = viewModel::setSearchQuery,
                        placeholder = { Text("Search merchant, note, or raw narration...") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ledger_search_input")
                    )
                }
            }

            // Monthly Spending Cap Hero Card
            item {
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
                                        text = "Cap ${formatMoney(capMinor, settings.currencySymbol)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = MonoFontFamily
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(8.dp))

                        Text(
                            text = formatMoney(totalSpentMinor, settings.currencySymbol),
                            style = MaterialTheme.typography.displayLarge,
                            fontFamily = MonoFontFamily,
                            color = if (capRatio > 1f) expenseColor() else MaterialTheme.colorScheme.onSurface
                        )

                        Spacer(Modifier.height(4.dp))

                        Text(
                            text = if (remainingCapMinor >= 0) {
                                "${formatMoney(remainingCapMinor, settings.currencySymbol)} left · ${formatMoney(dailySafeMinor, settings.currencySymbol)}/day safe pace ($daysLeftInMonth d left)"
                            } else {
                                "Over cap by ${formatMoney(-remainingCapMinor, settings.currencySymbol)}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (remainingCapMinor < 0) expenseColor() else MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(Modifier.height(14.dp))
                        AnimatedCapProgressBar(ratio = capRatio)
                        Spacer(Modifier.height(16.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SummaryPill(
                                label = "Income",
                                value = formatMoney(totalIncomeMinor, settings.currencySymbol, showPlus = true),
                                accent = incomeColor(),
                                modifier = Modifier.weight(1f)
                            )
                            SummaryPill(
                                label = "Net Flow",
                                value = formatMoney(netMinor, settings.currencySymbol, showPlus = netMinor > 0),
                                accent = if (netMinor >= 0) incomeColor() else expenseColor(),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Compact Top Category Breakdown
            if (topCategories.isNotEmpty() && totalSpentMinor > 0L) {
                item {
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
                                text = "Top Spending Categories",
                                style = MaterialTheme.typography.titleSmall
                            )
                            topCategories.forEach { (catId, amt) ->
                                val cat = categoryMap[catId]
                                val pct = (amt.toFloat() / totalSpentMinor.toFloat()).coerceIn(0f, 1f)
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
                                            text = "${formatMoney(amt, settings.currencySymbol)} (${(pct * 100).toInt()}%)",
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

            // Category Filter Strip
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = selectedCategoryFilter == null,
                            onClick = { viewModel.setCategoryFilter(null) },
                            label = { Text("All (${monthTransactions.size})") }
                        )
                    }
                    if (reviewCount > 0) {
                        item {
                            FilterChip(
                                selected = selectedCategoryFilter == "__REVIEW__",
                                onClick = { viewModel.setCategoryFilter("__REVIEW__") },
                                label = { Text("Needs Review ($reviewCount)") }
                            )
                        }
                    }
                    items(categories, key = { it.id }) { cat ->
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

            // Empty State or Day-Grouped Transactions
            if (filteredTransactions.isEmpty()) {
                item {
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
                                text = "No transactions for $monthLabel",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Add an entry manually, import a CSV/PDF bank statement with AI clarification, or enable automatic Bank Notification & SMS capture.",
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
                                    Text("Manual Entry")
                                }
                                FilledTonalButton(
                                    onClick = onNavigateToImport,
                                    modifier = Modifier.testTag("empty_import_btn")
                                ) {
                                    Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Import / Sync")
                                }
                            }
                        }
                    }
                }
            } else {
                groupedByDay.forEach { (dayHeader, dayList) ->
                    item(key = "header_$dayHeader") {
                        val dayNet = dayList.sumOf { if (it.type == TxType.INCOME) it.amountMinor else -it.amountMinor }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp, bottom = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = dayHeader,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = formatMoney(dayNet, settings.currencySymbol, showPlus = dayNet > 0),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = MonoFontFamily,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    items(dayList, key = { it.id }) { tx ->
                        val cat = categoryMap[tx.categoryId]
                        TransactionRowCard(
                            tx = tx,
                            category = cat,
                            currency = settings.currencySymbol,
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
            categories = categories,
            currency = settings.currencySymbol,
            onDismiss = { showEntrySheet = false },
            onSave = { amount, type, merchant, catId, note, ts ->
                viewModel.saveTransaction(
                    existingId = editingTx?.id,
                    amountMajor = amount,
                    type = type,
                    merchant = merchant,
                    categoryId = catId,
                    note = note,
                    timestampMillis = ts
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
            currency = settings.currencySymbol,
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
                text = if (isIncome) formatMoney(tx.amountMinor, currency, showPlus = true) else "-${formatMoney(tx.amountMinor, currency)}",
                style = MaterialTheme.typography.titleMedium,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                color = if (isIncome) incomeColor() else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TransactionEditorSheet(
    existing: TransactionEntity?,
    categories: List<CategoryEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onSave: (Double, String, String, String, String, Long) -> Unit,
    onDelete: (Long) -> Unit,
    onRequestNewCategory: () -> Unit
) {
    var txType by remember { mutableStateOf(existing?.type ?: TxType.EXPENSE) }
    var amountText by remember {
        mutableStateOf(
            if (existing != null) String.format(Locale.US, "%.2f", existing.amountMinor / 100.0) else ""
        )
    }
    var merchant by remember { mutableStateOf(existing?.merchant ?: "") }
    var note by remember { mutableStateOf(existing?.note ?: "") }
    var selectedCatId by remember {
        mutableStateOf(existing?.categoryId ?: if (txType == TxType.INCOME) "salary" else "food")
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
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                    modifier = Modifier.testTag("type_expense_btn")
                ) { Text("Expense") }
                SegmentedButton(
                    selected = txType == TxType.INCOME,
                    onClick = {
                        txType = TxType.INCOME
                        if (categories.none { it.id == selectedCatId && it.type == TxType.INCOME }) {
                            selectedCatId = "salary"
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                    modifier = Modifier.testTag("type_income_btn")
                ) { Text("Income") }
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
                            existing?.timestampMillis ?: System.currentTimeMillis()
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
            Spacer(Modifier.height(20.dp))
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = type == TxType.EXPENSE, onClick = { type = TxType.EXPENSE }, label = { Text("Expense") })
                    FilterChip(selected = type == TxType.INCOME, onClick = { type = TxType.INCOME }, label = { Text("Income") })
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
