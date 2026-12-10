package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.SubscriptionCycle
import com.example.data.model.SubscriptionEntity
import com.example.data.model.SubscriptionStatus
import com.example.data.repository.DetectedSubscriptionCandidate
import com.example.ui.components.SectionCard
import com.example.ui.components.TactileButton
import com.example.ui.components.TactileTonalButton
import com.example.ui.components.TactileTooltip
import com.example.ui.components.expenseColor
import com.example.ui.components.formatMoney
import com.example.ui.components.incomeColor
import com.example.ui.components.rememberShakeController
import com.example.ui.components.rubberBandOverscroll
import com.example.ui.components.shakeOnError
import com.example.ui.components.tactileEntrance
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.WarningAmberDark
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun LazyListScope.subscriptionsTabItems(
    subscriptions: List<SubscriptionEntity>,
    detectedCandidates: List<DetectedSubscriptionCandidate>,
    currency: String,
    onAddSubscription: () -> Unit,
    onEditSubscription: (SubscriptionEntity) -> Unit,
    onTogglePause: (SubscriptionEntity) -> Unit,
    onCancelSubscription: (SubscriptionEntity) -> Unit,
    onTrackCandidate: (DetectedSubscriptionCandidate) -> Unit,
    onDismissCandidate: (DetectedSubscriptionCandidate) -> Unit
) {
    val now = System.currentTimeMillis()
    val activeSubs = subscriptions.filter { it.status == SubscriptionStatus.ACTIVE }
    val activeTrials = activeSubs.filter { it.isFreeTrial }.sortedBy { it.effectiveTargetMillis() }
    val activePaid = activeSubs.filterNot { it.isFreeTrial }.sortedBy { it.effectiveTargetMillis() }
    val pausedOrCancelled = subscriptions.filter { it.status != SubscriptionStatus.ACTIVE }
    val monthlyBurnMinor = activePaid.sumOf { it.normalizedMonthlyMinor() }

    // Monthly Normalized Burn Hero Card
    item(key = "subs_hero", contentType = "subs_hero") {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .tactileEntrance(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Filled.Subscriptions,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "MONTHLY RECURRING BURN",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = "${activePaid.size} active · ${activeTrials.size} trial${if (activeTrials.size == 1) "" else "s"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "${formatMoney(monthlyBurnMinor, currency)}/mo",
                    style = MaterialTheme.typography.displayMedium,
                    fontFamily = MonoFontFamily,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Normalized monthly total across active recurring plans. Free trials alert before auto-renewal.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    // Active Free Trials Section
    if (activeTrials.isNotEmpty()) {
        item(key = "trials_header") {
            Text(
                text = "Free Trials Ending Soon",
                style = MaterialTheme.typography.titleSmall,
                color = WarningAmberDark,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        items(activeTrials, key = { "trial_${it.id}" }) { sub ->
            SubscriptionCard(
                sub = sub,
                nowMillis = now,
                currency = currency,
                onClick = { onEditSubscription(sub) },
                onTogglePause = { onTogglePause(sub) },
                onCancel = { onCancelSubscription(sub) }
            )
        }
    }

    // Auto-Detected Recurring Suggestions
    if (detectedCandidates.isNotEmpty()) {
        item(key = "detected_header") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 4.dp)
            ) {
                Icon(
                    Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Detected Recurring Charges (${detectedCandidates.size})",
                    style = MaterialTheme.typography.titleSmall
                )
            }
        }
        items(detectedCandidates, key = { "cand_${it.patternKey}" }) { cand ->
            DetectedSubscriptionCard(
                candidate = cand,
                currency = currency,
                onTrack = { onTrackCandidate(cand) },
                onDismiss = { onDismissCandidate(cand) }
            )
        }
    }

    // Active Paid Subscriptions
    if (activePaid.isNotEmpty()) {
        item(key = "active_subs_header") {
            Text(
                text = "Active Subscriptions (${activePaid.size})",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        items(activePaid, key = { "sub_${it.id}" }) { sub ->
            SubscriptionCard(
                sub = sub,
                nowMillis = now,
                currency = currency,
                onClick = { onEditSubscription(sub) },
                onTogglePause = { onTogglePause(sub) },
                onCancel = { onCancelSubscription(sub) }
            )
        }
    }

    // Paused / Cancelled Subscriptions
    if (pausedOrCancelled.isNotEmpty()) {
        item(key = "inactive_subs_header") {
            Text(
                text = "Paused & Cancelled (${pausedOrCancelled.size})",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        items(pausedOrCancelled, key = { "inactive_${it.id}" }) { sub ->
            SubscriptionCard(
                sub = sub,
                nowMillis = now,
                currency = currency,
                onClick = { onEditSubscription(sub) },
                onTogglePause = { onTogglePause(sub) },
                onCancel = { onCancelSubscription(sub) }
            )
        }
    }

    // Empty state
    if (subscriptions.isEmpty() && detectedCandidates.isEmpty()) {
        item(key = "subs_empty") {
            SectionCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("No subscriptions tracked yet", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Add a recurring plan or free trial and LibreSave will remind you in advance before it charges.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TactileButton(
                        onClick = onAddSubscription,
                        modifier = Modifier.testTag("empty_add_sub_btn")
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Track Subscription / Trial")
                    }
                }
            }
        }
    }
}

@Composable
private fun SubscriptionCard(
    sub: SubscriptionEntity,
    nowMillis: Long,
    currency: String,
    onClick: () -> Unit,
    onTogglePause: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val days = sub.daysUntilTarget(nowMillis)
    val isActive = sub.status == SubscriptionStatus.ACTIVE
    val isUrgent = isActive && days <= 3
    val dateFmt = remember { SimpleDateFormat("MMM dd, yyyy", Locale.US) }
    val targetDateStr = remember(sub.effectiveTargetMillis()) {
        dateFmt.format(Date(sub.effectiveTargetMillis()))
    }
    val countdownLabel = when {
        sub.status == SubscriptionStatus.CANCELLED -> "Cancelled"
        sub.status == SubscriptionStatus.PAUSED -> "Paused"
        days < 0 -> "${-days}d overdue"
        days == 0 -> "Due today"
        days == 1 -> "Tomorrow"
        else -> "In ${days}d"
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .testTag("sub_row_${sub.id}")
            .clickable(onClick = onClick),
        color = if (sub.isFreeTrial && isUrgent) {
            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            if (isUrgent) WarningAmberDark.copy(alpha = 0.2f)
                            else MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (sub.isFreeTrial) Icons.Filled.NotificationsActive else Icons.Filled.Subscriptions,
                        contentDescription = sub.name,
                        tint = if (isUrgent) WarningAmberDark else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = sub.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (sub.isFreeTrial) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = WarningAmberDark.copy(alpha = 0.2f)
                            ) {
                                Text(
                                    text = "TRIAL",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = WarningAmberDark,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = "${SubscriptionCycle.label(sub.billingCycle, sub.customCycleDays)} · ${if (sub.isFreeTrial) "Ends" else "Next"} $targetDateStr",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = formatMoney(sub.amountMinor, currency),
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold
                    )
                    TactileTooltip(
                        text = "Alert fires ${sub.remindDaysBefore} day(s) before $targetDateStr"
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = when {
                                sub.status == SubscriptionStatus.CANCELLED -> MaterialTheme.colorScheme.surfaceContainerHighest
                                isUrgent -> expenseColor().copy(alpha = 0.16f)
                                else -> incomeColor().copy(alpha = 0.14f)
                            }
                        ) {
                            Text(
                                text = countdownLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = when {
                                    sub.status == SubscriptionStatus.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
                                    isUrgent -> expenseColor()
                                    else -> incomeColor()
                                },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            if (isActive || sub.cancelUrl.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (sub.cancelUrl.isNotBlank()) {
                        OutlinedButton(
                            onClick = {
                                val url = sub.cancelUrl.let {
                                    if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it"
                                }
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                }
                            },
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Cancel Page", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (isActive) {
                        TextButton(
                            onClick = onCancel,
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(Icons.Filled.Cancel, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Mark Cancelled", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    if (sub.status != SubscriptionStatus.CANCELLED) {
                        IconButton(
                            onClick = onTogglePause,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = if (isActive) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (isActive) "Pause subscription" else "Resume subscription",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetectedSubscriptionCard(
    candidate: DetectedSubscriptionCandidate,
    currency: String,
    onTrack: () -> Unit,
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(candidate.displayName, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "${formatMoney(candidate.estimatedAmountMinor, currency)} · ${SubscriptionCycle.label(candidate.billingCycle)} (${candidate.reason})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            TactileTonalButton(
                onClick = onTrack,
                modifier = Modifier.testTag("track_sub_${candidate.patternKey}")
            ) {
                Text("Track")
            }
            TextButton(onClick = onDismiss) {
                Text("Ignore")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionEditorSheet(
    existing: SubscriptionEntity?,
    currency: String,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        amountMinor: Long,
        cycle: String,
        customDays: Int,
        isFreeTrial: Boolean,
        trialEndMillis: Long?,
        nextBillingMillis: Long,
        remindDaysBefore: Int,
        cancelUrl: String,
        notes: String
    ) -> Unit,
    onCancelSubscription: (SubscriptionEntity) -> Unit,
    onDelete: (Long) -> Unit
) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var amountText by remember {
        mutableStateOf(
            if (existing != null && existing.amountMinor > 0L) {
                com.example.data.MoneyMath.formatMinorDecimal(existing.amountMinor)
            } else ""
        )
    }
    var billingCycle by remember { mutableStateOf(existing?.billingCycle ?: SubscriptionCycle.MONTHLY) }
    var customDaysText by remember { mutableStateOf((existing?.customCycleDays ?: 30).toString()) }
    var isFreeTrial by remember { mutableStateOf(existing?.isFreeTrial ?: false) }
    var targetDateMillis by remember {
        mutableLongStateOf(
            existing?.effectiveTargetMillis()
                ?: (System.currentTimeMillis() + 7L * SubscriptionEntity.DAY_MS)
        )
    }
    var remindDaysBefore by remember { mutableIntStateOf(existing?.remindDaysBefore ?: 2) }
    var cancelUrl by remember { mutableStateOf(existing?.cancelUrl ?: "") }
    var notes by remember { mutableStateOf(existing?.notes ?: "") }
    var showDatePicker by remember { mutableStateOf(false) }
    var nameError by remember { mutableStateOf(false) }

    val shakeController = rememberShakeController()
    val dateFmt = remember { SimpleDateFormat("EEE, MMM dd, yyyy", Locale.US) }

    val cycles = remember {
        listOf(
            SubscriptionCycle.WEEKLY to "Weekly",
            SubscriptionCycle.MONTHLY to "Monthly",
            SubscriptionCycle.QUARTERLY to "Quarterly",
            SubscriptionCycle.YEARLY to "Yearly",
            SubscriptionCycle.CUSTOM_DAYS to "Custom"
        )
    }
    val remindOptions = remember { listOf(1, 2, 3, 7) }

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
                    text = if (existing == null) "Track Subscription / Trial" else "Edit Subscription",
                    style = MaterialTheme.typography.titleLarge
                )
                if (existing != null) {
                    IconButton(
                        onClick = { onDelete(existing.id) },
                        modifier = Modifier.testTag("delete_sub_btn")
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete subscription", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }

            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    nameError = false
                },
                label = { Text("Service Name (e.g. Netflix, Spotify, ChatGPT)") },
                isError = nameError,
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .shakeOnError(shakeController)
                    .testTag("sub_name_input")
            )

            OutlinedTextField(
                value = amountText,
                onValueChange = { input ->
                    if (input.matches(Regex("^\\d*\\.?\\d{0,2}$"))) amountText = input
                },
                label = { Text("Renewal Price ($currency)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sub_amount_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Free Trial", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Highlight countdown & alert before first charge",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = isFreeTrial,
                    onCheckedChange = { isFreeTrial = it },
                    modifier = Modifier.testTag("sub_trial_switch")
                )
            }

            // Target Date Picker Row
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { showDatePicker = true }
                    .testTag("sub_date_picker_row")
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.CalendarMonth, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                text = if (isFreeTrial) "Trial End Date" else "Next Billing Date",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = dateFmt.format(Date(targetDateMillis)),
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                    }
                    Text("Change", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }

            Text("Billing Cycle", style = MaterialTheme.typography.labelLarge)
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.rubberBandOverscroll()
            ) {
                items(cycles) { (id, label) ->
                    FilterChip(
                        selected = billingCycle == id,
                        onClick = { billingCycle = id },
                        label = { Text(label) }
                    )
                }
            }

            if (billingCycle == SubscriptionCycle.CUSTOM_DAYS) {
                OutlinedTextField(
                    value = customDaysText,
                    onValueChange = { if (it.all { ch -> ch.isDigit() } && it.length <= 3) customDaysText = it },
                    label = { Text("Repeat every N days") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Text("Cancel Reminder Lead Time", style = MaterialTheme.typography.labelLarge)
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.rubberBandOverscroll()
            ) {
                items(remindOptions) { days ->
                    FilterChip(
                        selected = remindDaysBefore == days,
                        onClick = { remindDaysBefore = days },
                        label = { Text("${days}d before") }
                    )
                }
            }

            OutlinedTextField(
                value = cancelUrl,
                onValueChange = { cancelUrl = it },
                label = { Text("Cancellation URL (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("Notes (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            TactileButton(
                onClick = {
                    if (name.isBlank()) {
                        nameError = true
                        shakeController.shake()
                        return@TactileButton
                    }
                    val parsedMinor = if (amountText.isBlank()) {
                        0L
                    } else {
                        com.example.data.MoneyMath.parseMajorToMinor(amountText, allowZero = true)
                    }
                    if (parsedMinor == null) {
                        shakeController.shake()
                        return@TactileButton
                    }
                    val customDays = customDaysText.toIntOrNull()?.coerceIn(1, 365) ?: 30
                    onSave(
                        name,
                        parsedMinor,
                        billingCycle,
                        customDays,
                        isFreeTrial,
                        if (isFreeTrial) targetDateMillis else null,
                        targetDateMillis,
                        remindDaysBefore,
                        cancelUrl,
                        notes
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("save_sub_btn")
            ) {
                Text(if (existing == null) "Save Subscription" else "Update Subscription")
            }

            if (existing != null && existing.status != SubscriptionStatus.CANCELLED) {
                OutlinedButton(
                    onClick = { onCancelSubscription(existing) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Mark Cancelled")
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    if (showDatePicker) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = com.example.data.MoneyMath.localMillisToUtcDatePickerMillis(targetDateMillis)
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        pickerState.selectedDateMillis?.let {
                            targetDateMillis = com.example.data.MoneyMath.utcDatePickerMillisToLocalNoon(it)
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
