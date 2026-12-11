package com.relaychat.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel as composeViewModel
import com.relaychat.ChatViewModel
import com.relaychat.data.ChatModel
import com.relaychat.data.ChatProtocol
import com.relaychat.data.CustomProvider
import com.relaychat.data.MAX_REQUEST_OPTIONS_BYTES
import com.relaychat.data.ModelCapability
import com.relaychat.data.ModelModality
import com.relaychat.data.ModelSettings
import com.relaychat.data.automaticSettings
import com.relaychat.data.Provider
import com.relaychat.data.credentialScope
import com.relaychat.network.ChatFailure
import com.relaychat.network.ConnectionTestResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.UUID

// Editor drafts survive configuration changes in memory, including fields that may contain credentials.
internal class ProviderEditorDrafts : ViewModel() {
    private val keys = mutableMapOf<Provider, MutableState<String>>()
    private val providers = mutableMapOf<String?, CustomProviderDraft>()
    private val models = mutableMapOf<Pair<String, String>, ModelSettingsDraft>()

    fun keyInput(provider: Provider) = keys.getOrPut(provider) { mutableStateOf("") }
    fun clearKey(provider: Provider) { keys.remove(provider) }

    fun provider(existing: CustomProvider?) = providers.getOrPut(existing?.name) { CustomProviderDraft(existing) }
    fun clearProvider(existing: CustomProvider?) { providers.remove(existing?.name) }

    fun model(model: ChatModel, resolved: ChatModel) =
        models.getOrPut(model.provider.name to model.id) { ModelSettingsDraft(resolved) }
    fun clearModel(model: ChatModel) { models.remove(model.provider.name to model.id) }
}

internal class CustomProviderDraft(existing: CustomProvider?) {
    val id = existing?.name ?: "custom_${UUID.randomUUID()}"
    val name = mutableStateOf(existing?.label.orEmpty())
    val baseUrl = mutableStateOf(existing?.baseUrl.orEmpty())
    val protocol = mutableStateOf(existing?.protocol ?: ChatProtocol.CHAT_COMPLETIONS)
    val modelsPath = mutableStateOf(existing?.modelsPath ?: "models")
    val chatPath = mutableStateOf(existing?.chatPath ?: defaultChatPath(protocol.value))
    val enabled = mutableStateOf(existing?.enabled ?: true)
    val requiresKey = mutableStateOf(existing?.requiresKey ?: true)
    val apiKey = mutableStateOf("")
    val headers = mutableStateOf("")
    val body = mutableStateOf("")
    val originalHeaders = mutableStateOf("")
    val originalBody = mutableStateOf("")
    val savedKey = mutableStateOf(false)
    val loaded = mutableStateOf(existing == null)
    val error = mutableStateOf<String?>(null)
    val advanced = mutableStateOf(false)
    val lastScope = mutableStateOf(existing?.credentialScope())
}

internal class ModelSettingsDraft(resolved: ChatModel) {
    private val original = resolved.settings
    val manual = mutableStateOf(resolved.hasSettingsOverride)
    val input = mutableStateOf(original.inputModalities)
    val output = mutableStateOf(original.outputModalities)
    val capabilities = mutableStateOf(original.capabilities)
    val context = mutableStateOf(original.contextTokens?.toString().orEmpty())
    val limit = mutableStateOf(original.maxOutputTokens?.toString().orEmpty())
    val body = mutableStateOf(original.requestBody)
    val error = mutableStateOf<String?>(null)
}

