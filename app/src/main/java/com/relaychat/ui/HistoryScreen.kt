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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.relaychat.data.Conversation

@Composable
fun HistoryScreen(
    conversations: List<Conversation>,
    activeId: String?,
    busy: Boolean,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    onAppearance: () -> Unit,
    onNewChat: () -> Unit,
    onOpen: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var search by rememberSaveable { mutableStateOf("") }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    val results = conversations.filter { it.title.contains(search.trim(), ignoreCase = true) }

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
                label = { Text("Search chats") },
                singleLine = true,
                leadingIcon = { Glyph(GlyphShape.SEARCH, colors.onSurfaceVariant) },
                trailingIcon = if (search.isNotEmpty()) {
                    { GlyphButton(GlyphShape.CLOSE, "Clear search", { search = "" }) }
                } else null,
                shape = RoundedCornerShape(14.dp)
            )
        }
        if (results.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    if (search.isBlank()) "Your conversations will appear here." else "No chats match your search.",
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
                items(results, key = { it.id }) { chat ->
                    HistoryRow(chat, chat.id == activeId, busy, { onOpen(chat.id) }, {
                        renameId = chat.id
                    }, { deleteId = chat.id })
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
private fun HistoryRow(
    chat: Conversation,
    active: Boolean,
    busy: Boolean,
    onOpen: () -> Unit,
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
            ) { Glyph(GlyphShape.CHAT, colors.primary, 18.dp) }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(chat.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                val relativeDate = DateUtils.getRelativeTimeSpanString(
                    chat.updatedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS
                )
                Text(
                    "${chat.modelLabel}  ·  $relativeDate",
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
                )
            }
            Box {
                GlyphButton(GlyphShape.MORE, "Chat options", { menu = true })
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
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
