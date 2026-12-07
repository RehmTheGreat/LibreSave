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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import com.example.data.model.LocalModelEntity
import com.example.data.model.LocalRuntimeType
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
    "swap_horiz" -> Icons.Filled.SwapHoriz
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
    onSelectProvider: (AiProviderType, String?) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Text(
                text = "Choose Active AI Model",
                style = MaterialTheme.typography.titleLarge
            )
            Text(
                text = "100% BYOK & On-Device — switch live between your configured cloud keys and downloaded local uncensored models.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                item {
                    ModelOptionRow(
                        title = "Gemini · ${settings.geminiModelId}",
                        subtitle = if (settings.geminiApiKey.isNotBlank()) "BYOK key configured" else "Add your Gemini API key in Settings",
                        ready = settings.geminiApiKey.isNotBlank(),
                        selected = settings.activeProvider == AiProviderType.GEMINI_BYOK,
                        isLocal = false,
                        testTag = "picker_gemini",
                        onClick = {
                            onSelectProvider(AiProviderType.GEMINI_BYOK, null)
                            onDismiss()
                        }
                    )
                }
                item {
                    ModelOptionRow(
                        title = "Groq · ${settings.groqModelId}",
                        subtitle = if (settings.groqApiKey.isNotBlank()) "BYOK key configured · Ultra-fast cloud" else "Add your Groq API key in Settings",
                        ready = settings.groqApiKey.isNotBlank(),
                        selected = settings.activeProvider == AiProviderType.GROQ_BYOK,
                        isLocal = false,
                        testTag = "picker_groq",
                        onClick = {
                            onSelectProvider(AiProviderType.GROQ_BYOK, null)
                            onDismiss()
                        }
                    )
                }
                item {
                    ModelOptionRow(
                        title = "ChatGPT · ${settings.chatGptModelId}",
                        subtitle = if (settings.chatGptAccessToken.isNotBlank()) "Signed in (${settings.chatGptAccountLabel.ifBlank { "Active" }})" else "Sign in with ChatGPT in Settings",
                        ready = settings.chatGptAccessToken.isNotBlank(),
                        selected = settings.activeProvider == AiProviderType.CHATGPT_OAUTH,
                        isLocal = false,
                        testTag = "picker_chatgpt",
                        onClick = {
                            onSelectProvider(AiProviderType.CHATGPT_OAUTH, null)
                            onDismiss()
                        }
                    )
                }
                item {
                    ModelOptionRow(
                        title = "${settings.customProviderName} · ${settings.customModelId}",
                        subtitle = if (settings.customBaseUrl.isNotBlank()) settings.customBaseUrl else "Configure Custom OpenAI provider in Settings",
                        ready = settings.customBaseUrl.isNotBlank() && settings.customModelId.isNotBlank(),
                        selected = settings.activeProvider == AiProviderType.CUSTOM_OPENAI,
                        isLocal = false,
                        testTag = "picker_custom",
                        onClick = {
                            onSelectProvider(AiProviderType.CUSTOM_OPENAI, null)
                            onDismiss()
                        }
                    )
                }
                items(localModels, key = { it.id }) { model ->
                    val isMp = model.runtimeType == LocalRuntimeType.MEDIAPIPE_TASK
                    val providerType = if (isMp) AiProviderType.LOCAL_MEDIAPIPE else AiProviderType.LOCAL_LLAMA_SERVER
                    val ready = if (isMp) model.status == ModelDownloadStatus.READY && model.localFilePath.isNotBlank() else true
                    val selected = settings.activeProvider == providerType && settings.activeLocalModelId == model.id
                    ModelOptionRow(
                        title = model.displayName,
                        subtitle = "${model.variantTag} · ${if (isMp) (if (ready) "Downloaded (.task)" else "Not downloaded yet") else "llama.cpp @ ${settings.localServerUrl}"}",
                        ready = ready,
                        selected = selected,
                        isLocal = true,
                        testTag = "picker_local_${model.id}",
                        onClick = {
                            onSelectProvider(providerType, model.id)
                            onDismiss()
                        }
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ModelOptionRow(
    title: String,
    subtitle: String,
    ready: Boolean,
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
                    .size(40.dp)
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
                    modifier = Modifier.size(20.dp)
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
                    text = if (ready) "READY" else "SETUP",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    color = if (ready) incomeColor() else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