@Composable
internal fun CustomProviderDialog(viewModel: ChatViewModel, existing: CustomProvider?, onClose: () -> Unit) {
    val drafts: ProviderEditorDrafts = composeViewModel()
    val draft = drafts.provider(existing)
    val close = {
        drafts.clearProvider(existing)
        onClose()
    }
    val id = draft.id
    var name by draft.name
    var baseUrl by draft.baseUrl
    var protocol by draft.protocol
    var modelsPath by draft.modelsPath
    var chatPath by draft.chatPath
    var enabled by draft.enabled
    var requiresKey by draft.requiresKey
    var apiKey by draft.apiKey
    var headers by draft.headers
    var body by draft.body
    var originalHeaders by draft.originalHeaders
    var originalBody by draft.originalBody
    var savedKey by draft.savedKey
    var loaded by draft.loaded
    var error by draft.error
    var advanced by draft.advanced
    var lastScope by draft.lastScope
    val saving = viewModel.savingProviderSettings
    val canEdit = loaded && !saving
    var confirmRemoval by rememberSaveable(id) { mutableStateOf(false) }

    LaunchedEffect(existing) {
        if (existing != null && !loaded) {
            try {
                val fields = viewModel.providerSettings.editFields(existing)
                savedKey = fields.hasKey
                headers = fields.headers
                body = fields.body
                originalHeaders = fields.headers
                originalBody = fields.body
                loaded = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Android couldn’t unlock the saved provider settings."
            }
        }
    }

    fun updateScope(url: String, type: ChatProtocol) {
        val next = credentialScope(url, type) ?: return
        if (lastScope != null && lastScope != next) {
            apiKey = ""
            headers = ""
            body = ""
        }
        lastScope = next
    }

    val profile = CustomProvider(id, name, baseUrl, protocol, modelsPath, chatPath, enabled, requiresKey)
    val canReuseKey = savedKey && credentialScope(baseUrl, protocol) == existing?.credentialScope()
    val original = existing ?: CustomProvider(id, "", "", ChatProtocol.CHAT_COMPLETIONS, "models", defaultChatPath(ChatProtocol.CHAT_COMPLETIONS))
    val changed = loaded && (profile != original || apiKey.isNotEmpty() || headers != originalHeaders || body != originalBody)
    val save = {
        error = null
        viewModel.saveCustomProvider(profile, apiKey, headers, body, close) { error = it }
    }
    val leave = rememberSettingsExit(changed, saving, close, save, canSave = canEdit)
    if (confirmRemoval && existing != null) {
        AlertDialog(
            onDismissRequest = { if (!saving) confirmRemoval = false },
            title = { Text("Remove ${existing.label}?") },
            text = { Text("This deletes the provider’s saved key, request options and model settings from this device. Your chat history stays available. Choose a new model in affected chats, assistants and scheduled prompts before using them again.") },
            confirmButton = {
                TextButton(enabled = !saving && !viewModel.busy, onClick = {
                    viewModel.removeCustomProvider(existing, close) {
                        error = it
                        confirmRemoval = false
                    }
                }) { Text("Remove provider", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { confirmRemoval = false }) { Text("Cancel") } }
        )
        return
    }
    AlertDialog(
        onDismissRequest = leave,
        title = { Text(if (existing == null) "Add custom provider" else "Edit custom provider") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SettingField("Provider name", name, { name = it }, canEdit, 80)
                SettingField("HTTPS base URL", baseUrl, {
                    updateScope(it, protocol)
                    baseUrl = it
                }, canEdit, 512)
                ProtocolMenu(protocol, canEdit) { next ->
                    if (chatPath == defaultChatPath(protocol)) chatPath = defaultChatPath(next)
                    updateScope(baseUrl, next)
                    protocol = next
                }
                SettingField("Model list path", modelsPath, { modelsPath = it }, canEdit, 240)
                SettingField("Chat path", chatPath, { chatPath = it }, canEdit, 240)
                Text(
                    "Paths start at the base URL. Begin a path with / to start at the host.",
                    style = MaterialTheme.typography.bodySmall
                )
                ToggleSetting("Provider enabled", enabled, canEdit) { enabled = it }
                ToggleSetting("Use an API key", requiresKey, canEdit) {
                    requiresKey = it
                    if (!it) apiKey = ""
                }
                if (requiresKey) {
                    OutlinedTextField(
                        apiKey, { if (it.length <= 4096) apiKey = it }, Modifier.fillMaxWidth(),
                        enabled = canEdit, singleLine = true,
                        label = { Text(if (canReuseKey) "New API key (optional)" else "API key") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                }
                TextButton(enabled = canEdit, onClick = { advanced = !advanced }) {
                    Text(if (advanced) "Hide request options" else "Edit request options")
                }
                if (advanced) {
                    RequestOptionsFields(headers, { headers = it }, body, { body = it }, canEdit)
                }
                key(profile, apiKey, headers, body) {
                    ConnectionTest(canEdit) { viewModel.providerSettings.testCustom(profile, apiKey, headers, body) }
                }
                if (existing != null) {
                    TextButton(enabled = !saving && !viewModel.busy, onClick = { confirmRemoval = true }) {
                        Text("Remove provider", color = MaterialTheme.colorScheme.error)
                    }
                }
                error?.let { SettingsError(it) }
            }
        },
        confirmButton = {
            Button(
                enabled = canEdit,
                onClick = save
            ) { Text(if (saving) "Saving…" else "Save provider") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = leave) { Text("Cancel") } }
    )
}

@Composable
internal fun ConnectionTest(enabled: Boolean, test: suspend () -> ConnectionTestResult) {
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<ConnectionTestResult?>(null) }
    TextButton(
        enabled = enabled && !testing,
        onClick = {
            testing = true
            error = null
            result = null
            scope.launch {
                try {
                    result = test()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: ChatFailure) {
                    error = failure.message
                } catch (invalid: IllegalArgumentException) {
                    error = invalid.message
                } catch (_: Exception) {
                    error = "Couldn’t read the provider settings."
                } finally {
                    testing = false
                }
            }
        }
    ) { Text(if (testing) "Testing…" else "Test connection") }
    when (result) {
        ConnectionTestResult.MODEL_LIST_REACHABLE ->
            SettingsStatus("Model list reachable. Send a prompt to check whether your model can reply.")
        ConnectionTestResult.STATIC_MODEL_LIST -> SettingsStatus("Using built-in model list. API key unverified.")
        null -> Unit
    }
    error?.let { SettingsError(it) }
}

@Composable
internal fun BuiltInOptionsDialog(viewModel: ChatViewModel, provider: Provider, onClose: () -> Unit) {
    var headers by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var originalHeaders by remember { mutableStateOf("") }
    var originalBody by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val saving = viewModel.savingProviderSettings
    LaunchedEffect(provider) {
        try {
            val options = viewModel.providerSettings.editBuiltInOptions(provider)
            headers = options.headers
            body = options.body
            originalHeaders = options.headers
            originalBody = options.body
            loaded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Android couldn’t unlock the saved request options."
        }
    }
    val save = { viewModel.saveProviderRequestOptions(provider, headers, body, onClose) { error = it } }
    val leave = rememberSettingsExit(
        loaded && (headers != originalHeaders || body != originalBody), saving, onClose, save, canSave = loaded
    )
    AlertDialog(
        onDismissRequest = leave,
        title = { Text("${provider.label} request options") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RequestOptionsFields(headers, { headers = it }, body, { body = it }, loaded && !saving)
                error?.let { SettingsError(it) }
            }
        },
        confirmButton = {
            Button(enabled = loaded && !saving, onClick = save) { Text(if (saving) "Saving…" else "Save options") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = leave) { Text("Cancel") } }
    )
}

