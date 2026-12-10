package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ai.FinancialAgentEngine
import com.example.ai.LocalEngineState
import com.example.data.model.ChatMessageEntity
import com.example.ui.components.MarkdownText
import com.example.ui.components.ModelPickerBottomSheet
import com.example.ui.components.TactileButton
import com.example.ui.components.TactileTooltip
import com.example.ui.components.incomeColor
import com.example.ui.components.pressScale
import com.example.ui.components.rubberBandOverscroll
import com.example.ui.components.tactileEntrance
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.EditRevertPreview
import com.example.ui.viewmodel.LibreSaveViewModel
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun AgentScreen(
    viewModel: LibreSaveViewModel,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val messages by viewModel.chatMessages.collectAsStateWithLifecycle()
    val agentState by viewModel.agentState.collectAsStateWithLifecycle()
    val localModels by viewModel.localModels.collectAsStateWithLifecycle()
    val engineState by viewModel.localEngineState.collectAsStateWithLifecycle()
    val fetchingModelsFor by viewModel.fetchingModelsFor.collectAsStateWithLifecycle()

    var inputText by remember { mutableStateOf("") }
    var showModelPicker by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    // Edit + Revert confirmation state
    var editingMessage by remember { mutableStateOf<ChatMessageEntity?>(null) }
    var editedDraftText by remember { mutableStateOf("") }
    var pendingRevertConfirm by remember { mutableStateOf<Triple<ChatMessageEntity, String, EditRevertPreview>?>(null) }

    val listState = rememberLazyListState()

    val quickPrompts = remember {
        listOf(
            "Clear all transactions and alert logs",
            "Classify my uncategorized transactions",
            "Am I on track for my monthly cap?",
            "Track a free trial or subscription",
            "Bulk-edit or delete transactions by filter"
        )
    }

    val activeBadge = remember(settings, localModels) {
        viewModel.activeModelBadge(settings, localModels)
    }

    val latestAssistantId = remember(messages) {
        messages.lastOrNull { it.role == "ASSISTANT" }?.id
    }

    val chatFontSizeSp = settings.agentFontSizeSp.coerceIn(14f, 22f)
    val chatTextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = chatFontSizeSp.sp,
        lineHeight = (chatFontSizeSp * 1.5f).sp
    )

    LaunchedEffect(messages.size, agentState.streamingBuffer.length) {
        val total = messages.size + if (agentState.isStreaming) 1 else 0
        if (total > 0) {
            listState.scrollToItem(total - 1)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
    ) {
        // Top Bar: Live Model Picker Pill + Actions
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val pillInteraction = remember { MutableInteractionSource() }
            TactileTooltip(
                text = "Tap to switch Cloud AI or On-Device GGUF model",
                onClick = { showModelPicker = true },
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier
                        .pressScale(pillInteraction)
                        .clip(CircleShape)
                        .testTag("agent_model_picker_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.AutoAwesome,
                            contentDescription = "Active AI model",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = activeBadge,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            Icons.Filled.KeyboardArrowDown,
                            contentDescription = "Switch model",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onNavigateToSettings,
                    modifier = Modifier.testTag("agent_open_settings_btn")
                ) {
                    Icon(Icons.Filled.Settings, contentDescription = "AI provider settings")
                }
                if (messages.isNotEmpty()) {
                    IconButton(
                        onClick = { showClearConfirm = true },
                        modifier = Modifier.testTag("clear_chat_btn")
                    ) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = "Clear chat")
                    }
                }
            }
        }

        // Chat Stream
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (messages.isEmpty() && !agentState.isStreaming) {
                item(key = "agent_welcome") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .tactileEntrance(),
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("Finance Agent", style = MaterialTheme.typography.titleLarge)
                            Text(
                                text = "Manage your ledger, bulk-edit or clear history, track subscriptions, and teach rules. Every applied action supports 1-tap Undo.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.rubberBandOverscroll()
                            ) {
                                items(quickPrompts) { prompt ->
                                    SuggestionChip(
                                        onClick = { viewModel.sendAgentPrompt(prompt) },
                                        label = { Text(prompt) }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            items(messages, key = { it.id }, contentType = { it.role }) { msg ->
                ChatBubbleItem(
                    message = msg,
                    textStyle = chatTextStyle,
                    showTimestamps = settings.showMessageTimestamps,
                    showTokenSpeed = settings.showTokenSpeed,
                    isLatestAssistant = msg.id == latestAssistantId && !agentState.isStreaming,
                    onCopy = {
                        copyTextToClipboard(context, msg.content)
                    },
                    onEdit = {
                        editingMessage = msg
                        editedDraftText = msg.content
                    },
                    onRegenerate = {
                        viewModel.regenerateLatestAssistantMessage()
                    },
                    onApplyAction = { viewModel.applyAgentAction(msg) },
                    onUndoAction = { viewModel.undoAgentAction(msg) },
                    onDismissAction = { viewModel.dismissAgentAction(msg) }
                )
            }

            if (agentState.isStreaming) {
                item(key = "streaming_bubble") {
                    val statusLabel = when (val st = engineState) {
                        is LocalEngineState.Loading -> "Loading ${st.modelName}..."
                        else -> activeBadge
                    }
                    val (streamDisplayText, hasActionBlock) = remember(agentState.streamingBuffer) {
                        FinancialAgentEngine.stripActionBlocksForDisplay(agentState.streamingBuffer)
                    }
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth(0.94f)
                            .testTag("streaming_bubble")
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = statusLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            if (streamDisplayText.isNotBlank()) {
                                Spacer(Modifier.height(6.dp))
                                SelectionContainer {
                                    MarkdownText(
                                        markdown = streamDisplayText,
                                        style = chatTextStyle,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                            if (hasActionBlock) {
                                Spacer(Modifier.height(8.dp))
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Bolt,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "Preparing action card...",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            agentState.errorMessage?.let { err ->
                item(key = "agent_error") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Spacer(Modifier.height(8.dp))
                            FilledTonalButton(onClick = onNavigateToSettings) {
                                Text("Open Settings")
                            }
                        }
                    }
                }
            }
        }

        // Bottom Input Composer — sits flush above keyboard with 0dp gap
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 2.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = { Text("Clarify a transfer, log, or ask...") },
                    maxLines = 4,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("agent_chat_input")
                )
                Spacer(Modifier.width(8.dp))
                if (agentState.isStreaming) {
                    FilledIconButton(
                        onClick = viewModel::stopAgentGeneration,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        ),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("agent_stop_btn")
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = "Stop generating")
                    }
                } else {
                    val sendInteraction = remember { MutableInteractionSource() }
                    FilledIconButton(
                        onClick = {
                            val prompt = inputText.trim()
                            if (prompt.isNotEmpty()) {
                                inputText = ""
                                viewModel.sendAgentPrompt(prompt)
                            }
                        },
                        enabled = inputText.isNotBlank(),
                        interactionSource = sendInteraction,
                        modifier = Modifier
                            .size(48.dp)
                            .pressScale(sendInteraction)
                            .testTag("agent_send_btn")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send message")
                    }
                }
            }
        }
    }

    if (showModelPicker) {
        ModelPickerBottomSheet(
            settings = settings,
            localModels = localModels,
            engineState = engineState,
            fetchingModelsFor = fetchingModelsFor,
            onRefreshChatGptModels = { viewModel.refreshChatGptModels() },
            onSelectModel = { provider, localId, chatGptModel ->
                viewModel.selectModelFromPicker(provider, localId, chatGptModel)
            },
            onOpenSettings = onNavigateToSettings,
            onDismiss = { showModelPicker = false }
        )
    }

    // Clear Chat Confirmation Dialog
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Clear conversation?") },
            text = {
                Text("This clears all chat messages in the Agent tab. Your transactions, rules, and subscriptions stay untouched.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirm = false
                        viewModel.clearChatHistory()
                    },
                    modifier = Modifier.testTag("confirm_clear_chat_btn")
                ) {
                    Text("Clear Chat")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") }
            }
        )
    }

    // Edit Prompt Dialog
    editingMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { editingMessage = null },
            title = { Text("Edit Prompt") },
            text = {
                OutlinedTextField(
                    value = editedDraftText,
                    onValueChange = { editedDraftText = it },
                    minLines = 2,
                    maxLines = 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_prompt_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cleaned = editedDraftText.trim()
                        if (cleaned.isNotEmpty()) {
                            val preview = viewModel.getEditRevertPreview(msg.id)
                            editingMessage = null
                            if (preview.removedMessagesCount == 0 && preview.appliedActionSummaries.isEmpty()) {
                                viewModel.editAndRerunPrompt(msg, cleaned, undoAppliedActions = false)
                            } else {
                                pendingRevertConfirm = Triple(msg, cleaned, preview)
                            }
                        }
                    },
                    enabled = editedDraftText.isNotBlank(),
                    modifier = Modifier.testTag("edit_prompt_next_btn")
                ) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingMessage = null }) { Text("Cancel") }
            }
        )
    }

    // Revert & Re-run Confirmation Dialog
    pendingRevertConfirm?.let { (msg, newPrompt, preview) ->
        var undoChanges by remember(msg.id) { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { pendingRevertConfirm = null },
            title = { Text("Revert & Re-run Prompt?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${preview.removedMessagesCount} subsequent message${if (preview.removedMessagesCount == 1) "" else "s"} after this prompt will be removed and replaced with a fresh reply.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (preview.appliedActionSummaries.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Applied changes after this message:",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                preview.appliedActionSummaries.forEach { summary ->
                                    Text(
                                        text = "• $summary",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { undoChanges = !undoChanges }
                        ) {
                            Checkbox(
                                checked = undoChanges,
                                onCheckedChange = { undoChanges = it }
                            )
                            Text(
                                text = "Also undo applied ledger & rule changes",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingRevertConfirm = null
                        viewModel.editAndRerunPrompt(
                            editedMessage = msg,
                            newPrompt = newPrompt,
                            undoAppliedActions = undoChanges && preview.appliedActionSummaries.isNotEmpty()
                        )
                    },
                    modifier = Modifier.testTag("confirm_revert_rerun_btn")
                ) {
                    Text("Revert & Re-run")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRevertConfirm = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ChatBubbleItem(
    message: ChatMessageEntity,
    textStyle: androidx.compose.ui.text.TextStyle,
    showTimestamps: Boolean,
    showTokenSpeed: Boolean,
    isLatestAssistant: Boolean,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onRegenerate: () -> Unit,
    onApplyAction: () -> Unit,
    onUndoAction: () -> Unit,
    onDismissAction: () -> Unit
) {
    val isUser = message.role == "USER"
    val formattedTime = remember(message.timestampMillis, showTimestamps) {
        if (showTimestamps) formatChatTimestamp(message.timestampMillis) else ""
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .tactileEntrance(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 18.dp
            ),
            color = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.widthIn(max = 356.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                if (!isUser && (message.modelLabel.isNotBlank() || showTimestamps || (showTokenSpeed && message.tokensPerSec != null))) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (message.modelLabel.isNotBlank()) {
                            Text(
                                text = message.modelLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                        if (showTokenSpeed && message.tokensPerSec != null) {
                            Text(
                                text = String.format(Locale.US, "%.1f tok/s", message.tokensPerSec),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = MonoFontFamily,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (showTimestamps && formattedTime.isNotBlank()) {
                            Text(
                                text = formattedTime,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }

                SelectionContainer {
                    if (isUser) {
                        Text(
                            text = message.content,
                            style = textStyle,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        MarkdownText(
                            markdown = message.content,
                            style = textStyle,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                if (isUser && showTimestamps && formattedTime.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = formattedTime,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.75f),
                        modifier = Modifier.align(Alignment.End)
                    )
                }
            }
        }

        // Subtle Bubble Action Row (Copy / Edit for User; Copy / Regenerate for Assistant)
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 2.dp, start = 4.dp, end = 4.dp)
        ) {
            IconButton(
                onClick = onCopy,
                modifier = Modifier
                    .size(34.dp)
                    .testTag("copy_msg_${message.id}")
            ) {
                Icon(
                    Icons.Filled.ContentCopy,
                    contentDescription = "Copy message",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp)
                )
            }
            if (isUser) {
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier
                        .size(34.dp)
                        .testTag("edit_msg_${message.id}")
                ) {
                    Icon(
                        Icons.Filled.Edit,
                        contentDescription = "Edit prompt",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                }
            } else if (isLatestAssistant) {
                IconButton(
                    onClick = onRegenerate,
                    modifier = Modifier
                        .size(34.dp)
                        .testTag("regen_msg_${message.id}")
                ) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = "Regenerate reply",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        if (!isUser && !message.proposedActionJson.isNullOrBlank()) {
            val actionSummary = remember(message.proposedActionJson) {
                runCatching { JSONObject(message.proposedActionJson).optString("summary", "Apply action") }
                    .getOrDefault("Apply action")
            }
            val isDestructive = remember(message.proposedActionJson) {
                FinancialAgentEngine.isDestructiveActionJson(message.proposedActionJson)
            }
            val showDestructiveStyle = isDestructive && !message.actionApplied && !message.actionDismissed
            val cardContainer = if (showDestructiveStyle) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            }
            val cardContent = if (showDestructiveStyle) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            }
            Spacer(Modifier.height(4.dp))
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = cardContainer),
                modifier = Modifier.widthIn(max = 356.dp)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (showDestructiveStyle) Icons.Filled.WarningAmber else Icons.Filled.Bolt,
                            contentDescription = null,
                            tint = cardContent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (showDestructiveStyle) "Destructive Action · 1-Tap Undo" else "Proposed Action",
                            style = MaterialTheme.typography.labelLarge,
                            color = cardContent
                        )
                    }
                    Text(
                        text = actionSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = cardContent
                    )
                    when {
                        message.actionApplied -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Applied",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = incomeColor()
                                )
                                if (!message.undoSnapshotJson.isNullOrBlank()) {
                                    TextButton(
                                        onClick = onUndoAction,
                                        modifier = Modifier.testTag("undo_agent_action_${message.id}")
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.Undo,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text("Undo")
                                    }
                                }
                            }
                        }
                        message.actionDismissed -> {
                            Text(
                                text = "Dismissed",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        else -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TactileButton(
                                    onClick = onApplyAction,
                                    colors = if (showDestructiveStyle) {
                                        ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.error,
                                            contentColor = MaterialTheme.colorScheme.onError
                                        )
                                    } else {
                                        ButtonDefaults.buttonColors()
                                    },
                                    modifier = Modifier.testTag("apply_agent_action_${message.id}")
                                ) {
                                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Apply")
                                }
                                OutlinedButton(onClick = onDismissAction) {
                                    Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Dismiss")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatChatTimestamp(millis: Long): String {
    val now = Calendar.getInstance()
    val target = Calendar.getInstance().apply { timeInMillis = millis }
    val isToday = now.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
        now.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR)
    val pattern = if (isToday) "HH:mm" else "MMM dd, HH:mm"
    return SimpleDateFormat(pattern, Locale.US).format(Date(millis))
}

private fun copyTextToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText("LibreSave", text))
    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
}
