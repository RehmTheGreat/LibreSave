package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Login
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.ai.LocalEngineState
import com.example.data.model.LocalModelEntity
import com.example.data.model.ModelDownloadStatus
import com.example.data.prefs.AiProviderType
import com.example.data.prefs.AppSettings
import com.example.ui.components.SectionCard
import com.example.ui.components.incomeColor
import com.example.ui.theme.MonoFontFamily
import com.example.ui.viewmodel.LibreSaveViewModel

@Composable
internal fun CloudAiSubScreen(
    settings: AppSettings,
    codexLoginPending: Boolean,
    viewModel: LibreSaveViewModel
) {
    val context = LocalContext.current

    var geminiKey by remember(settings.geminiApiKey) { mutableStateOf(settings.geminiApiKey) }
    var geminiModel by remember(settings.geminiModelId) { mutableStateOf(settings.geminiModelId) }
    var groqKey by remember(settings.groqApiKey) { mutableStateOf(settings.groqApiKey) }
    var groqModel by remember(settings.groqModelId) { mutableStateOf(settings.groqModelId) }

    var customName by remember(settings.customProviderName) { mutableStateOf(settings.customProviderName) }
    var customBaseUrl by remember(settings.customBaseUrl) { mutableStateOf(settings.customBaseUrl) }
    var customApiKey by remember(settings.customApiKey) { mutableStateOf(settings.customApiKey) }
    var customModelId by remember(settings.customModelId) { mutableStateOf(settings.customModelId) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. 1-Tap Login with ChatGPT (OpenAI Codex Auth)
        item(key = "card_chatgpt") {
            SectionCard {
                Text("ChatGPT", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))

                if (settings.chatGptAccessToken.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = settings.chatGptAccountLabel.ifBlank { "Connected" },
                                style = MaterialTheme.typography.labelLarge,
                                color = incomeColor()
                            )
                            Text(
                                text = "Default model: ${settings.chatGptModelId}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = viewModel::disconnectChatGpt,
                            modifier = Modifier.testTag("signout_chatgpt_btn")
                        ) { Text("Sign Out") }
                    }
                    Spacer(Modifier.height(10.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(AppSettings.CHATGPT_MODELS, key = { it.first }) { (modelId, _) ->
                            FilterChip(
                                selected = settings.chatGptModelId == modelId,
                                onClick = {
                                    viewModel.updateSettings {
                                        it.copy(chatGptModelId = modelId, activeProvider = AiProviderType.CHATGPT_OAUTH)
                                    }
                                },
                                label = { Text(modelId) }
                            )
                        }
                    }
                } else if (codexLoginPending) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("Waiting for browser approval...", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = viewModel::cancelChatGptLogin) { Text("Cancel") }
                    }
                } else {
                    Button(
                        onClick = {
                            viewModel.loginWithChatGpt { intent -> context.startActivity(intent) }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("login_chatgpt_btn")
                    ) {
                        Icon(Icons.Filled.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Login with ChatGPT")
                    }
                }
            }
        }

        // 2. Gemini BYOK
        item(key = "card_gemini") {
            SectionCard {
                Text("Gemini API", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = geminiKey,
                    onValueChange = { geminiKey = it },
                    label = { Text("API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("gemini_key_input")
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = geminiModel,
                    onValueChange = { geminiModel = it },
                    label = { Text("Model") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = {
                        viewModel.updateSettings {
                            it.copy(
                                geminiApiKey = geminiKey.trim(),
                                geminiModelId = geminiModel.trim().ifBlank { "gemini-3.5-flash-lite" }
                            )
                        }
                        Toast.makeText(context, "Saved Gemini", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth().testTag("save_gemini_btn")
                ) { Text("Save Gemini") }
            }
        }

        // 3. Groq BYOK
        item(key = "card_groq") {
            SectionCard {
                Text("Groq API", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = groqKey,
                    onValueChange = { groqKey = it },
                    label = { Text("API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("groq_key_input")
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = groqModel,
                    onValueChange = { groqModel = it },
                    label = { Text("Model") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = {
                        viewModel.updateSettings {
                            it.copy(
                                groqApiKey = groqKey.trim(),
                                groqModelId = groqModel.trim().ifBlank { "qwen3.8-27b" }
                            )
                        }
                        Toast.makeText(context, "Saved Groq", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth().testTag("save_groq_btn")
                ) { Text("Save Groq") }
            }
        }

        // 4. Custom OpenAI-Compatible Provider
        item(key = "card_custom") {
            SectionCard {
                Text("Custom Provider", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = customName,
                    onValueChange = { customName = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = customBaseUrl,
                    onValueChange = { customBaseUrl = it },
                    label = { Text("Base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("custom_provider_url")
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = customApiKey,
                    onValueChange = { customApiKey = it },
                    label = { Text("API Key") },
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
                Spacer(Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = {
                        viewModel.updateSettings {
                            it.copy(
                                customProviderName = customName.trim().ifBlank { "Custom Provider" },
                                customBaseUrl = customBaseUrl.trim(),
                                customApiKey = customApiKey.trim(),
                                customModelId = customModelId.trim()
                            )
                        }
                        Toast.makeText(context, "Saved Custom Provider", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth().testTag("save_custom_provider_btn")
                ) { Text("Save Custom Provider") }
            }
        }
    }
}

@Composable
internal fun OnDeviceModelsSubScreen(
    settings: AppSettings,
    localModels: List<LocalModelEntity>,
    engineState: LocalEngineState,
    viewModel: LibreSaveViewModel
) {
    val ggufPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importGgufFromUri(uri)
    }

    val threadOptions = remember { listOf(2, 4, 6) }
    val idleOptions = remember { listOf(30, 90, 180) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(localModels, key = { it.id }) { model ->
            val isDownloaded = model.status == ModelDownloadStatus.READY && model.localFilePath.isNotBlank()
            val isDownloading = model.status == ModelDownloadStatus.DOWNLOADING
            val isLive = (engineState as? LocalEngineState.Loaded)?.modelId == model.id

            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(model.displayName, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${model.variantTag} · ${model.quantization}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (isDownloaded) {
                        val sizeMb = (model.fileSizeBytes / (1024L * 1024L)).coerceAtLeast(1L)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = if (isLive) "LIVE" else "$sizeMb MB",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = MonoFontFamily,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                when {
                    isDownloading -> {
                        LinearProgressIndicator(
                            progress = { (model.progressPercent / 100f).coerceIn(0.02f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Downloading ${model.progressPercent}%",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = MonoFontFamily
                            )
                            TextButton(onClick = { viewModel.cancelLocalModelDownload(model.id) }) {
                                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Cancel")
                            }
                        }
                    }
                    isDownloaded -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Ready in Agent",
                                style = MaterialTheme.typography.labelMedium,
                                color = incomeColor()
                            )
                            IconButton(
                                onClick = { viewModel.deleteLocalModelFile(model) },
                                modifier = Modifier.testTag("delete_local_${model.id}")
                            ) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = "Delete ${model.displayName}",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                    else -> {
                        Button(
                            onClick = { viewModel.downloadLocalModel(model) },
                            modifier = Modifier.fillMaxWidth().testTag("download_local_${model.id}")
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Download")
                        }
                    }
                }
            }
        }

        // Import from storage
        item(key = "import_gguf_btn_card") {
            OutlinedButton(
                onClick = { ggufPicker.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("import_gguf_file_btn")
            ) {
                Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Import .gguf File")
            }
        }

        // Battery & Performance tuning
        item(key = "battery_perf_card") {
            SectionCard {
                Text("Battery & Speed", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text("CPU Threads", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    threadOptions.forEach { t ->
                        FilterChip(
                            selected = settings.localCpuThreads == t,
                            onClick = { viewModel.updateSettings { it.copy(localCpuThreads = t) } },
                            label = { Text("$t threads") }
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Auto-Unload After Idle", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    idleOptions.forEach { sec ->
                        FilterChip(
                            selected = settings.localIdleUnloadSeconds == sec,
                            onClick = { viewModel.updateSettings { it.copy(localIdleUnloadSeconds = sec) } },
                            label = { Text("${sec}s") }
                        )
                    }
                }
            }
        }
    }
}