@Composable
internal fun ModelSettingsDialog(
    viewModel: ChatViewModel,
    model: ChatModel,
    catalogState: ModelCatalogState,
    readOnly: Boolean,
    catalogOnly: Boolean = readOnly,
    onEdit: (() -> Unit)? = null,
    onClose: () -> Unit
) {
    val resolved = viewModel.resolveModel(model)
    val original = resolved.settings
    val defaults = resolved.automaticSettings()
    val hasOverride = resolved.hasSettingsOverride
    val drafts = if (readOnly) null else composeViewModel<ProviderEditorDrafts>()
    val draft = drafts?.model(model, resolved) ?: remember(model.provider.name, model.id) { ModelSettingsDraft(resolved) }
    val close = {
        drafts?.clearModel(model)
        onClose()
    }
    var manual by draft.manual
    var input by draft.input
    var output by draft.output
    var capabilities by draft.capabilities
    var context by draft.context
    var limit by draft.limit
    var body by draft.body
    var error by draft.error
    val saving = viewModel.savingProviderSettings
    val options = ModelSettings(input, output, capabilities, context.toIntOrNull(), limit.toIntOrNull(), body)
    val save = { viewModel.saveModelSettings(model, options.takeIf { manual }, close) { error = it } }
    val changed = manual != hasOverride || manual && options != original
    val leave = rememberSettingsExit(!readOnly && changed, saving, close, save)
    AlertDialog(
        onDismissRequest = leave,
        title = { Text(if (readOnly) "Model details" else "Model settings") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(model.label, style = MaterialTheme.typography.titleMedium)
                ModelIdentity(resolved)
                ModelProviderReport(resolved, catalogState)
                if (catalogOnly) {
                    Text("This catalog model cannot be used in chat.", style = MaterialTheme.typography.bodySmall)
                }
                if (readOnly && !catalogOnly) {
                    val numbers = NumberFormat.getIntegerInstance()
                    Text("Enabled in ChatDeck", style = MaterialTheme.typography.titleSmall)
                    ModelFact("Inputs", resolved.inputSummary())
                    ModelFact("Outputs", original.outputModalities.joinToString { it.name.lowercase().replaceFirstChar(Char::uppercaseChar) })
                    original.contextTokens?.let { ModelFact("Context limit", "${numbers.format(it)} tokens") }
                    original.maxOutputTokens?.let { ModelFact("Max output", "${numbers.format(it)} tokens") }
                    ModelCapabilityBadges(original.capabilities.map { it.name.lowercase().replaceFirstChar(Char::uppercaseChar) })
                }
                if (!readOnly) {
                    Text("ChatDeck settings", style = MaterialTheme.typography.titleSmall)
                    ToggleSetting("Customize this model", manual, !saving) { enable ->
                        if (enable && !hasOverride && options == original) {
                            input = defaults.inputModalities
                            output = defaults.outputModalities
                            capabilities = defaults.capabilities
                        }
                        manual = enable
                        error = null
                    }
                    if (!manual) {
                        Text("Automatic settings follow the model catalog when available.", style = MaterialTheme.typography.bodySmall)
                        ModelFact("Chat inputs", resolved.copy(settings = defaults, hasSettingsOverride = false).inputSummary())
                    } else {
                        val chatInputs = if (resolved.provider.protocol == ChatProtocol.GEMINI) {
                            listOf(ModelModality.TEXT, ModelModality.IMAGE, ModelModality.AUDIO, ModelModality.VIDEO)
                        } else listOf(ModelModality.TEXT, ModelModality.IMAGE)
                        SettingsChips("Chat inputs", chatInputs, input, !saving) { input = it }
                        if (ModelModality.TEXT !in input) {
                            Text("Send supported media without a prompt or documents. Earlier text is left out of requests.",
                                style = MaterialTheme.typography.bodySmall)
                        } else if (resolved.provider.protocol != ChatProtocol.GEMINI) {
                            Text("Documents are sent as extracted text.", style = MaterialTheme.typography.bodySmall)
                        }
                        SettingsChips("Outputs", ModelModality.entries, output, !saving) { output = it }
                        SettingsChips("Capabilities", ModelCapability.entries, capabilities, !saving) { capabilities = it }
                        SettingField("Context limit (tokens)", context, {
                            if (it.all { digit -> digit in '0'..'9' }) context = it
                        }, !saving, 8, keyboardType = KeyboardType.Number)
                        SettingField("Maximum output (tokens)", limit, {
                            if (it.all { digit -> digit in '0'..'9' }) limit = it
                        }, !saving, 8, keyboardType = KeyboardType.Number)
                        SettingField("Model request fields (JSON)", body, { body = it }, !saving, MAX_REQUEST_OPTIONS_BYTES, lines = 3)
                        Text("Model fields override provider fields with the same name.", style = MaterialTheme.typography.bodySmall)
                    }
                    error?.let { SettingsError(it) }
                }
            }
        },
        confirmButton = {
            if (readOnly) TextButton(onClick = onClose) { Text("Done") }
            else Button(enabled = !saving, onClick = save) { Text(if (saving) "Saving…" else "Save settings") }
        },
        dismissButton = {
            if (!readOnly) TextButton(enabled = !saving, onClick = leave) { Text("Cancel") }
            else if (onEdit != null) TextButton(onClick = onEdit) { Text("Edit model settings") }
        }
    )
}

