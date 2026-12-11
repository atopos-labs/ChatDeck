package com.relaychat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.relaychat.ChatViewModel
import com.relaychat.data.PromptTemplate
import com.relaychat.data.SavedPrompt

@Composable
internal fun SavedPromptsScreen(
    prompts: List<SavedPrompt>,
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    inLibrary: Boolean = false
) {
    var editorId by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val matching = remember(prompts, query) { prompts.filter { it.matches(query) } }
    Column(Modifier.fillMaxSize()) {
        if (!inLibrary) {
            PageHeader("Saved prompts", onBack) {
                if (prompts.isNotEmpty()) {
                    GlyphButton(GlyphShape.PLUS, "New saved prompt", { editorId = "" }, enabled = viewModel.ready)
                }
            }
        }
        if (inLibrary || prompts.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LibrarySearch(query, "Search prompts", { query = it }, Modifier.weight(1f))
                if (inLibrary && prompts.isNotEmpty()) {
                    GlyphButton(GlyphShape.PLUS, "New saved prompt", { editorId = "" }, enabled = viewModel.ready)
                }
            }
        }
        LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
            if (prompts.isEmpty()) item {
                Column(
                    Modifier.fillMaxWidth().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Save a prompt to reuse it from the composer.")
                    Button(onClick = { editorId = "" }, enabled = viewModel.ready) { ActionLabel(GlyphShape.PLUS, "New saved prompt") }
                }
            }
            if (prompts.isNotEmpty() && matching.isEmpty()) item {
                Text("No matching prompts.", Modifier.padding(18.dp))
            }
            items(matching, key = { it.id }) { prompt ->
                PromptRow(prompt, "Edit prompt", modifier = Modifier.animateItem()) { editorId = prompt.id }
            }
        }
    }
    val existing = prompts.firstOrNull { it.id == editorId }
    if (editorId == "" || existing != null) {
        key(editorId) {
            PromptEditor(existing, viewModel, onClose = { editorId = null })
        }
    }
}

