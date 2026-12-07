package com.relaychat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.relaychat.ChatViewModel
import com.relaychat.data.SavedPrompt

@Composable
internal fun SavedPromptsScreen(prompts: List<SavedPrompt>, viewModel: ChatViewModel, onBack: () -> Unit) {
    var editorId by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Saved prompts", onBack) {
            GlyphButton(GlyphShape.PLUS, "New saved prompt", { editorId = "" }, enabled = viewModel.ready)
        }
        LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
            if (prompts.isEmpty()) item {
                Text("Save a prompt to reuse it from the composer.", Modifier.padding(18.dp))
            }
            items(prompts, key = { it.id }) { prompt ->
                PromptRow(prompt) { editorId = prompt.id }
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
    onInsert: (SavedPrompt) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Saved prompts") },
        text = {
            if (prompts.isEmpty()) {
                Text("Save a prompt to insert it here.")
            } else {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(prompts, key = { it.id }) { prompt ->
                        PromptRow(prompt) { onInsert(prompt) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onManage) { Text("Manage prompts") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun PromptRow(prompt: SavedPrompt, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(prompt.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(prompt.text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        modifier = Modifier.clickable(onClick = onClick)
    )
}

@Composable
private fun PromptEditor(prompt: SavedPrompt?, viewModel: ChatViewModel, onClose: () -> Unit) {
    var title by rememberSaveable { mutableStateOf(prompt?.title.orEmpty()) }
    var text by rememberSaveable { mutableStateOf(prompt?.text.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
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
            onDismissRequest = { if (!saving) onClose() },
            title = { Text(if (prompt == null) "New saved prompt" else "Edit saved prompt") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(title, { title = it.take(80) }, Modifier.fillMaxWidth(),
                        label = { Text("Title") }, singleLine = true, enabled = !saving)
                    OutlinedTextField(text, { text = it.take(ChatViewModel.MAX_PROMPT_CHARS) }, Modifier.fillMaxWidth(),
                        label = { Text("Prompt") }, minLines = 3, maxLines = 6, enabled = !saving)
                    if (prompt != null) {
                        TextButton(onClick = { confirmingDelete = true }, enabled = !saving) {
                            Text("Delete prompt", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        saving = true
                        viewModel.editSavedPrompt(prompt?.id, title, text, onClose) { saving = false; error = it }
                    },
                    enabled = !saving && title.isNotBlank() && text.isNotBlank()
                ) { Text(if (saving) "Saving…" else "Save") }
            },
            dismissButton = { TextButton(onClick = onClose, enabled = !saving) { Text("Cancel") } }
        )
    }
}
