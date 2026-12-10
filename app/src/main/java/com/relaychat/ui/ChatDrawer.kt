package com.relaychat.ui

import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.relaychat.data.ChatFolderState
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
fun ChatDrawer(
    conversations: List<Conversation>,
    assistants: List<AssistantProfile>,
    activeId: String?,
    busy: Boolean,
    generatingTitleFor: String?,
    searchMessages: (String, Int, MessageSearchSort, AssistantFilter?, Set<String>?, Boolean) -> Flow<List<MessageSearchHit>>,
    onClose: () -> Unit,
    onSettings: () -> Unit,
    onBookmarks: () -> Unit,
    onScheduledPrompts: () -> Unit,
    onImages: () -> Unit,
    onNewChat: () -> Unit,
    onNewPrivateChat: (() -> Unit)?,
    onOpen: (String) -> Unit,
    onOpenMessage: (String, String) -> Unit,
    onRename: (String, String) -> Unit,
    onGenerateTitle: (String) -> Unit,
    onSetPinned: (String, Boolean) -> Unit,
    onSetArchived: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onDeleteMany: (Set<String>) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val density = LocalDensity.current
    val keyboardVisible = WindowInsets.ime.getBottom(density) > 0
    val compactWidth = LocalConfiguration.current.screenWidthDp / density.fontScale < 280
    val context = LocalContext.current
    val folderStore = remember(context) { ChatFolders(context) }
    val folderState by remember(folderStore) { folderStore.observe() }
        .collectAsStateWithLifecycle(initialValue = remember(folderStore) { folderStore.load() })
    fun saveFolders(transform: (ChatFolderState) -> ChatFolderState) {
        folderStore.update(transform)
    }
    var folderFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var folderEdit by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var moveChat by rememberSaveable { mutableStateOf<String?>(null) }
    var selectMode by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var pendingBulkDelete by remember { mutableStateOf<Set<String>?>(null) }
    var sortCreated by rememberSaveable { mutableStateOf(false) }
    var folderMenu by remember { mutableStateOf(false) }
    var historyActions by remember { mutableStateOf(false) }
    var choosingAssistant by remember { mutableStateOf(false) }
    var assistantFilter by rememberSaveable { mutableStateOf<String?>(null) }
    val assistantId = assistantFilter?.takeUnless(String::isEmpty)
    val assistantsById = remember(assistants) { assistants.associateBy { it.id } }
    val assistantsByChat = remember(conversations, assistantsById) {
        conversations.mapNotNull { chat -> chat.assistantId?.let(assistantsById::get)?.let { chat.id to it } }.toMap()
    }
    val scoped = conversations.filter {
        it.archived == showArchived &&
        (folderFilter == null || folderState.assignments[it.id] == folderFilter) &&
            (assistantFilter == null || it.assistantId == assistantId)
    }
    val folderChatIds = remember(folderFilter, folderState) {
        folderFilter?.let { folder -> folderState.assignments.filterValues { it == folder }.keys }
    }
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
    val matchingTitleIds = titleMatches.mapTo(hashSetOf()) { it.id }
    val visibleSelectedIds = selected.intersect(matchingTitleIds)
    LaunchedEffect(matchingTitleIds) { selected = selected.intersect(matchingTitleIds) }
    val messageMatches: List<MessageSearchHit>? = if (query.isEmpty() || selectMode) emptyList() else key(query, messageSort, assistantFilter, folderChatIds, showArchived) {
        val matches = remember(searchMessages) {
            flow<List<MessageSearchHit>?> {
                delay(180)
                val filter = assistantFilter?.let { AssistantFilter(assistantId) }
                emitAll(searchMessages(query, MESSAGE_RESULT_LIMIT + 1, messageSort, filter, folderChatIds, showArchived))
            }
        }
        matches.collectAsStateWithLifecycle(initialValue = null).value
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        if (!keyboardVisible) {
            Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BrandMark(32.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    "Chats", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge
                )
                GlyphButton(GlyphShape.CLOSE, "Close chat history", onClose)
            }
        }
        Column(Modifier.padding(horizontal = 14.dp)) {
            if (!keyboardVisible) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { focus.clearFocus(); onNewChat() },
                        enabled = !busy,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.medium
                    ) {
                        ActionLabel(GlyphShape.PLUS, "New chat")
                    }
                    Surface(shape = MaterialTheme.shapes.medium, color = colors.primaryContainer) {
                        GlyphButton(
                            GlyphShape.LOCK, "New private chat", { focus.clearFocus(); onNewPrivateChat?.invoke() },
                            enabled = onNewPrivateChat != null, tint = colors.onPrimaryContainer
                        )
                    }
                }
            }
            OutlinedTextField(
                value = search,
                onValueChange = { search = it.take(100) },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                label = {
                    Text(when {
                        showArchived -> "Search archive"
                        keyboardVisible || compactWidth -> "Search history"
                        else -> "Search chats and messages"
                    },
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                leadingIcon = { Glyph(GlyphShape.SEARCH, colors.onSurfaceVariant) },
                trailingIcon = if (search.isNotEmpty()) {
                    { GlyphButton(GlyphShape.CLOSE, "Clear search", { search = "" }) }
                } else null,
                shape = MaterialTheme.shapes.medium
            )
            if (!keyboardVisible) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        TextButton(onClick = { folderMenu = true }) {
                            Text(
                                if (showArchived) "Archived" else folderState.folders.firstOrNull { it.id == folderFilter }?.name ?: "All chats",
                                modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.width(4.dp))
                            Glyph(GlyphShape.DOWN, colors.onSurfaceVariant, 14.dp)
                        }
                        DropdownMenu(folderMenu, onDismissRequest = { folderMenu = false }) {
                            ActionMenuItem(GlyphShape.CHAT, "All chats", onClick = {
                                showArchived = false; folderFilter = null; folderMenu = false
                            })
                            DropdownMenuItem(text = { Text("Archived") }, onClick = {
                                showArchived = true; folderFilter = null; folderMenu = false
                            }, leadingIcon = { Glyph(GlyphShape.ARCHIVE, colors.onSurfaceVariant, 18.dp) })
                            HorizontalDivider()
                            folderState.folders.forEach { folder ->
                                ActionMenuItem(GlyphShape.FOLDER, folder.name, onClick = {
                                    showArchived = false; folderFilter = folder.id; folderMenu = false
                                })
                            }
                            ActionMenuItem(GlyphShape.PLUS, "Create folder", onClick = { folderMenu = false; folderEdit = "" })
                            folderState.folders.firstOrNull { it.id == folderFilter }?.let { folder ->
                                ActionMenuItem(GlyphShape.EDIT, "Rename folder", onClick = { folderMenu = false; folderEdit = folder.id })
                                ActionMenuItem(GlyphShape.DELETE, "Delete folder", onClick = { folderMenu = false; deleteFolder = folder.id })
                            }
                        }
                    }
                    if (selectMode) {
                        TextButton(onClick = { selectMode = false; selected = emptySet() }) { Text("Cancel") }
                    } else {
                        Box {
                            GlyphButton(
                                GlyphShape.MORE, "History options", { historyActions = true },
                                tint = if (assistantFilter == null) colors.onSurfaceVariant else colors.primary
                            )
                            DropdownMenu(
                                expanded = historyActions,
                                onDismissRequest = { historyActions = false; choosingAssistant = false }
                            ) {
                                if (choosingAssistant) {
                                    val filters = listOf("All assistants" to null, "No assistant" to "") +
                                        assistants.map { (if (it.archived) "${it.name} (archived)" else it.name) to it.id }
                                    filters.forEach { (name, id) ->
                                        DropdownMenuItem(
                                            text = { Text(name) },
                                            trailingIcon = if (assistantFilter == id) {
                                                { Glyph(GlyphShape.CHECK, colors.primary, 16.dp) }
                                            } else null,
                                            onClick = {
                                                assistantFilter = id
                                                historyActions = false
                                                choosingAssistant = false
                                            }
                                        )
                                    }
                                } else {
                                    if (assistants.isNotEmpty()) {
                                        DropdownMenuItem(
                                            text = { Text("Filter by assistant") },
                                            trailingIcon = { Glyph(GlyphShape.RIGHT, colors.onSurfaceVariant, 16.dp) },
                                            onClick = { choosingAssistant = true }
                                        )
                                    }
                                    if (conversations.any { it.createdAt != null }) {
                                        DropdownMenuItem(
                                            text = { Text(if (sortCreated) "Sort by last updated" else "Sort by date created") },
                                            onClick = { sortCreated = !sortCreated; historyActions = false }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Select chats") },
                                        enabled = titleMatches.isNotEmpty(),
                                        onClick = { historyActions = false; selectMode = true }
                                    )
                                }
                            }
                        }
                    }
                }
                if (assistantFilter != null) {
                    val filterName = if (assistantId == null) "No assistant" else assistantsById[assistantId]?.name ?: "Unavailable assistant"
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Assistant: $filterName", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        GlyphButton(GlyphShape.CLOSE, "Clear assistant filter", { assistantFilter = null })
                    }
                }
                if (selectMode) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { selected = matchingTitleIds }, enabled = matchingTitleIds.isNotEmpty()) { Text("Select matches") }
                        TextButton(
                            onClick = { pendingBulkDelete = visibleSelectedIds },
                            enabled = visibleSelectedIds.isNotEmpty() && !busy
                        ) { Text("Delete (${visibleSelectedIds.size})", color = colors.error) }
                    }
                }
                if (query.isNotEmpty() && !selectMode) {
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
        }
        if (titleMatches.isEmpty() && messageMatches.isNullOrEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                ) {
                    Text(
                        when {
                            query.isEmpty() && showArchived && conversations.none { it.archived } -> "No archived chats."
                            query.isEmpty() && !showArchived && conversations.none { !it.archived } -> "No chats yet."
                            query.isEmpty() -> if (folderFilter != null) "No chats match in this folder." else "No chats match these filters."
                            messageMatches == null -> "Searching chats…"
                            selectMode -> "No matching chat titles."
                            folderFilter != null -> "No matches in this folder."
                            else -> "No matching chats or messages."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant
                    )
                    if (messageMatches != null && (search.isNotEmpty() || folderFilter != null || assistantFilter != null)) {
                        TextButton(onClick = { search = ""; folderFilter = null; assistantFilter = null }) {
                            Text("Clear search and filters")
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                if (!messageMatches.isNullOrEmpty()) {
                    item(key = "messages-heading") { HistoryHeading("Messages") }
                    items(messageMatches.take(MESSAGE_RESULT_LIMIT), key = { "message:" + it.messageId }) { match ->
                        MessageResult(match, query, assistantsByChat[match.conversationId]?.name) {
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
                        modifier = Modifier.animateItem(),
                        chat = chat,
                        assistant = assistantsByChat[chat.id],
                        active = chat.id == activeId,
                        busy = busy,
                        onOpen = {
                            if (selectMode) selected = if (chat.id in visibleSelectedIds) visibleSelectedIds - chat.id else visibleSelectedIds + chat.id
                            else { focus.clearFocus(); onOpen(chat.id) }
                        },
                        checked = selectMode && chat.id in visibleSelectedIds,
                        selectMode = selectMode,
                        onMove = { moveChat = chat.id },
                        onPinToggle = { onSetPinned(chat.id, !chat.pinned) },
                        onArchiveToggle = { onSetArchived(chat.id, !chat.archived) },
                        onRename = { renameId = chat.id },
                        generatingTitle = generatingTitleFor == chat.id,
                        onGenerateTitle = ({ onGenerateTitle(chat.id) }).takeIf { !busy && generatingTitleFor == null },
                        onDelete = { deleteId = chat.id }
                    )
                }
            }
        }
        if (!keyboardVisible) {
            Surface(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 8.dp),
                shape = MaterialTheme.shapes.large, color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outlineVariant), shadowElevation = 3.dp
            ) {
                Column(Modifier.padding(4.dp)) {
                    Row(Modifier.fillMaxWidth()) {
                        DrawerDestination(GlyphShape.IMAGE, "Images", compactWidth, Modifier.weight(1f)) { focus.clearFocus(); onImages() }
                        DrawerDestination(GlyphShape.CALENDAR, "Schedules", compactWidth, Modifier.weight(1f), "Scheduled prompts") {
                            focus.clearFocus(); onScheduledPrompts()
                        }
                    }
                    Row(Modifier.fillMaxWidth()) {
                        DrawerDestination(GlyphShape.BOOKMARK, "Bookmarks", compactWidth, Modifier.weight(1f)) { focus.clearFocus(); onBookmarks() }
                        DrawerDestination(GlyphShape.SETTINGS, "Settings", compactWidth, Modifier.weight(1f)) { focus.clearFocus(); onSettings() }
                    }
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
                saveFolders { current ->
                    val updated = if (original == null) current.folders + folder
                    else current.folders.map { if (it.id == folder.id) folder else it }
                    current.copy(folders = updated)
                }
                folderEdit = null
            }) { Text("Save") } }, dismissButton = { TextButton(onClick = { folderEdit = null }) { Text("Cancel") } })
    }
    folderState.folders.firstOrNull { it.id == deleteFolder }?.let { folder ->
        AlertDialog(onDismissRequest = { deleteFolder = null }, title = { Text("Delete folder?") },
            text = { Text("Chats in ${folder.name} will remain in All chats.") },
            confirmButton = { TextButton(onClick = {
                saveFolders { current ->
                    current.copy(
                        folders = current.folders.filterNot { it.id == folder.id },
                        assignments = current.assignments.filterValues { it != folder.id }
                    )
                }
                if (folderFilter == folder.id) folderFilter = null
                deleteFolder = null
            }) { Text("Delete", color = colors.error) } }, dismissButton = { TextButton(onClick = { deleteFolder = null }) { Text("Cancel") } })
    }
    moveChat?.let { chatId ->
        AlertDialog(onDismissRequest = { moveChat = null }, title = { Text("Move chat") }, text = {
            Column {
                TextButton(onClick = {
                    saveFolders { current -> current.copy(assignments = current.assignments - chatId) }
                    moveChat = null
                }) { Text("No folder") }
                folderState.folders.forEach { folder ->
                    TextButton(onClick = {
                        saveFolders { current ->
                            if (current.folders.none { it.id == folder.id }) current
                            else current.copy(assignments = current.assignments + (chatId to folder.id))
                        }
                        moveChat = null
                    }) { Text(folder.name) }
                }
                if (folderState.folders.isEmpty()) Text("Create a folder first.")
            }
        }, confirmButton = {}, dismissButton = { TextButton(onClick = { moveChat = null }) { Text("Cancel") } })
    }
    pendingBulkDelete?.let { requested ->
        val chatsToDelete = titleMatches.filter { it.id in requested }
        AlertDialog(
            onDismissRequest = { pendingBulkDelete = null },
            title = { Text("Delete ${chatsToDelete.size} chats?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("These chats and their messages will be deleted from this device.")
                    LazyColumn(Modifier.heightIn(max = 160.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(chatsToDelete, key = { it.id }) { Text(it.title) }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && chatsToDelete.isNotEmpty(), onClick = {
                    onDeleteMany(chatsToDelete.mapTo(hashSetOf()) { it.id })
                    selected = emptySet()
                    selectMode = false
                    pendingBulkDelete = null
                }) { Text("Delete", color = colors.error) }
            },
            dismissButton = { TextButton(onClick = { pendingBulkDelete = null }) { Text("Cancel") } }
        )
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
    modifier: Modifier,
    chat: Conversation,
    assistant: AssistantProfile?,
    active: Boolean,
    busy: Boolean,
    onOpen: () -> Unit,
    checked: Boolean,
    selectMode: Boolean,
    onMove: () -> Unit,
    onPinToggle: () -> Unit,
    onArchiveToggle: () -> Unit,
    onRename: () -> Unit,
    generatingTitle: Boolean,
    onGenerateTitle: (() -> Unit)?,
    onDelete: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Surface(
        onClick = onOpen,
        modifier = modifier.semantics { selected = if (selectMode) checked else active },
        color = if (active) colors.primaryContainer else Color.Transparent,
        shape = RoundedCornerShape(11.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selectMode) Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(end = 8.dp))
            Glyph(
                if (chat.pinned) GlyphShape.PIN else GlyphShape.CHAT,
                if (active || chat.pinned) colors.primary else colors.onSurfaceVariant,
                17.dp,
                description = if (chat.pinned) "Pinned chat" else null
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(chat.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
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
                GlyphButton(GlyphShape.MORE, "Options for ${chat.title}", { menu = true })
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (chat.pinned) "Unpin chat" else "Pin chat") },
                        leadingIcon = { Glyph(GlyphShape.PIN, colors.onSurfaceVariant, 18.dp) },
                        onClick = { menu = false; onPinToggle() }
                    )
                    ActionMenuItem(GlyphShape.FOLDER, "Move to folder", onClick = { menu = false; onMove() })
                    DropdownMenuItem(
                        text = { Text(if (chat.archived) "Restore to chats" else "Archive") },
                        leadingIcon = { Glyph(if (chat.archived) GlyphShape.RETRY else GlyphShape.ARCHIVE, colors.onSurfaceVariant, 18.dp) },
                        onClick = { menu = false; onArchiveToggle() }
                    )
                    ActionMenuItem(GlyphShape.EDIT, "Rename", onClick = { menu = false; onRename() })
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

@Composable
private fun DrawerDestination(
    icon: GlyphShape,
    label: String,
    stacked: Boolean,
    modifier: Modifier = Modifier,
    description: String = label,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val contents: @Composable () -> Unit = {
        Glyph(icon, colors.primary, 17.dp)
        Text(
            label,
            Modifier.clearAndSetSemantics { contentDescription = description },
            style = if (stacked) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
            color = colors.onSurface,
            textAlign = if (stacked) TextAlign.Center else TextAlign.Start
        )
    }
    TextButton(
        onClick = onClick, modifier = modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = if (stacked) 4.dp else 8.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.medium
    ) {
        if (stacked) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) { contents() }
        } else {
            Row(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) { contents() }
        }
    }
}
