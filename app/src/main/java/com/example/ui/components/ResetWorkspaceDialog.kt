package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

data class WorkspaceResetCounts(
    val transactions: Int,
    val alertLogs: Int,
    val subscriptions: Int,
    val merchantRules: Int,
    val memories: Int,
    val ignoreRules: Int,
    val customCategories: Int,
    val chatMessages: Int
)

@Composable
fun ResetWorkspaceDialog(
    counts: WorkspaceResetCounts,
    onDismiss: () -> Unit,
    onConfirm: (
        clearTransactions: Boolean,
        clearAlertLogs: Boolean,
        clearMerchantRules: Boolean,
        clearMemories: Boolean,
        clearIgnoreRules: Boolean,
        clearSubscriptions: Boolean,
        clearCustomCategories: Boolean,
        clearChatHistory: Boolean
    ) -> Unit
) {
    var clearTransactions by remember { mutableStateOf(true) }
    var clearAlertLogs by remember { mutableStateOf(true) }
    var clearSubscriptions by remember { mutableStateOf(false) }
    var clearMerchantRules by remember { mutableStateOf(false) }
    var clearMemories by remember { mutableStateOf(false) }
    var clearIgnoreRules by remember { mutableStateOf(false) }
    var clearCustomCategories by remember { mutableStateOf(false) }
    var clearChatHistory by remember { mutableStateOf(false) }

    val isLedgerOnlyPreset = clearTransactions && clearAlertLogs &&
        !clearSubscriptions && !clearMerchantRules && !clearMemories &&
        !clearIgnoreRules && !clearCustomCategories && !clearChatHistory

    val isFullFreshPreset = clearTransactions && clearAlertLogs &&
        clearSubscriptions && clearMerchantRules && clearMemories &&
        clearIgnoreRules && clearCustomCategories && clearChatHistory

    val anySelected = clearTransactions || clearAlertLogs || clearSubscriptions ||
        clearMerchantRules || clearMemories || clearIgnoreRules ||
        clearCustomCategories || clearChatHistory

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Filled.DeleteSweep,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(28.dp)
            )
        },
        title = {
            Text(
                text = "Reset & Start Fresh",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Choose what to clear before re-uploading statements or starting clean:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = isLedgerOnlyPreset,
                        onClick = {
                            clearTransactions = true
                            clearAlertLogs = true
                            clearSubscriptions = false
                            clearMerchantRules = false
                            clearMemories = false
                            clearIgnoreRules = false
                            clearCustomCategories = false
                            clearChatHistory = false
                        },
                        label = { Text("Ledger & Logs") },
                        modifier = Modifier.testTag("reset_preset_ledger_logs")
                    )
                    FilterChip(
                        selected = isFullFreshPreset,
                        onClick = {
                            clearTransactions = true
                            clearAlertLogs = true
                            clearSubscriptions = true
                            clearMerchantRules = true
                            clearMemories = true
                            clearIgnoreRules = true
                            clearCustomCategories = true
                            clearChatHistory = true
                        },
                        label = { Text("Full Fresh Start") },
                        modifier = Modifier.testTag("reset_preset_full")
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    ResetOptionRow(
                        title = "Transactions (${counts.transactions})",
                        subtitle = "All spending, income & transfers",
                        checked = clearTransactions,
                        onCheckedChange = { clearTransactions = it },
                        testTag = "reset_opt_transactions"
                    )
                    ResetOptionRow(
                        title = "Bank Alert Logs (${counts.alertLogs})",
                        subtitle = "Captured SMS & notification logs",
                        checked = clearAlertLogs,
                        onCheckedChange = { clearAlertLogs = it },
                        testTag = "reset_opt_alerts"
                    )
                    ResetOptionRow(
                        title = "Subscriptions & Trials (${counts.subscriptions})",
                        subtitle = null,
                        checked = clearSubscriptions,
                        onCheckedChange = { clearSubscriptions = it },
                        testTag = "reset_opt_subs"
                    )
                    ResetOptionRow(
                        title = "Merchant Rules (${counts.merchantRules})",
                        subtitle = null,
                        checked = clearMerchantRules,
                        onCheckedChange = { clearMerchantRules = it },
                        testTag = "reset_opt_rules"
                    )
                    ResetOptionRow(
                        title = "Classification Memories (${counts.memories})",
                        subtitle = null,
                        checked = clearMemories,
                        onCheckedChange = { clearMemories = it },
                        testTag = "reset_opt_memories"
                    )
                    ResetOptionRow(
                        title = "Blocked Spam Rules (${counts.ignoreRules})",
                        subtitle = null,
                        checked = clearIgnoreRules,
                        onCheckedChange = { clearIgnoreRules = it },
                        testTag = "reset_opt_ignore"
                    )
                    ResetOptionRow(
                        title = "Custom Categories (${counts.customCategories})",
                        subtitle = null,
                        checked = clearCustomCategories,
                        onCheckedChange = { clearCustomCategories = it },
                        testTag = "reset_opt_categories"
                    )
                    ResetOptionRow(
                        title = "Agent Chat History (${counts.chatMessages})",
                        subtitle = null,
                        checked = clearChatHistory,
                        onCheckedChange = { clearChatHistory = it },
                        testTag = "reset_opt_chat"
                    )
                }

                Spacer(Modifier.height(2.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Your AI keys, downloaded on-device models, and 16-digit backup account stay untouched.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm(
                        clearTransactions,
                        clearAlertLogs,
                        clearMerchantRules,
                        clearMemories,
                        clearIgnoreRules,
                        clearSubscriptions,
                        clearCustomCategories,
                        clearChatHistory
                    )
                },
                enabled = anySelected,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.testTag("confirm_reset_workspace_btn")
            ) {
                Text("Delete Selected")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun ResetOptionRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp, horizontal = 2.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
