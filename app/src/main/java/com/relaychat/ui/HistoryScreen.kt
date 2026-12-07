package com.relaychat.ui

import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.relaychat.data.Conversation
import com.relaychat.data.MessageSearchHit
import com.relaychat.data.Role
import com.relaychat.data.model
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

private const val MESSAGE_RESULT_LIMIT = 100
private val snippetWhitespace = Regex("\\s+")

@Composable
fun HistoryScreen(
    conversations: List<Conversation>,
    activeId: String?,
    busy: Boolean,
    searchMessages: (String, Int) -> Flow<List<MessageSearchHit>>,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    onAppearance: () -> Unit,
    onNewChat: () -> Unit,
    onOpen: (String) -> Unit,
    onOpenMessage: (String, String) -> Unit,
    onRename: (String, String) -> Unit,
    onSetPinned: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    var search by rememberSaveable { mutableStateOf("") }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    val query = search.trim()
    val titleMatches = if (query.isEmpty()) conversations else conversations.filter {
        it.title.contains(query, ignoreCase = true)
    }
    val messageMatches: List<MessageSearchHit>? = if (query.isEmpty()) emptyList() else key(query) {
        val matches = remember(searchMessages) {
            flow<List<MessageSearchHit>?> {
                delay(180)
                emitAll(searchMessages(query, MESSAGE_RESULT_LIMIT + 1))
            }
        }
        matches.collectAsStateWithLifecycle(initialValue = null).value
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader("Chats", onBack) {
            TextButton(onClick = onSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                ActionLabel(GlyphShape.KEY, "API keys")
            }
        }
        Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onNewChat, enabled = !busy,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    ActionLabel(GlyphShape.PLUS, "New chat")
                }
                OutlinedButton(
                    onClick = onAppearance,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(11.dp),
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.surface, contentColor = colors.onSurface),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    ActionLabel(GlyphShape.APPEARANCE, "Appearance")
                }
            }
            OutlinedTextField(
                value = search,
                onValueChange = { search = it.take(100) },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                label = { Text("Search chats and messages") },
                singleLine = true,
                leadingIcon = { Glyph(GlyphShape.SEARCH, colors.onSurfaceVariant) },
                trailingIcon = if (search.isNotEmpty()) {
                    { GlyphButton(GlyphShape.CLOSE, "Clear search", { search = "" }) }
                } else null,
                shape = RoundedCornerShape(14.dp)
            )
        }
        if (messageMatches == null || (titleMatches.isEmpty() && messageMatches.isEmpty())) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    when {
                        query.isEmpty() -> "Your conversations will appear here."
                        messageMatches == null -> "Searching chats…"
                        else -> "No matching chats or messages."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (messageMatches.isNotEmpty()) {
                    item(key = "messages-heading") { HistoryHeading("Messages") }
                    items(messageMatches.take(MESSAGE_RESULT_LIMIT), key = { "message:" + it.messageId }) { match ->
                        MessageResult(match, query) {
                            focus.clearFocus()
                            onOpenMessage(match.conversationId, match.messageId)
                        }
                    }
                    if (messageMatches.size > MESSAGE_RESULT_LIMIT) {
                        item(key = "message-limit") {
                            Text(
                                "Showing the first $MESSAGE_RESULT_LIMIT messages. Refine your search for more.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                        }
                    }
                }
                if (query.isNotEmpty() && titleMatches.isNotEmpty()) {
                    item(key = "titles-heading") { HistoryHeading("Chat titles") }
                }
                items(titleMatches, key = { it.id }) { chat ->
                    HistoryRow(
                        chat = chat,
                        active = chat.id == activeId,
                        busy = busy,
                        onOpen = {
                            focus.clearFocus()
                            onOpen(chat.id)
                        },
                        onPinToggle = { onSetPinned(chat.id, !chat.pinned) },
                        onRename = { renameId = chat.id },
                        onDelete = { deleteId = chat.id }
                    )
                }
            }
        }
    }

    conversations.firstOrNull { it.id == renameId }?.let { chat ->
        var title by rememberSaveable(chat.id) { mutableStateOf(chat.title) }
        AlertDialog(
            onDismissRequest = { renameId = null },
            title = { Text("Rename chat") },
            text = {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(100) },
                    label = { Text("Chat title") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { onRename(chat.id, title); renameId = null },
                    enabled = title.isNotBlank()
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameId = null }) { Text("Cancel") } }
        )
    }

    conversations.firstOrNull { it.id == deleteId }?.let { chat ->
        AlertDialog(
            onDismissRequest = { deleteId = null },
            title = { Text("Delete this chat?") },
            text = { Text("“${chat.title}” and its messages will be deleted from this device.") },
            confirmButton = {
                TextButton(onClick = { onDelete(chat.id); deleteId = null }, enabled = !busy) {
                    Text("Delete", color = colors.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun HistoryHeading(title: String) {
    Text(
        title, Modifier.padding(top = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium
    )
}

@Composable
private fun MessageResult(match: MessageSearchHit, query: String, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val snippet = buildAnnotatedString {
        if (match.clippedBefore) append("…")
        val start = match.snippet.indexOf(query, ignoreCase = true)
        if (start < 0) {
            append(snippetWhitespace.replace(match.snippet, " "))
        } else {
            val end = start + query.length
            append(snippetWhitespace.replace(match.snippet.substring(0, start), " "))
            withStyle(SpanStyle(background = colors.primaryContainer, color = colors.onPrimaryContainer, fontWeight = FontWeight.Bold)) {
                append(snippetWhitespace.replace(match.snippet.substring(start, end), " "))
            }
            append(snippetWhitespace.replace(match.snippet.substring(end), " "))
        }
        if (match.clippedAfter) append("…")
    }
    Surface(
        onClick = onOpen,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outline),
        shape = RoundedCornerShape(13.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 70.dp).padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(match.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (match.role == Role.USER) "You" else "ChatDeck",
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant
                )
                Text(snippet, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            Glyph(GlyphShape.RIGHT, colors.onSurfaceVariant, 17.dp)
        }
    }
}

@Composable
private fun HistoryRow(
    chat: Conversation,
    active: Boolean,
    busy: Boolean,
    onOpen: () -> Unit,
    onPinToggle: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Surface(
        onClick = onOpen,
        color = if (active) colors.primaryContainer else colors.surface,
        border = BorderStroke(1.dp, if (active) colors.primary else colors.outline),
        shape = RoundedCornerShape(13.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 70.dp).padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(37.dp).background(
                    if (active) colors.surface else colors.surfaceVariant, RoundedCornerShape(11.dp)
                ),
                contentAlignment = Alignment.Center
            ) {
                Glyph(
                    if (chat.pinned) GlyphShape.PIN else GlyphShape.CHAT,
                    colors.primary,
                    18.dp,
                    description = if (chat.pinned) "Pinned chat" else null
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(chat.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                val relativeDate = DateUtils.getRelativeTimeSpanString(
                    chat.updatedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS
                )
                Text(
                    "${chat.model?.label ?: "No model selected"}  ·  $relativeDate",
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
                )
            }
            Box {
                GlyphButton(GlyphShape.MORE, "Chat options", { menu = true })
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (chat.pinned) "Unpin chat" else "Pin chat") },
                        leadingIcon = { Glyph(GlyphShape.PIN, colors.onSurfaceVariant, 18.dp) },
                        onClick = { menu = false; onPinToggle() }
                    )
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(
                        text = { Text("Delete", color = colors.error) },
                        onClick = { menu = false; onDelete() },
                        enabled = !busy
                    )
                }
            }
        }
    }
}
