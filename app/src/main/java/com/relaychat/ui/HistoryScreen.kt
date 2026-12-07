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
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.platform.LocalContext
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
import com.relaychat.data.ChatFolders
import com.relaychat.data.AssistantProfile
import com.relaychat.data.AssistantFilter
import com.relaychat.data.Conversation
import com.relaychat.data.model
import com.relaychat.data.MessageSearchHit
import com.relaychat.data.MessageSearchSort
import com.relaychat.data.Role
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

private const val MESSAGE_RESULT_LIMIT = 100
private val snippetWhitespace = Regex("\\s+")

@Composable
fun HistoryScreen(
    conversations: List<Conversation>,
    assistants: List<AssistantProfile>,
    activeId: String?,
    busy: Boolean,
    generatingTitleFor: String?,
    searchMessages: (String, Int, MessageSearchSort, AssistantFilter?) -> Flow<List<MessageSearchHit>>,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    onAppearance: () -> Unit,
    onAssistants: () -> Unit,
    onBackup: () -> Unit,
    onRequestActivity: () -> Unit,
    onActiveTasks: () -> Unit,
    onNewChat: () -> Unit,
    onOpen: (String) -> Unit,
    onOpenMessage: (String, String) -> Unit,
    onRename: (String, String) -> Unit,
    onGenerateTitle: (String) -> Unit,
    onSetPinned: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onDeleteMany: (Set<String>) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val folderStore = remember(context) { ChatFolders(context) }
    var folderState by remember { mutableStateOf(folderStore.load()) }
    fun saveFolders(state: com.relaychat.data.ChatFolderState) { folderState = state; folderStore.save(state) }
    var folderFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var folderEdit by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var moveChat by rememberSaveable { mutableStateOf<String?>(null) }
    var selectMode by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var confirmBulk by remember { mutableStateOf(false) }
    var sortCreated by rememberSaveable { mutableStateOf(false) }
    var folderMenu by remember { mutableStateOf(false) }
    var historyActions by remember { mutableStateOf(false) }
    var assistantFilter by rememberSaveable { mutableStateOf<String?>(null) }
    val assistantId = assistantFilter?.takeUnless(String::isEmpty)
    val assistantsById = remember(assistants) { assistants.associateBy { it.id } }
    val assistantsByChat = remember(conversations, assistantsById) {
        conversations.mapNotNull { chat -> chat.assistantId?.let(assistantsById::get)?.let { chat.id to it } }.toMap()
    }
    val scoped = conversations.filter {
        (folderFilter == null || folderState.assignments[it.id] == folderFilter) &&
            (assistantFilter == null || it.assistantId == assistantId)
    }
    val scopedIds = remember(scoped) { scoped.mapTo(hashSetOf()) { it.id } }
    var search by rememberSaveable { mutableStateOf("") }
    var messageSort by rememberSaveable { mutableStateOf(MessageSearchSort.RELEVANCE) }
    var messageSortOpen by remember { mutableStateOf(false) }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    val query = search.trim()
    val titleMatches = (if (query.isEmpty()) scoped else scoped.filter {
        it.title.contains(query, ignoreCase = true)
    }).sortedWith(compareByDescending<Conversation> { it.pinned }
        .thenByDescending { if (sortCreated) it.createdAt else it.updatedAt }
        .thenBy { it.id })
    val messageMatches: List<MessageSearchHit>? = if (query.isEmpty()) emptyList() else key(query, messageSort, assistantFilter) {
        val matches = remember(searchMessages) {
            flow<List<MessageSearchHit>?> {
                delay(180)
                val filter = assistantFilter?.let { AssistantFilter(assistantId) }
                emitAll(searchMessages(query, MESSAGE_RESULT_LIMIT + 1, messageSort, filter))
            }
        }
        matches.collectAsStateWithLifecycle(initialValue = null).value
    }

    val visibleMessageMatches = messageMatches?.filter { hit -> hit.conversationId in scopedIds }

    Column(Modifier.fillMaxSize()) {
        PageHeader("Chats", onBack) {
            TextButton(onClick = onSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                ActionLabel(GlyphShape.KEY, "Providers")
            }
            Box {
                GlyphButton(GlyphShape.MORE, "Chat tools", { historyActions = true })
                DropdownMenu(expanded = historyActions, onDismissRequest = { historyActions = false }) {
                    DropdownMenuItem(text = { Text("Usage and requests") }, onClick = {
                        historyActions = false
                        onRequestActivity()
                    })
                    DropdownMenuItem(text = { Text("Active tasks") }, onClick = {
                        historyActions = false
                        onActiveTasks()
                    })
                }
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
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onBackup,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) { Text("Back up & restore") }
                OutlinedButton(
                    onClick = onAssistants,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) { ActionLabel(GlyphShape.DECK, "Assistants") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TextButton(onClick = { folderMenu = true }) {
                        Text(folderState.folders.firstOrNull { it.id == folderFilter }?.name ?: "All chats", maxLines = 1)
                    }
                    DropdownMenu(folderMenu, onDismissRequest = { folderMenu = false }) {
                        DropdownMenuItem(text = { Text("All chats") }, onClick = { folderFilter = null; folderMenu = false })
                        folderState.folders.forEach { folder ->
                            DropdownMenuItem(text = { Text(folder.name) }, onClick = { folderFilter = folder.id; folderMenu = false })
                        }
                        DropdownMenuItem(text = { Text("Create folder") }, onClick = { folderMenu = false; folderEdit = "" })
                        folderState.folders.firstOrNull { it.id == folderFilter }?.let { folder ->
                            DropdownMenuItem(text = { Text("Rename folder") }, onClick = { folderMenu = false; folderEdit = folder.id })
                            DropdownMenuItem(text = { Text("Delete folder") }, onClick = { folderMenu = false; deleteFolder = folder.id })
                        }
                    }
                }
                if (conversations.any { it.createdAt != null }) {
                    TextButton(onClick = { sortCreated = !sortCreated }) { Text(if (sortCreated) "Created" else "Updated") }
                }
                TextButton(onClick = { selectMode = !selectMode; selected = emptySet() }) { Text(if (selectMode) "Cancel" else "Select") }
            }
            if (assistants.isNotEmpty()) {
                val selectedAssistant = assistantId?.let(assistantsById::get)
                val current = selectedAssistant?.name ?: if (assistantFilter == "") "No assistant" else "All assistants"
                SettingChoice("Filter by assistant", current, listOf("All assistants" to null, "No assistant" to "") +
                    assistants.map { (if (it.archived) "${it.name} (archived)" else it.name) to it.id }) {
                    assistantFilter = it
                }
            }
            if (selectMode) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { selected = selected + titleMatches.map { it.id } }) { Text("Select visible") }
                    TextButton(onClick = { confirmBulk = true }, enabled = selected.isNotEmpty() && !busy) { Text("Delete (${selected.size})", color = colors.error) }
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
            if (query.isNotEmpty()) {
                Box {
                    TextButton(onClick = { messageSortOpen = true }) {
                        Text("Message order (${messageSort.label})")
                    }
                    DropdownMenu(expanded = messageSortOpen, onDismissRequest = { messageSortOpen = false }) {
                        for (sort in MessageSearchSort.entries) {
                            DropdownMenuItem(text = { Text(sort.label) }, onClick = {
                                messageSort = sort
                                messageSortOpen = false
                            })
                        }
                    }
                }
            }
        }
        if (visibleMessageMatches == null || (titleMatches.isEmpty() && visibleMessageMatches.isEmpty())) {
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
                if (visibleMessageMatches.isNotEmpty()) {
                    item(key = "messages-heading") { HistoryHeading("Messages") }
                    items(visibleMessageMatches.take(MESSAGE_RESULT_LIMIT), key = { "message:" + it.messageId }) { match ->
                        MessageResult(match, query, assistantsByChat[match.conversationId]?.name) {
                            focus.clearFocus()
                            onOpenMessage(match.conversationId, match.messageId)
                        }
                    }
                    if (visibleMessageMatches.size > MESSAGE_RESULT_LIMIT) {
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
                        assistant = assistantsByChat[chat.id],
                        active = chat.id == activeId,
                        busy = busy,
                        onOpen = {
                            if (selectMode) selected = if (chat.id in selected) selected - chat.id else selected + chat.id
                            else { focus.clearFocus(); onOpen(chat.id) }
                        },
                        selected = selectMode && chat.id in selected,
                        selectMode = selectMode,
                        onMove = { moveChat = chat.id },
                        onPinToggle = { onSetPinned(chat.id, !chat.pinned) },
                        onRename = { renameId = chat.id },
                        generatingTitle = generatingTitleFor == chat.id,
                        onGenerateTitle = ({ onGenerateTitle(chat.id) }).takeIf { !busy && generatingTitleFor == null },
                        onDelete = { deleteId = chat.id }
                    )
                }
            }
        }
    }

    if (folderEdit != null) {
        val original = folderState.folders.firstOrNull { it.id == folderEdit }
        var name by rememberSaveable(folderEdit) { mutableStateOf(original?.name ?: "") }
        AlertDialog(onDismissRequest = { folderEdit = null }, title = { Text(if (original == null) "Create folder" else "Rename folder") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(100) }, label = { Text("Folder name") }, singleLine = true) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = {
                val folder = original?.copy(name = name.trim()) ?: ChatFolders.newFolder(name)
                saveFolders(folderState.copy(folders = if (original == null) folderState.folders + folder else folderState.folders.map { if (it.id == folder.id) folder else it }))
                folderEdit = null
            }) { Text("Save") } }, dismissButton = { TextButton(onClick = { folderEdit = null }) { Text("Cancel") } })
    }
    folderState.folders.firstOrNull { it.id == deleteFolder }?.let { folder ->
        AlertDialog(onDismissRequest = { deleteFolder = null }, title = { Text("Delete folder?") },
            text = { Text("Chats in ${folder.name} will remain in All chats.") },
            confirmButton = { TextButton(onClick = {
                saveFolders(folderState.copy(folders = folderState.folders.filterNot { it.id == folder.id }, assignments = folderState.assignments.filterValues { it != folder.id }))
                if (folderFilter == folder.id) folderFilter = null
                deleteFolder = null
            }) { Text("Delete", color = colors.error) } }, dismissButton = { TextButton(onClick = { deleteFolder = null }) { Text("Cancel") } })
    }
    moveChat?.let { chatId ->
        AlertDialog(onDismissRequest = { moveChat = null }, title = { Text("Move chat") }, text = {
            Column {
                TextButton(onClick = { saveFolders(folderState.copy(assignments = folderState.assignments - chatId)); moveChat = null }) { Text("No folder") }
                folderState.folders.forEach { folder ->
                    TextButton(onClick = { saveFolders(folderState.copy(assignments = folderState.assignments + (chatId to folder.id))); moveChat = null }) { Text(folder.name) }
                }
                if (folderState.folders.isEmpty()) Text("Create a folder first.")
            }
        }, confirmButton = {}, dismissButton = { TextButton(onClick = { moveChat = null }) { Text("Cancel") } })
    }
    if (confirmBulk) {
        AlertDialog(onDismissRequest = { confirmBulk = false }, title = { Text("Delete ${selected.size} chats?") },
            text = { Text("The selected chats and their messages will be deleted from this device.") },
            confirmButton = { TextButton(enabled = !busy && selected.isNotEmpty(), onClick = { onDeleteMany(selected); selected = emptySet(); selectMode = false; confirmBulk = false }) { Text("Delete", color = colors.error) } },
            dismissButton = { TextButton(onClick = { confirmBulk = false }) { Text("Cancel") } })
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

private val MessageSearchSort.label: String
    get() = when (this) {
        MessageSearchSort.RELEVANCE -> "Relevance"
        MessageSearchSort.NEWEST -> "Newest first"
        MessageSearchSort.OLDEST -> "Oldest first"
    }

@Composable
private fun HistoryHeading(title: String) {
    Text(
        title, Modifier.padding(top = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium
    )
}

@Composable
private fun MessageResult(match: MessageSearchHit, query: String, assistantName: String?, onOpen: () -> Unit) {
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
                    if (match.role == Role.USER) "You" else assistantName ?: "ChatDeck",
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
    assistant: AssistantProfile?,
    active: Boolean,
    busy: Boolean,
    onOpen: () -> Unit,
    selected: Boolean,
    selectMode: Boolean,
    onMove: () -> Unit,
    onPinToggle: () -> Unit,
    onRename: () -> Unit,
    generatingTitle: Boolean,
    onGenerateTitle: (() -> Unit)?,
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
            if (selectMode) Checkbox(checked = selected, onCheckedChange = { onOpen() })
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
                val modelLabel = when {
                    assistant != null && !chat.assistantModelOverride -> assistant.modelLabel
                    chat.customProviderId != null -> chat.modelLabel
                    else -> chat.model?.label ?: "No model selected"
                }
                Text(
                    listOfNotNull(assistant?.name, modelLabel, relativeDate).joinToString("  ·  "),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
                )
            }
            if (!selectMode) Box {
                GlyphButton(GlyphShape.MORE, "Chat options", { menu = true })
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (chat.pinned) "Unpin chat" else "Pin chat") },
                        leadingIcon = { Glyph(GlyphShape.PIN, colors.onSurfaceVariant, 18.dp) },
                        onClick = { menu = false; onPinToggle() }
                    )
                    DropdownMenuItem(text = { Text("Move to folder") }, onClick = { menu = false; onMove() })
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(
                        text = { Text(if (generatingTitle) "Generating title…" else "Generate title") },
                        enabled = onGenerateTitle != null,
                        onClick = { menu = false; onGenerateTitle?.invoke() }
                    )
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
