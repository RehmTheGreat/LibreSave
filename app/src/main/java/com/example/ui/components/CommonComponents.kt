package com.example.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Handshake
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.LocalAtm
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Savings
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.VolunteerActivism
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ai.LocalEngineState
import com.example.data.model.LocalModelEntity
import com.example.data.model.ModelDownloadStatus
import com.example.data.prefs.AiProviderType
import com.example.data.prefs.AppSettings
import com.example.ui.theme.ExpenseCoralDark
import com.example.ui.theme.ExpenseCoralLight
import com.example.ui.theme.IncomeEmeraldDark
import com.example.ui.theme.IncomeEmeraldLight
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.WarningAmberDark
import java.util.Locale

fun categoryIcon(iconKey: String): ImageVector = when (iconKey) {
    "restaurant" -> Icons.Filled.Restaurant
    "shopping_cart" -> Icons.Filled.ShoppingCart
    "directions_car" -> Icons.Filled.DirectionsCar
    "receipt_long" -> Icons.Filled.ReceiptLong
    "home" -> Icons.Filled.Home
    "shopping_bag" -> Icons.Filled.ShoppingBag
    "medical_services" -> Icons.Filled.MedicalServices
    "subscriptions" -> Icons.Filled.Subscriptions
    "movie" -> Icons.Filled.Movie
    "school" -> Icons.Filled.School
    "spa" -> Icons.Filled.Spa
    "volunteer_activism" -> Icons.Filled.VolunteerActivism
    "swap_horiz" -> Icons.Filled.SwapHoriz
    "sync_alt" -> Icons.Filled.SyncAlt
    "account_balance_wallet" -> Icons.Filled.AccountBalanceWallet
    "credit_card" -> Icons.Filled.CreditCard
    "savings" -> Icons.Filled.Savings
    "handshake" -> Icons.Filled.Handshake
    "local_atm" -> Icons.Filled.LocalAtm
    "payments" -> Icons.Filled.Payments
    "work" -> Icons.Filled.Work
    "replay" -> Icons.Filled.Replay
    "category" -> Icons.Filled.Category
    else -> Icons.Filled.Label
}

fun formatMoney(minor: Long, currency: String, showPlus: Boolean = false): String {
    val negative = minor < 0
    val absMajor = kotlin.math.abs(minor) / 100.0
    val formatted = String.format(Locale.US, "%,.2f", absMajor)
    return when {
        negative -> "-$currency$formatted"
        showPlus -> "+$currency$formatted"
        else -> "$currency$formatted"
    }
}

@Composable
fun incomeColor(): Color {
    val isDark = MaterialTheme.colorScheme.background.red < 0.5f
    return if (isDark) IncomeEmeraldDark else IncomeEmeraldLight
}

@Composable
fun expenseColor(): Color {
    val isDark = MaterialTheme.colorScheme.background.red < 0.5f
    return if (isDark) ExpenseCoralDark else ExpenseCoralLight
}