@Composable
private fun ModelIdentity(model: ChatModel) {
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    var copied by remember(model.id) { mutableStateOf(false) }
    Text("${model.provider.label} · Model ID", style = MaterialTheme.typography.labelMedium)
    SelectionContainer { Text(model.id, style = MaterialTheme.typography.bodySmall) }
    TextButton(enabled = clipboard != null, onClick = {
        clipboard?.setPrimaryClip(ClipData.newPlainText("Model ID", model.id))
        copied = true
    }) { Text(if (copied) "Copied model ID" else "Copy model ID") }
}

@Composable
internal fun RequestOptionsFields(
    headers: String,
    onHeaders: (String) -> Unit,
    body: String,
    onBody: (String) -> Unit,
    enabled: Boolean
) {
    SettingField("Request headers (Name: value)", headers, onHeaders, enabled, MAX_REQUEST_OPTIONS_BYTES, lines = 3)
    SettingField("Request body fields (JSON)", body, onBody, enabled, MAX_REQUEST_OPTIONS_BYTES, lines = 3)
}

@Composable
private fun SettingField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    enabled: Boolean,
    maxLength: Int,
    lines: Int = 1,
    keyboardType: KeyboardType = KeyboardType.Text
) {
    OutlinedTextField(
        value, { if (it.length <= maxLength) onChange(it) }, Modifier.fillMaxWidth(),
        label = { Text(label) }, enabled = enabled, singleLine = lines == 1,
        minLines = lines, maxLines = if (lines == 1) 1 else 5,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType)
    )
}

