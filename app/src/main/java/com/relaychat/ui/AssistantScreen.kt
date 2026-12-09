package com.relaychat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.relaychat.ChatViewModel
import com.relaychat.data.AssistantBackground
import com.relaychat.data.AssistantProfile
import com.relaychat.data.ChatModel
import com.relaychat.data.GenerationPreferences
import com.relaychat.data.ReasoningEffort
import java.util.UUID

@Composable
internal fun AssistantsScreen(
    assistants: List<AssistantProfile>,
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    onProviders: () -> Unit
) {
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val term = query.trim()
    val matching = assistants.filter { it.name.contains(term, true) || it.modelLabel.contains(term, true) }
    val editing = assistants.firstOrNull { it.id == editingId }
    val pageModifier = Modifier.fillMaxSize().enterOnChange(editingId)
    if (editingId == "" || editing != null) {
        AssistantEditor(viewModel, editing, pageModifier, onBack = { editingId = null }, onProviders = onProviders)
        return
    }
    Column(pageModifier) {
        PageHeader("Assistants", onBack) {
            if (assistants.isNotEmpty()) {
                GlyphButton(GlyphShape.PLUS, "New assistant", { editingId = "" }, enabled = viewModel.ready && !viewModel.busy)
            }
        }
        if (assistants.isNotEmpty()) {
            LibrarySearch(query, "Search assistants", { query = it }, Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
        }
        LazyColumn(contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)) {
            if (assistants.isEmpty()) item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Create an assistant to reuse its model, instructions, and settings in new chats.")
                    Button(onClick = { editingId = "" }, enabled = viewModel.ready && !viewModel.busy) { Text("New assistant") }
                }
            } else if (matching.isEmpty()) item {
                Text("No matching assistants.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(matching, key = { it.id }) { profile ->
                Row(
                    Modifier.animateItem().fillMaxWidth().clickable(enabled = !viewModel.busy, onClickLabel = "Edit assistant") {
                        editingId = profile.id
                    }.heightIn(min = 56.dp).padding(vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.clearAndSetSemantics {}) { AssistantMark(profile) }
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text(profile.name, style = MaterialTheme.typography.titleMedium)
                        Text(profile.modelLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (profile.archived) {
                            Text("Archived", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Glyph(GlyphShape.RIGHT, MaterialTheme.colorScheme.onSurfaceVariant, 16.dp)
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun AssistantEditor(
    viewModel: ChatViewModel,
    profile: AssistantProfile?,
    modifier: Modifier,
    onBack: () -> Unit,
    onProviders: () -> Unit
) {
    val id = rememberSaveable(profile?.id) { profile?.id ?: UUID.randomUUID().toString() }
    var name by rememberSaveable { mutableStateOf(profile?.name.orEmpty()) }
    var avatar by rememberSaveable { mutableStateOf(profile?.avatar.orEmpty()) }
    var background by rememberSaveable { mutableStateOf(profile?.background ?: AssistantBackground.DEFAULT) }
    var archived by rememberSaveable { mutableStateOf(profile?.archived ?: false) }
    var providerId by rememberSaveable { mutableStateOf(profile?.providerId) }
    var modelId by rememberSaveable { mutableStateOf(profile?.modelId) }
    var modelLabel by rememberSaveable { mutableStateOf(profile?.modelLabel) }
    var choosingModel by rememberSaveable { mutableStateOf(false) }
    var saving by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val initialGeneration = profile?.generation ?: GenerationPreferences()
    val generation = rememberGenerationEditor(initialGeneration)
    val selected = viewModel.providerSettings.provider(providerId.orEmpty())?.let { provider ->
        modelId?.let { ChatModel(provider, it, modelLabel ?: it) }
    }
    val canSave = name.isNotBlank() && (selected != null || (profile != null && providerId == profile.providerId && modelId == profile.modelId))
    if (choosingModel) {
        BackHandler { choosingModel = false }
        ModelPicker(viewModel, selected, branching = false, onDismiss = { choosingModel = false }, onSettings = onProviders) {
            providerId = it.provider.name
            modelId = it.id
            modelLabel = it.label
            choosingModel = false
        }
        return
    }
    val changed = name != profile?.name.orEmpty() || avatar != profile?.avatar.orEmpty() || background != (profile?.background ?: AssistantBackground.DEFAULT) ||
        archived != (profile?.archived ?: false) || providerId != profile?.providerId || modelId != profile?.modelId ||
        runCatching { generation.preferences() }.getOrNull() != initialGeneration
    val submit: () -> Unit = {
        try {
            val preferences = generation.preferences()
            val modelProviderId = requireNotNull(providerId)
            val selectedModelId = requireNotNull(modelId)
            saving = true
            viewModel.saveAssistant(AssistantProfile(
                id, name, modelProviderId, selectedModelId, modelLabel ?: selectedModelId, avatar, background,
                preferences.encode(), archived
            ), onSaved = onBack, onError = { saving = false; error = it })
        } catch (invalid: IllegalArgumentException) {
            error = invalid.message
        }
    }
    val requestExit = rememberSettingsExit(changed, saving, onDiscard = onBack, onSave = submit, canSave = canSave)
    BackHandler(onBack = requestExit)

    Column(modifier) {
        PageHeader(if (profile == null) "New assistant" else "Edit assistant", onBack = requestExit)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            OutlinedTextField(name, { name = it.take(80) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name") })
            OutlinedButton(
                onClick = { choosingModel = true },
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Model", style = MaterialTheme.typography.labelMedium)
                    Text(
                        selected?.let { "${it.label} · ${it.provider.label}" }
                            ?: modelLabel?.let { "$it · Provider unavailable" }
                            ?: "Choose a model",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Glyph(GlyphShape.RIGHT, MaterialTheme.colorScheme.onSurfaceVariant, 16.dp)
            }
            OutlinedTextField(avatar, { avatar = it.take(16) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Avatar emoji or initials") })
            SettingChoice("Background", background.label, AssistantBackground.entries.map { it.label to it }) { background = it }
            if (profile != null) {
                SettingChoice("Status", if (archived) "Archived" else "Active", listOf("Active" to false, "Archived" to true)) {
                    archived = it
                }
            }
            HorizontalDivider()
            GenerationFields(generation)
            error?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = requestExit, enabled = !saving) { Text("Cancel") }
            Button(enabled = changed && canSave && !saving, onClick = submit) {
                Text(if (saving) "Saving…" else "Save assistant")
            }
        }
    }
}

@Composable
internal fun ChatSettingsDialog(
    overrides: GenerationPreferences,
    assistant: AssistantProfile?,
    modelOverride: Boolean,
    onDismiss: () -> Unit,
    onSave: (GenerationPreferences, Boolean) -> Unit
) {
    val generation = rememberGenerationEditor(overrides)
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var resetModel by rememberSaveable { mutableStateOf(false) }
    val changed = resetModel || runCatching { generation.preferences() }.getOrNull() != overrides
    val submit: () -> Unit = {
        try {
            onSave(generation.preferences(), resetModel)
        } catch (invalid: IllegalArgumentException) {
            error = invalid.message
        }
    }
    val requestExit = rememberSettingsExit(changed, saving = false, onDiscard = onDismiss, onSave = submit)
    AlertDialog(
        onDismissRequest = requestExit,
        title = { Text("Chat settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (modelOverride && assistant != null) {
                    TextButton(onClick = { resetModel = !resetModel }) {
                        Text(if (resetModel) "Keep current model" else "Use ${assistant.name}’s model")
                    }
                    if (resetModel) Text("Save to use ${assistant.name}’s model.")
                }
                GenerationFields(generation, assistant?.generation ?: GenerationPreferences())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = submit, enabled = changed) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = requestExit) { Text("Cancel") } }
    )
}

@Composable
internal fun AssistantControl(
    assistant: AssistantProfile?,
    choices: List<AssistantProfile>,
    canAssign: Boolean,
    enabled: Boolean,
    onAssign: (String?) -> Unit,
    onManage: () -> Unit,
    onSettings: () -> Unit
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Box {
        GlyphButton(GlyphShape.SETTINGS, "Chat options", { open = true }, enabled = enabled)
        DropdownMenu(open && enabled, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Chat settings") }, onClick = { open = false; onSettings() })
            if (canAssign) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("No assistant") },
                    trailingIcon = if (assistant == null) {
                        { Glyph(GlyphShape.CHECK, MaterialTheme.colorScheme.primary, 18.dp, "Selected") }
                    } else null,
                    onClick = { open = false; onAssign(null) }
                )
                choices.filterNot { it.archived }.forEach { profile ->
                    DropdownMenuItem(
                        text = { Text(profile.name) },
                        leadingIcon = { AssistantMark(profile, compact = true) },
                        trailingIcon = if (profile.id == assistant?.id) {
                            { Glyph(GlyphShape.CHECK, MaterialTheme.colorScheme.primary, 18.dp, "Selected") }
                        } else null,
                        onClick = { open = false; onAssign(profile.id) }
                    )
                }
            } else if (assistant != null) {
                DropdownMenuItem(text = { Text(assistant.name) }, leadingIcon = { AssistantMark(assistant, compact = true) },
                    enabled = false, onClick = {})
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Manage assistants") }, onClick = { open = false; onManage() })
        }
    }
}

@Composable
internal fun AssistantMark(profile: AssistantProfile, compact: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(if (compact) 26.dp else 36.dp).background(colors.primaryContainer, RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(profile.avatar.ifBlank { profile.name.take(1).uppercase() },
            color = colors.onPrimaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun assistantThreadColor(background: AssistantBackground?): Color {
    val colors = MaterialTheme.colorScheme
    val tint = when (background) {
        AssistantBackground.ACCENT -> colors.primary
        AssistantBackground.SECONDARY -> colors.secondary
        AssistantBackground.TERTIARY -> colors.tertiary
        else -> return Color.Transparent
    }
    return lerp(colors.background, tint, 0.09f)
}

private val AssistantBackground.label: String get() = when (this) {
    AssistantBackground.DEFAULT -> "Default"
    AssistantBackground.ACCENT -> "Accent"
    AssistantBackground.SECONDARY -> "Secondary"
    AssistantBackground.TERTIARY -> "Tertiary"
}

private class GenerationEditor(initial: GenerationPreferences, customPrompt: Boolean = initial.systemPrompt != null) {
    var prompt by mutableStateOf(initial.systemPrompt.orEmpty())
    var usePrompt by mutableStateOf(customPrompt)
    var temperature by mutableStateOf(initial.temperature?.toString().orEmpty())
    var topP by mutableStateOf(initial.topP?.toString().orEmpty())
    var output by mutableStateOf(initial.maxOutputTokens?.toString().orEmpty())
    var reasoning by mutableStateOf(initial.reasoningEffort)
    var streaming by mutableStateOf(initial.streaming)
    var webSearch by mutableStateOf(initial.webSearch)

    fun preferences(): GenerationPreferences = GenerationPreferences(
        systemPrompt = prompt.takeIf { usePrompt },
        temperature = temperature.parse("temperature") { it.toDoubleOrNull() },
        topP = topP.parse("top-p") { it.toDoubleOrNull() },
        maxOutputTokens = output.parse("output limit") { it.toIntOrNull() },
        reasoningEffort = reasoning, streaming = streaming, webSearch = webSearch
    ).validated()

    private fun <T> String.parse(label: String, convert: (String) -> T?): T? =
        if (isBlank()) null else requireNotNull(convert(trim().replace(',', '.'))) { "Enter a valid $label." }

    companion object {
        val Saver = listSaver<GenerationEditor, String>(
            save = { listOf(it.prompt, it.usePrompt.toString(), it.temperature, it.topP, it.output,
                it.reasoning?.name.orEmpty(), it.streaming?.toString().orEmpty(), it.webSearch?.toString().orEmpty()) },
            restore = { values ->
                GenerationEditor(GenerationPreferences(), customPrompt = values[1].toBoolean()).apply {
                    prompt = values[0]
                    temperature = values[2]
                    topP = values[3]
                    output = values[4]
                    reasoning = values[5].takeIf(String::isNotEmpty)?.let(ReasoningEffort::valueOf)
                    streaming = values[6].toBooleanStrictOrNull()
                    webSearch = values[7].toBooleanStrictOrNull()
                }
            }
        )
    }
}

@Composable
private fun rememberGenerationEditor(initial: GenerationPreferences): GenerationEditor =
    rememberSaveable(saver = GenerationEditor.Saver) { GenerationEditor(initial) }

@Composable
private fun GenerationFields(editor: GenerationEditor, inherits: GenerationPreferences? = null) {
    val default = if (inherits != null) "Inherit" else "Default"
    if (inherits != null) {
        SettingChoice("System prompt", if (editor.usePrompt) "Custom" else "Inherit",
            listOf("Inherit" to false, "Custom" to true)) { editor.usePrompt = it }
    }
    if (inherits == null || editor.usePrompt) {
        OutlinedTextField(
            editor.prompt, {
                editor.prompt = it.take(GenerationPreferences.MAX_SYSTEM_PROMPT_CHARS)
                editor.usePrompt = inherits != null || it.isNotBlank()
            }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 6, label = { Text("System prompt") }
        )
    }
    NumberPreference("Temperature", editor.temperature, inherits?.temperature?.toString() ?: default) { editor.temperature = it }
    NumberPreference("Top-p", editor.topP, inherits?.topP?.toString() ?: default) { editor.topP = it }
    NumberPreference("Output token limit", editor.output, inherits?.maxOutputTokens?.toString() ?: default, whole = true) { editor.output = it }
    SettingChoice("Reasoning effort", editor.reasoning?.label ?: inherits?.reasoningEffort?.label ?: default,
        listOf(default to null) + ReasoningEffort.entries.map { it.label to it }) { editor.reasoning = it }
    SettingChoice("Streaming", editor.streaming?.label ?: inherits?.streaming?.label ?: default,
        listOf(default to null, "On" to true, "Off" to false)) { editor.streaming = it }
    SettingChoice("Web search", editor.webSearch?.label ?: inherits?.webSearch?.label ?: default,
        listOf(default to null, "On" to true, "Off" to false)) { editor.webSearch = it }
    Text("Sampling, reasoning, and web search depend on the model. Claude uses temperature if both sampling controls are set.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private val ReasoningEffort.label: String get() = name.lowercase().replaceFirstChar(Char::uppercase)
private val Boolean.label: String get() = if (this) "On" else "Off"

@Composable
private fun NumberPreference(label: String, value: String, placeholder: String, whole: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, { onChange(it.take(16)) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(label) }, placeholder = { Text(placeholder) },
        keyboardOptions = KeyboardOptions(keyboardType = if (whole) KeyboardType.Number else KeyboardType.Decimal)
    )
}

@Composable
internal fun <T> SettingChoice(label: String, current: String, choices: List<Pair<String, T>>, onSelect: (T) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Box {
            TextButton(onClick = { open = true }) { Text(current, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            DropdownMenu(open, onDismissRequest = { open = false }) {
                choices.forEach { (title, value) ->
                    DropdownMenuItem(text = { Text(title) }, onClick = { open = false; onSelect(value) })
                }
            }
        }
    }
}