@Composable
internal fun SavedPromptPicker(
    prompts: List<SavedPrompt>,
    onUse: (String) -> Unit,
    onManage: (() -> Unit)?,
    onDismiss: () -> Unit,
    useLabel: String,
    maxLength: Int = ChatViewModel.MAX_PROMPT_CHARS,
    privateChat: Boolean = false
) {
    var query by if (privateChat) remember { mutableStateOf("") } else rememberSaveable { mutableStateOf("") }
    var fillingId by if (privateChat) remember { mutableStateOf<String?>(null) } else rememberSaveable { mutableStateOf<String?>(null) }
    prompts.firstOrNull { it.id == fillingId }?.let { prompt ->
        FillPromptTemplate(prompt, useLabel, maxLength, privateChat, onUse, onBack = { fillingId = null })
        return
    }
    val matching = remember(prompts, query) { prompts.filter { it.matches(query) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Saved prompts") },
        text = {
            if (prompts.isEmpty()) {
                Text("Save a prompt to insert it here.")
            } else {
                Column(Modifier.heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LibrarySearch(query, "Search prompts", { query = it })
                    if (matching.isEmpty()) Text("No matching prompts.")
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(matching, key = { it.id }) { prompt ->
                            val hasVariables = remember(prompt.text) { PromptTemplate(prompt.text).variables.isNotEmpty() }
                            val fits = hasVariables || prompt.text.length <= maxLength
                            PromptRow(
                                prompt,
                                if (hasVariables) "Fill template" else useLabel,
                                modifier = Modifier.animateItem(),
                                enabled = fits,
                                status = if (fits) null else "Exceeds the available prompt length"
                            ) {
                                if (hasVariables) fillingId = prompt.id else onUse(prompt.text)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { if (onManage != null) TextButton(onClick = onManage) { Text("Manage prompts") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

private val promptValuesSaver = mapSaver<SnapshotStateMap<String, String>>(
    save = { it.toMap() },
    restore = { saved ->
        mutableStateMapOf<String, String>().apply {
            saved.forEach { (key, value) -> if (value is String) put(key, value) }
        }
    }
)

@Composable
private fun FillPromptTemplate(
    prompt: SavedPrompt,
    useLabel: String,
    maxLength: Int,
    privateChat: Boolean,
    onUse: (String) -> Unit,
    onBack: () -> Unit
) {
    val template = remember(prompt.text) { PromptTemplate(prompt.text) }
    val values = if (privateChat) {
        remember(prompt.id) { mutableStateMapOf<String, String>() }
    } else {
        rememberSaveable(prompt.id, saver = promptValuesSaver) { mutableStateMapOf<String, String>() }
    }
    var rejectedValues by if (privateChat) remember(prompt.id) { mutableStateOf<List<String>>(emptyList()) }
        else rememberSaveable(prompt.id) { mutableStateOf<List<String>>(emptyList()) }
    val preview = template.preview(values, maxLength)
    val complete = template.variables.all { !values[it].isNullOrBlank() }
    AlertDialog(
        onDismissRequest = onBack,
        title = { Text(prompt.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(template.variables, key = { it }) { name ->
                    OutlinedTextField(
                        value = values[name].orEmpty(),
                        onValueChange = { value ->
                            val otherLength = values.entries.sumOf { (key, text) -> if (key == name) 0 else text.length }
                            if (value.length <= MAX_PROMPT_DRAFT_CHARS - otherLength) {
                                values[name] = value
                                if (name in rejectedValues) rejectedValues = rejectedValues - name
                            } else if (name !in rejectedValues) rejectedValues = rejectedValues + name
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        isError = name in rejectedValues,
                        supportingText = if (name in rejectedValues) ({ Text(promptLimitRejection(MAX_PROMPT_DRAFT_CHARS)) }) else null,
                        maxLines = 4
                    )
                }
                item {
                    Text("Preview", style = MaterialTheme.typography.titleSmall)
                    if (preview != null) Text(preview)
                    else Text(
                        "${template.expandedLength(values)} / $maxLength characters. Shorten the values to continue.",
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { preview?.let(onUse) }, enabled = complete && preview != null && rejectedValues.isEmpty()) { Text(useLabel) }
        },
        dismissButton = { TextButton(onClick = onBack) { Text("Back") } }
    )
}

private fun SavedPrompt.matches(query: String): Boolean =
    title.contains(query.trim(), ignoreCase = true) || text.contains(query.trim(), ignoreCase = true)

@Composable
internal fun LibrarySearch(query: String, label: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = query,
        onValueChange = { onQueryChange(it.take(120)) },
        modifier = modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        leadingIcon = { Glyph(GlyphShape.SEARCH, tint, 18.dp) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        trailingIcon = if (query.isNotEmpty()) ({ GlyphButton(GlyphShape.CLOSE, "Clear search", { onQueryChange("") }) }) else null
    )
}

@Composable
private fun PromptRow(
    prompt: SavedPrompt,
    actionLabel: String,
    modifier: Modifier,
    enabled: Boolean = true,
    status: String? = null,
    onClick: () -> Unit
) {
    ListItem(
        headlineContent = { Text(prompt.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(prompt.text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (status != null) Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        modifier = modifier.clickable(enabled = enabled, onClickLabel = actionLabel, onClick = onClick)
    )
}

@Composable
private fun PromptEditor(prompt: SavedPrompt?, viewModel: ChatViewModel, onClose: () -> Unit) {
    var titleDraft by rememberSaveable(stateSaver = titleDraftSaver) { mutableStateOf<String?>(null) }
    var textDraft by rememberSaveable(stateSaver = promptDraftSaver) { mutableStateOf<String?>(null) }
    val title = titleDraft ?: prompt?.title.orEmpty()
    val text = textDraft ?: prompt?.text.orEmpty()
    var saving by remember { mutableStateOf(false) }
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val changed = title != prompt?.title.orEmpty() || text != prompt?.text.orEmpty()
    var titleRejected by rememberSaveable { mutableStateOf(false) }
    var textRejected by rememberSaveable { mutableStateOf(false) }
    val canSave = changed && !titleRejected && !textRejected && promptFitsLimits(title, text, SAVED_PROMPT_TITLE_LIMIT)
    val submit: () -> Unit = {
        saving = true
        error = null
        viewModel.editSavedPrompt(prompt?.id, title, text, onClose) { saving = false; error = it }
    }
    var confirmingExit by rememberSaveable { mutableStateOf(false) }
    val requestExit: () -> Unit = {
        if (!saving) {
            if (changed) confirmingExit = true else onClose()
        }
    }
    if (confirmingDelete && prompt != null) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text("Delete saved prompt?") },
            text = { Text(prompt.title) },
            confirmButton = {
                TextButton(onClick = { viewModel.deleteSavedPrompt(prompt.id); onClose() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmingDelete = false }) { Text("Cancel") } }
        )
    } else {
        AlertDialog(
            onDismissRequest = requestExit,
            title = { Text(if (prompt == null) "New saved prompt" else "Edit saved prompt") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(title, {
                        titleRejected = rejectPromptLengthEdit(title, it, MAX_TITLE_DRAFT_CHARS)
                        if (!titleRejected) titleDraft = it
                    }, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true, enabled = !saving,
                        isError = titleRejected || title.length > SAVED_PROMPT_TITLE_LIMIT,
                        supportingText = { PromptLengthHint(title.length, SAVED_PROMPT_TITLE_LIMIT, MAX_TITLE_DRAFT_CHARS, titleRejected) })
                    OutlinedTextField(text, {
                        textRejected = rejectPromptLengthEdit(text, it, MAX_PROMPT_DRAFT_CHARS)
                        if (!textRejected) textDraft = it
                    }, Modifier.fillMaxWidth(), label = { Text("Prompt") }, minLines = 3, maxLines = 6, enabled = !saving,
                        isError = textRejected || text.length > ChatViewModel.MAX_PROMPT_CHARS,
                        supportingText = {
                            Column {
                                PromptLengthHint(text.length, ChatViewModel.MAX_PROMPT_CHARS, MAX_PROMPT_DRAFT_CHARS, textRejected)
                                Text("Use {{topic}} to ask for a value each time you select this prompt.")
                            }
                        })
                    if (prompt != null) {
                        TextButton(onClick = { confirmingDelete = true }, enabled = !saving) {
                            Text("Delete prompt", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    error?.let {
                        Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = submit,
                    enabled = !saving && canSave
                ) { Text(if (saving) "Saving…" else "Save") }
            },
            dismissButton = { TextButton(onClick = requestExit, enabled = !saving) { Text("Cancel") } }
        )
    }
    if (confirmingExit) {
        UnsavedChangesDialog(
            message = "Save your changes to this prompt before leaving?",
            onKeepEditing = { confirmingExit = false },
            onDiscard = { confirmingExit = false; onClose() },
            onSave = if (canSave) ({ confirmingExit = false; submit() }) else null
        )
    }
}


private const val SAVED_PROMPT_TITLE_LIMIT = 80

internal fun promptFitsLimits(title: String, prompt: String, titleLimit: Int): Boolean =
    title.isNotBlank() && title.length <= titleLimit && prompt.isNotBlank() && prompt.length <= ChatViewModel.MAX_PROMPT_CHARS

// Keep editable drafts bounded separately from the limit for saved prompts.
internal const val MAX_TITLE_DRAFT_CHARS = 2_048
internal const val MAX_PROMPT_DRAFT_CHARS = 64_000

internal val titleDraftSaver = boundedPromptDraftSaver(MAX_TITLE_DRAFT_CHARS)
internal val promptDraftSaver = boundedPromptDraftSaver(MAX_PROMPT_DRAFT_CHARS)

private fun boundedPromptDraftSaver(limit: Int) = Saver<String?, String>(
    save = { it?.takeIf { draft -> draft.length <= limit } },
    restore = { it }
)

// Older values above the editor cap can still be shortened without discarding their contents.
internal fun rejectPromptLengthEdit(current: String, proposed: String, limit: Int): Boolean =
    proposed.length > limit && proposed.length >= current.length

private fun promptLimitRejection(limit: Int) =
    "This edit exceeds the editor’s $limit-character limit and was not applied."

internal fun promptLengthHintText(length: Int, limit: Int, editLimit: Int, rejected: Boolean): String {
    val exact = rejected || isNearDisplayLimit(length.toLong(), limit)
    val count = if (exact) "$length / $limit characters"
    else "${compactNumber(length)} / ${compactNumber(limit)} characters"
    return when {
        rejected -> "$count. ${promptLimitRejection(editLimit)}"
        length > limit -> "$count. Shorten this field to continue."
        else -> count
    }
}

@Composable
internal fun PromptLengthHint(length: Int, limit: Int, editLimit: Int, rejected: Boolean) {
    Text(
        promptLengthHintText(length, limit, editLimit, rejected),
        Modifier.semantics { if (rejected || length > limit) liveRegion = LiveRegionMode.Polite }
    )
}
