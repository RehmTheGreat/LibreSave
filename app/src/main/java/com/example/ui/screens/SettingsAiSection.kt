package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Login
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.ai.ChatGptOAuthManager
import com.example.data.model.LocalModelEntity
import com.example.data.model.LocalRuntimeType
import com.example.data.model.ModelDownloadStatus
import com.example.data.prefs.AiProviderType
import com.example.data.prefs.AppSettings
import com.example.ui.components.SectionCard
import com.example.ui.components.incomeColor
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.LibreSaveViewModel

@Composable
fun SettingsAiSection(
    settings: AppSettings,
    localModels: List<LocalModelEntity>,
    viewModel: LibreSaveViewModel,
    onOpenModelPicker: () -> Unit
) {
    val context = LocalContext.current

    var geminiKey by remember(settings.geminiApiKey) { mutableStateOf(settings.geminiApiKey) }
    var geminiModel by remember(settings.geminiModelId) { mutableStateOf(settings.geminiModelId) }
    var groqKey by remember(settings.groqApiKey) { mutableStateOf(settings.groqApiKey) }
    var groqModel by remember(settings.groqModelId) { mutableStateOf(settings.groqModelId) }

    var chatGptClientId by remember(settings.chatGptClientId) { mutableStateOf(settings.chatGptClientId) }
    var chatGptModel by remember(settings.chatGptModelId) { mutableStateOf(settings.chatGptModelId) }
    var chatGptManualToken by remember(settings.chatGptAccessToken) { mutableStateOf(settings.chatGptAccessToken) }

    var customName by remember(settings.customProviderName) { mutableStateOf(settings.customProviderName) }
    var customBaseUrl by remember(settings.customBaseUrl) { mutableStateOf(settings.customBaseUrl) }
    var customApiKey by remember(settings.customApiKey) { mutableStateOf(settings.customApiKey) }
    var customModelId by remember(settings.customModelId) { mutableStateOf(settings.customModelId) }

    var localServerUrl by remember(settings.localServerUrl) { mutableStateOf(settings.localServerUrl) }
    var pendingFileTargetModel by remember { mutableStateOf<LocalModelEntity?>(null) }
    var downloadDialogModel by remember { mutableStateOf<LocalModelEntity?>(null) }
    var showAddLocalDialog by remember { mutableStateOf(false) }

    val modelFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = pendingFileTargetModel
        if (uri != null && target != null) {
            viewModel.importLocalModelFromUri(target, uri)
        }
        pendingFileTargetModel = null
    }

    // Active Model Picker Summary
    SectionCard {
        Text("AI Providers (100% BYOK & On-Device)", style = MaterialTheme.typography.titleMedium)
        Text(
            text = "All API keys and local model choices stay under your control and are included in your 16-digit server backup.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        FilledTonalButton(
            onClick = onOpenModelPicker,
            modifier = Modifier.fillMaxWidth().testTag("settings_open_model_picker")
        ) {
            Text("Active Model: ${viewModel.activeModelBadge(settings)}")
        }
    }

    Spacer(Modifier.height(12.dp))

    // 1. Gemini BYOK + Groq BYOK
    SectionCard {
        Text("Gemini API (BYOK)", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = geminiKey,
            onValueChange = { geminiKey = it },
            label = { Text("Your Gemini API Key") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("gemini_key_input")
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = geminiModel,
            onValueChange = { geminiModel = it },
            label = { Text("Gemini Model ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Text("Groq API (BYOK)", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = groqKey,
            onValueChange = { groqKey = it },
            label = { Text("Your Groq API Key") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("groq_key_input")
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = groqModel,
            onValueChange = { groqModel = it },
            label = { Text("Groq Model ID (e.g. qwen3.8-27b)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                viewModel.updateSettings {
                    it.copy(
                        geminiApiKey = geminiKey.trim(),
                        geminiModelId = geminiModel.trim().ifBlank { "gemini-3.5-flash-lite" },
                        groqApiKey = groqKey.trim(),
                        groqModelId = groqModel.trim().ifBlank { "qwen3.8-27b" }
                    )
                }
                Toast.makeText(context, "Saved Gemini & Groq credentials", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth().testTag("save_cloud_keys_btn")
        ) { Text("Save Gemini & Groq Keys") }
    }

    Spacer(Modifier.height(12.dp))

    // 2. Sign in with ChatGPT (OpenAI OAuth 2.0 PKCE)
    SectionCard {
        Text("Login with ChatGPT (OpenAI OAuth 2.0 PKCE)", style = MaterialTheme.typography.titleSmall)
        Text(
            text = "Uses official OpenAI OIDC PKCE flow (redirect URI: ${ChatGptOAuthManager.REDIRECT_URI}) or a direct Bearer token.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        if (settings.chatGptAccessToken.isNotBlank()) {
            Text(
                text = "Connected: ${settings.chatGptAccountLabel.ifBlank { "ChatGPT Account" }}",
                style = MaterialTheme.typography.labelLarge,
                color = incomeColor()
            )
            Spacer(Modifier.height(8.dp))
        }
        OutlinedTextField(
            value = chatGptClientId,
            onValueChange = { chatGptClientId = it },
            label = { Text("OpenAI OAuth Client ID (oaiapp_...)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("chatgpt_client_id_input")
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = chatGptModel,
            onValueChange = { chatGptModel = it },
            label = { Text("ChatGPT Model ID (e.g. gpt-4o-mini)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    viewModel.updateSettings { it.copy(chatGptModelId = chatGptModel.trim().ifBlank { "gpt-4o-mini" }) }
                    viewModel.startChatGptOAuth(chatGptClientId) { intent ->
                        context.startActivity(intent)
                    }
                },
                modifier = Modifier.weight(1f).testTag("login_chatgpt_btn")
            ) {
                Icon(Icons.Filled.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Login with ChatGPT")
            }
            if (settings.chatGptAccessToken.isNotBlank()) {
                OutlinedButton(onClick = viewModel::disconnectChatGpt) {
                    Text("Sign Out")
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = chatGptManualToken,
            onValueChange = { chatGptManualToken = it },
            label = { Text("Or paste OpenAI / ChatGPT Bearer Token") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))
        FilledTonalButton(
            onClick = {
                viewModel.updateSettings {
                    it.copy(
                        chatGptClientId = chatGptClientId.trim(),
                        chatGptModelId = chatGptModel.trim().ifBlank { "gpt-4o-mini" },
                        chatGptAccessToken = chatGptManualToken.trim(),
                        chatGptAccountLabel = if (chatGptManualToken.isNotBlank()) "Manual Token" else ""
                    )
                }
                Toast.makeText(context, "Saved ChatGPT config", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Save ChatGPT Config") }
    }

    Spacer(Modifier.height(12.dp))

    // 3. Custom OpenAI-Compatible Provider
    SectionCard {
        Text("Custom Provider (OpenAI-Compatible)", style = MaterialTheme.typography.titleSmall)
        Text(
            text = "Connect OpenRouter, DeepSeek, Together, Fireworks, Mistral, or your own hosted vLLM/Ollama server.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = customName,
            onValueChange = { customName = it },
            label = { Text("Provider Name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = customBaseUrl,
            onValueChange = { customBaseUrl = it },
            label = { Text("Base URL (e.g. https://openrouter.ai/api/v1)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("custom_provider_url")
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = customApiKey,
            onValueChange = { customApiKey = it },
            label = { Text("API Key (optional for self-hosted)") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = customModelId,
            onValueChange = { customModelId = it },
            label = { Text("Model ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        FilledTonalButton(
            onClick = {
                viewModel.updateSettings {
                    it.copy(
                        customProviderName = customName.trim().ifBlank { "Custom Provider" },
                        customBaseUrl = customBaseUrl.trim(),
                        customApiKey = customApiKey.trim(),
                        customModelId = customModelId.trim(),
                        activeProvider = AiProviderType.CUSTOM_OPENAI
                    )
                }
                Toast.makeText(context, "Saved & activated Custom Provider", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth().testTag("save_custom_provider_btn")
        ) { Text("Save & Use Custom Provider") }
    }

    Spacer(Modifier.height(12.dp))

    // 4. On-Device Uncensored / Abliterated / Heretic Models
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("On-Device Uncensored Models", style = MaterialTheme.typography.titleMedium)
            }
            IconButton(
                onClick = { showAddLocalDialog = true },
                modifier = Modifier.testTag("add_local_model_btn")
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Add custom local model")
            }
        }
        Text(
            text = "Pre-configured for 4-bit uncensored / abliterated / heretic LFM3-1.7B and K2 Horizon 0.9B with MediaPipe GPU acceleration or peak-speed llama.cpp GGUF (KleidiAI / Vulkan).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Prefer GPU Delegate (OpenCL / OpenGL ES)", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Fastest tok/s on Adreno/Mali GPUs; auto-falls back to XNNPACK ARM64 CPU.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = settings.localPreferGpu,
                onCheckedChange = { gpu -> viewModel.updateSettings { it.copy(localPreferGpu = gpu) } }
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = localServerUrl,
            onValueChange = { localServerUrl = it },
            label = { Text("Localhost llama.cpp Server URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))
        OutlinedButton(
            onClick = {
                viewModel.updateSettings { it.copy(localServerUrl = localServerUrl.trim()) }
                Toast.makeText(context, "Saved Localhost URL", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Save Localhost Server URL") }

        Spacer(Modifier.height(12.dp))
        localModels.forEach { model ->
            val isMp = model.runtimeType == LocalRuntimeType.MEDIAPIPE_TASK
            val isActive = settings.activeLocalModelId == model.id &&
                ((isMp && settings.activeProvider == AiProviderType.LOCAL_MEDIAPIPE) ||
                    (!isMp && settings.activeProvider == AiProviderType.LOCAL_LLAMA_SERVER))

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(model.displayName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = "${model.variantTag} · ${model.quantization}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (isActive) {
                            Text("ACTIVE", style = MaterialTheme.typography.labelSmall, fontFamily = MonoFontFamily, color = incomeColor())
                        }
                    }

                    if (model.notes.isNotBlank()) {
                        Text(model.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    if (model.status == ModelDownloadStatus.DOWNLOADING) {
                        LinearProgressIndicator(
                            progress = { model.progressPercent / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("Downloading ${model.progressPercent}%...", style = MaterialTheme.typography.labelSmall)
                    }

                    if (isMp) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilledTonalButton(
                                onClick = { downloadDialogModel = model },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("URL")
                            }
                            OutlinedButton(
                                onClick = {
                                    pendingFileTargetModel = model
                                    modelFilePicker.launch(arrayOf("*/*"))
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Import")
                            }
                            if (model.status == ModelDownloadStatus.READY && model.localFilePath.isNotBlank()) {
                                IconButton(onClick = { viewModel.deleteLocalModelFile(model) }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Delete downloaded model")
                                }
                            }
                        }
                        if (model.status == ModelDownloadStatus.READY && model.localFilePath.isNotBlank()) {
                            Button(
                                onClick = {
                                    viewModel.updateSettings {
                                        it.copy(activeLocalModelId = model.id, activeProvider = AiProviderType.LOCAL_MEDIAPIPE)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Use ${model.displayName} (${model.fileSizeBytes / (1024 * 1024)} MB)")
                            }
                        }
                    } else {
                        if (model.recommendedFlags.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = model.recommendedFlags,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = MonoFontFamily,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("llama-server", model.recommendedFlags))
                                        Toast.makeText(context, "Copied optimal llama-server flags", Toast.LENGTH_SHORT).show()
                                    }) {
                                        Icon(Icons.Filled.ContentCopy, contentDescription = "Copy llama-server command", modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                        FilledTonalButton(
                            onClick = {
                                viewModel.updateSettings {
                                    it.copy(activeLocalModelId = model.id, activeProvider = AiProviderType.LOCAL_LLAMA_SERVER)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Select for Localhost llama.cpp") }
                    }
                }
            }
        }
    }

    downloadDialogModel?.let { target ->
        var urlInput by remember(target.id) { mutableStateOf(target.downloadUrl) }
        AlertDialog(
            onDismissRequest = { downloadDialogModel = null },
            title = { Text("Download ${target.displayName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Paste the direct HuggingFace resolve URL for your 4-bit uncensored/heretic .task or .litertlm bundle:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text("Direct Model URL") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.downloadLocalModel(target, urlInput)
                        downloadDialogModel = null
                    },
                    enabled = urlInput.startsWith("http")
                ) { Text("Download") }
            },
            dismissButton = { TextButton(onClick = { downloadDialogModel = null }) { Text("Cancel") } }
        )
    }

    if (showAddLocalDialog) {
        var name by remember { mutableStateOf("") }
        var identifier by remember { mutableStateOf("") }
        var runtime by remember { mutableStateOf(LocalRuntimeType.LOCALHOST_GGUF) }
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddLocalDialog = false },
            title = { Text("Add Uncensored Local Model") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Display Name") }, singleLine = true)
                    OutlinedTextField(value = identifier, onValueChange = { identifier = it }, label = { Text("Model Slug / Filename") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = runtime == LocalRuntimeType.LOCALHOST_GGUF,
                            onClick = { runtime = LocalRuntimeType.LOCALHOST_GGUF },
                            label = { Text("llama.cpp GGUF") }
                        )
                        FilterChip(
                            selected = runtime == LocalRuntimeType.MEDIAPIPE_TASK,
                            onClick = { runtime = LocalRuntimeType.MEDIAPIPE_TASK },
                            label = { Text("MediaPipe .task") }
                        )
                    }
                    if (runtime == LocalRuntimeType.MEDIAPIPE_TASK) {
                        OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Download URL (optional)") }, singleLine = true)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.addCustomLocalModel(name, identifier, runtime, url)
                        showAddLocalDialog = false
                    },
                    enabled = name.isNotBlank()
                ) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { showAddLocalDialog = false }) { Text("Cancel") } }
        )
    }
}