@Composable
internal fun ToggleSetting(label: String, checked: Boolean, enabled: Boolean, update: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = update),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T : Enum<T>> SettingsChips(
    label: String,
    values: List<T>,
    selected: Set<T>,
    enabled: Boolean,
    update: (Set<T>) -> Unit
) {
    Text(label, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEach { value ->
            FilterChip(
                selected = value in selected, enabled = enabled,
                onClick = { update(if (value in selected) selected - value else selected + value) },
                label = { Text(value.name.lowercase().replaceFirstChar(Char::titlecase)) }
            )
        }
    }
}

@Composable
private fun ProtocolMenu(protocol: ChatProtocol, enabled: Boolean, onChange: (ChatProtocol) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, enabled = enabled) { Text(protocolLabel(protocol)) }
        DropdownMenu(open, { open = false }) {
            ChatProtocol.entries.forEach { value ->
                DropdownMenuItem(
                    text = { Text(protocolLabel(value)) },
                    onClick = {
                        open = false
                        onChange(value)
                    }
                )
            }
        }
    }
}

private fun protocolLabel(protocol: ChatProtocol) = when (protocol) {
    ChatProtocol.CHAT_COMPLETIONS -> "OpenAI Chat Completions"
    ChatProtocol.RESPONSES -> "OpenAI Responses"
    ChatProtocol.MESSAGES -> "Anthropic Messages"
    ChatProtocol.GEMINI -> "Gemini Generate Content"
}

private fun defaultChatPath(protocol: ChatProtocol) = when (protocol) {
    ChatProtocol.CHAT_COMPLETIONS -> "chat/completions"
    ChatProtocol.RESPONSES -> "responses"
    ChatProtocol.MESSAGES -> "messages"
    ChatProtocol.GEMINI -> "models/{model}:streamGenerateContent"
}

@Composable
private fun SettingsError(message: String) {
    SettingsStatus(message, isError = true)
}
