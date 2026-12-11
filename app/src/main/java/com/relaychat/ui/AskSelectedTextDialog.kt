package com.relaychat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.relaychat.ChatViewModel
import com.relaychat.R
import com.relaychat.data.SavedPrompt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AskSelectedTextDialog(viewModel: ChatViewModel, savedPrompts: List<SavedPrompt>) {
    val request = viewModel.selectedTextInput ?: return
    key(request) {
        val session = viewModel.privateChat
        val model = if (request.privateChatId == null) viewModel.draftModel
            else session?.takeIf { it.id == request.privateChatId }?.let(viewModel::modelFor)
        var error by remember { mutableStateOf<String?>(null) }
        val applyAction: (String) -> Unit = { instruction ->
            error = if (request.applyAction(instruction)) null else "Shorten the text to make room for this action."
            request.choosingSavedAction = false
        }
        if (request.choosingSavedAction) {
            SavedPromptPicker(
                prompts = savedPrompts,
                onUse = applyAction,
                onManage = null,
                onDismiss = { request.choosingSavedAction = false },
                useLabel = "Use action",
                privateChat = request.privateChatId != null
            )
        } else {
            AlertDialog(
                onDismissRequest = { viewModel.dismissSelectedText(request) },
                title = { Text(stringResource(R.string.ask_chatdeck)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { applyAction("Summarize the following text.") }) { Text("Summarize") }
                            if (savedPrompts.isNotEmpty()) {
                                TextButton(onClick = { request.choosingSavedAction = true }) { Text("Saved action") }
                            }
                        }
                        if (request.skippedLaterSelection) Text("Finish this draft, then select the other text again.")
                        if (request.clipped) Text("The selection was shortened to fit the chat draft limit.")
                        OutlinedTextField(
                            value = request.reviewText,
                            onValueChange = { value ->
                                if (value.length <= ChatViewModel.MAX_PROMPT_CHARS) {
                                    request.reviewText = value
                                    error = null
                                } else error = "Shorten the text to ${ChatViewModel.MAX_PROMPT_CHARS} characters."
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Draft text") },
                            minLines = 3,
                            maxLines = 8,
                            isError = error != null,
                            supportingText = if (error != null) ({ Text(error.orEmpty()) }) else null
                        )
                        val destination = if (request.privateChatId == null) "New chat draft" else "Current private draft"
                        val modelLabel = model?.let { "${it.provider.label} · ${it.label}" } ?: "Choose a model in the composer"
                        Text("$destination\n$modelLabel", style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { error = viewModel.addSelectedTextToDraft(request) },
                        enabled = request.reviewText.isNotBlank()
                    ) { Text("Add to draft") }
                },
                dismissButton = { TextButton(onClick = { viewModel.dismissSelectedText(request) }) { Text("Cancel") } }
            )
        }
    }
}