@Composable
fun AnimatedCapProgressBar(
    ratio: Float,
    modifier: Modifier = Modifier
) {
    val animatedRatio by animateFloatAsState(
        targetValue = ratio.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "cap_progress"
    )
    val barColor = when {
        ratio >= 1.0f -> expenseColor()
        ratio >= 0.8f -> WarningAmberDark
        else -> MaterialTheme.colorScheme.primary
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(animatedRatio)
                .height(10.dp)
                .clip(CircleShape)
                .background(barColor)
        )
    }
}

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            content()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerBottomSheet(
    settings: AppSettings,
    localModels: List<LocalModelEntity>,
    engineState: LocalEngineState,
    fetchingModelsFor: AiProviderType? = null,
    onRefreshChatGptModels: () -> Unit = {},
    onSelectModel: (AiProviderType, String?, String?) -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val downloadedLocal = localModels.filter {
        it.status == ModelDownloadStatus.READY && it.localFilePath.isNotBlank()
    }
    val hasChatGpt = settings.chatGptAccessToken.isNotBlank()
    val hasGemini = settings.geminiApiKey.isNotBlank()
    val hasGroq = settings.groqApiKey.isNotBlank()
    val hasCustom = settings.customBaseUrl.isNotBlank() && settings.customModelId.isNotBlank()
    val hasAnyReady = downloadedLocal.isNotEmpty() || hasChatGpt || hasGemini || hasGroq || hasCustom

    val liveChatGptModels = settings.cachedChatGptModels

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Text(
                text = "Select Model",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(Modifier.height(14.dp))

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (!hasAnyReady) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "No models configured yet. Sign in with ChatGPT, add an API key, or download an on-device model in Settings.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                }

                // Downloaded On-Device Models
                if (downloadedLocal.isNotEmpty()) {
                    item {
                        Text(
                            text = "ON-DEVICE",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp, bottom = 2.dp)
                        )
                    }
                    items(downloadedLocal, key = { it.id }) { model ->
                        val selected = settings.activeProvider == AiProviderType.LOCAL_GGUF &&
                            settings.activeLocalModelId == model.id
                        val isLoaded = (engineState as? LocalEngineState.Loaded)?.modelId == model.id
                        val badge = if (isLoaded) "LIVE" else "STANDBY"
                        ModelOptionRow(
                            title = "${model.displayName} (${model.variantTag})",
                            subtitle = "On-device · Auto-unloads when idle",
                            badgeText = badge,
                            selected = selected,
                            isLocal = true,
                            testTag = "picker_local_${model.id}",
                            onClick = {
                                onSelectModel(AiProviderType.LOCAL_GGUF, model.id, null)
                                onDismiss()
                            }
                        )
                    }
                }

                // Live-Fetched ChatGPT Models (zero hardcoded IDs)
                if (hasChatGpt) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp, bottom = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "CHATGPT (${settings.chatGptAccountLabel.ifBlank { "CONNECTED" }})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (fetchingModelsFor == AiProviderType.CHATGPT_OAUTH) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                IconButton(
                                    onClick = onRefreshChatGptModels,
                                    modifier = Modifier.size(28.dp).testTag("picker_refresh_chatgpt_btn")
                                ) {
                                    Icon(
                                        Icons.Filled.Refresh,
                                        contentDescription = "Refresh ChatGPT models",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (liveChatGptModels.isEmpty()) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { onRefreshChatGptModels() }
                            ) {
                                Text(
                                    text = if (fetchingModelsFor == AiProviderType.CHATGPT_OAUTH) {
                                        "Fetching live models from your ChatGPT account..."
                                    } else {
                                        "Tap to fetch available models for your ChatGPT account."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        }
                    } else {
                        items(liveChatGptModels, key = { "chatgpt_${it.id}" }) { option ->
                            val selected = settings.activeProvider == AiProviderType.CHATGPT_OAUTH &&
                                settings.chatGptModelId == option.id
                            ModelOptionRow(
                                title = option.displayName.ifBlank { option.id },
                                subtitle = option.description.ifBlank { option.id },
                                badgeText = "LIVE",
                                selected = selected,
                                isLocal = false,
                                testTag = "picker_chatgpt_${option.id}",
                                onClick = {
                                    onSelectModel(AiProviderType.CHATGPT_OAUTH, null, option.id)
                                    onDismiss()
                                }
                            )
                        }
                    }
                }

                // Cloud BYOK Providers
                if (hasGemini || hasGroq || hasCustom) {
                    item {
                        Text(
                            text = "CLOUD API",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                        )
                    }
                }

                if (hasGemini) {
                    item {
                        ModelOptionRow(
                            title = "Gemini · ${settings.geminiModelId.ifBlank { "Auto" }}",
                            subtitle = "API Key",
                            badgeText = "READY",
                            selected = settings.activeProvider == AiProviderType.GEMINI_BYOK,
                            isLocal = false,
                            testTag = "picker_gemini",
                            onClick = {
                                onSelectModel(AiProviderType.GEMINI_BYOK, null, null)
                                onDismiss()
                            }
                        )
                    }
                }
                if (hasGroq) {
                    item {
                        ModelOptionRow(
                            title = "Groq · ${settings.groqModelId.ifBlank { "Auto" }}",
                            subtitle = "API Key",
                            badgeText = "READY",
                            selected = settings.activeProvider == AiProviderType.GROQ_BYOK,
                            isLocal = false,
                            testTag = "picker_groq",
                            onClick = {
                                onSelectModel(AiProviderType.GROQ_BYOK, null, null)
                                onDismiss()
                            }
                        )
                    }
                }
                if (hasCustom) {
                    item {
                        ModelOptionRow(
                            title = "${settings.customProviderName} · ${settings.customModelId}",
                            subtitle = settings.customBaseUrl,
                            badgeText = "READY",
                            selected = settings.activeProvider == AiProviderType.CUSTOM_OPENAI,
                            isLocal = false,
                            testTag = "picker_custom",
                            onClick = {
                                onSelectModel(AiProviderType.CUSTOM_OPENAI, null, null)
                                onDismiss()
                            }
                        )
                    }
                }

                item {
                    Spacer(Modifier.height(6.dp))
                    FilledTonalButton(
                        onClick = {
                            onDismiss()
                            onOpenSettings()
                        },
                        modifier = Modifier.fillMaxWidth().testTag("picker_manage_settings_btn")
                    ) {
                        Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Configure Providers & Downloads")
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ModelOptionRow(
    title: String,
    subtitle: String,
    badgeText: String,
    selected: Boolean,
    isLocal: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .testTag(testTag)
            .clickable(onClick = onClick),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceContainerHighest
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isLocal) Icons.Filled.Memory else Icons.Filled.AutoAwesome,
                    contentDescription = if (isLocal) "On-device model" else "Cloud model",
                    tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary
                )
            } else {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    color = incomeColor()
                )
            }
        }
    }
}
