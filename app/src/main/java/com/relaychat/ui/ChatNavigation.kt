package com.relaychat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.relaychat.data.Message
import com.relaychat.data.decodeAttachments

private val searchWhitespace = Regex("\\s+")

internal data class ChatFindMatch(val message: Message, val start: Int)

internal fun findChatOccurrences(messages: List<Message>, term: String): List<ChatFindMatch> = buildList {
    if (term.isEmpty()) return@buildList
    for (message in messages) {
        var from = 0
        while (from < message.text.length) {
            val hit = message.text.indexOf(term, startIndex = from, ignoreCase = true)
            if (hit < 0) break
            add(ChatFindMatch(message, hit))
            from = hit + term.length
        }
    }
}

@Composable
internal fun ChatFindBar(
    query: String,
    matches: List<ChatFindMatch>,
    matchIndex: Int,
    onQuery: (String) -> Unit,
    onStep: (Int) -> Unit,
    onOutline: (() -> Unit)?,
    onClose: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(requester) {
        requester.requestFocus()
        keyboard?.show()
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                modifier = Modifier.weight(1f).focusRequester(requester),
                label = { Text("Find in chat") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
            )
            GlyphButton(GlyphShape.UP, "Previous match", { onStep(-1) }, enabled = matches.size > 1)
            GlyphButton(GlyphShape.DOWN, "Next match", { onStep(1) }, enabled = matches.size > 1)
            GlyphButton(GlyphShape.CLOSE, "Close find in chat", onClose)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    query.isBlank() -> ""
                    matches.isEmpty() -> "No matches"
                    else -> "Match ${matchIndex + 1} of ${compactNumber(matches.size)}"
                },
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant
            )
            onOutline?.let { TextButton(onClick = it) { Text("Prompt outline") } }
        }
        matches.getOrNull(matchIndex)?.let { (message, hit) ->
            val end = hit + query.trim().length
            val before = (hit - 32).coerceAtLeast(0)
            val after = (end + 48).coerceAtMost(message.text.length)
            val startPreview = if (before > 0 && message.text[before].isLowSurrogate()) before - 1 else before
            val endPreview = if (after < message.text.length && message.text[after].isLowSurrogate()) after + 1 else after
            val excerpt = buildAnnotatedString {
                if (startPreview > 0) append("…")
                append(message.text.substring(startPreview, hit).replace(searchWhitespace, " "))
                withStyle(SpanStyle(color = colors.onPrimaryContainer, background = colors.primaryContainer)) {
                    append(message.text.substring(hit, end).replace(searchWhitespace, " "))
                }
                append(message.text.substring(end, endPreview).replace(searchWhitespace, " "))
                if (endPreview < message.text.length) append("…")
            }
            Text(excerpt, Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall,
                maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
    HorizontalDivider()
}

@Composable
internal fun PromptOutlineDialog(prompts: List<Message>, onSelect: (Message) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Prompt outline") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(prompts, key = { it.id }) { prompt ->
                    val preview = remember(prompt.text, prompt.attachmentData) {
                        prompt.text.take(160).trim().replace(searchWhitespace, " ").ifBlank {
                            runCatching { decodeAttachments(prompt.attachmentData) }.getOrDefault(emptyList())
                                .joinToString { it.name }.ifBlank { "Attachment" }
                        }
                    }
                    TextButton(onClick = { onSelect(prompt) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(preview, Modifier.fillMaxWidth(), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}
