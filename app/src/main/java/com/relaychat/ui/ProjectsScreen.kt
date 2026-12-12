package com.relaychat.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel as composeViewModel
import com.relaychat.ChatViewModel
import com.relaychat.data.ChatFolder
import com.relaychat.data.ChatFolderState
import com.relaychat.data.ChatFolders
import com.relaychat.data.ChatProject
import com.relaychat.data.Conversation
import com.relaychat.data.MAX_PROJECT_CONTEXT_CHARS
import com.relaychat.data.MAX_PROJECT_FILES
import com.relaychat.data.MAX_PROJECT_INSTRUCTIONS
import com.relaychat.data.ModelModality
import com.relaychat.data.ProjectModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Keep extracted documents out of the activity's saved-state bundle.
internal class ProjectEditorState : ViewModel() {
    var draft by mutableStateOf<ProjectDraft?>(null)
}

internal class ProjectDraft(val folder: ChatFolder) {
    private val original = requireNotNull(folder.project)
    val name = mutableStateOf(folder.name)
    val instructions = mutableStateOf(original.instructions)
    val model = mutableStateOf(original.model)
    val files = mutableStateOf(original.files)
}

@Composable
internal fun ProjectsScreen(
    viewModel: ChatViewModel,
    folders: ChatFolderState,
    conversations: List<Conversation>,
    onBack: () -> Unit,
    onProviders: () -> Unit,
    onOpenChat: (String) -> Unit,
    onNewChat: (String) -> Unit
) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val editor = composeViewModel<ProjectEditorState>()
    var addChat by remember { mutableStateOf(false) }
    val selected = folders.folders.firstOrNull { it.id == selectedId && it.project != null }
    val edited = editor.draft
    BackHandler(enabled = selected != null && edited == null && !addChat) { selectedId = null }
    if (edited != null) {
        ProjectEditor(viewModel, edited, onProviders, onBack = { editor.draft = null }, onSaved = {
            selectedId = it.id
            editor.draft = null
        })
        return
    }
    val activeChats = remember(conversations) { conversations.filterNot(Conversation::archived) }
    val list = if (selected == null) emptyList() else activeChats.filter { folders.assignments[it.id] == selected.id }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (selected == null) {
            PageHeader("Projects", onBack) {
                TextButton(onClick = {
                    editor.draft = ProjectDraft(ChatFolders.newFolder("").copy(project = ChatProject()))
                }) { Text("New project") }
            }
        } else {
            PageHeader(selected.name, { selectedId = null }) {
                TextButton(onClick = { editor.draft = ProjectDraft(selected) }) { Text("Edit project") }
            }
        }
        LazyColumn(
            Modifier.widthIn(max = 640.dp).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (selected == null) {
                val projects = folders.folders.filter { it.project != null }
                if (projects.isEmpty()) item {
                    Text("Keep chats, files, and instructions together in a project.", style = MaterialTheme.typography.bodyMedium)
                }
                items(projects, key = ChatFolder::id) { folder ->
                    ListItem(
                        headlineContent = { Text(folder.name) },
                        supportingContent = { Text("${folder.project?.files?.size ?: 0} shared files") },
                        modifier = Modifier.clickable { selectedId = folder.id }
                    )
                }
            } else {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onNewChat(selected.id) }, enabled = viewModel.ready && !viewModel.busy && !viewModel.importingAttachment) {
                            Text("New project chat")
                        }
                        TextButton(onClick = { addChat = true }, enabled = !viewModel.busy) { Text("Add existing chat") }
                    }
                }
                if (list.isEmpty()) item { SettingsStatus("No chats in this project") }
                items(list, key = Conversation::id) { chat ->
                    ListItem(
                        headlineContent = { Text(chat.title) },
                        supportingContent = { Text(chat.modelLabel) },
                        modifier = Modifier.clickable { onOpenChat(chat.id) }
                    )
                }
            }
        }
    }
    if (addChat && selected != null) AlertDialog(
        onDismissRequest = { addChat = false },
        title = { Text("Move a chat to ${selected.name}") },
        text = {
            LazyColumn(Modifier.heightIn(max = 350.dp)) {
                val otherChats = activeChats.filterNot { folders.assignments[it.id] == selected.id }
                if (otherChats.isEmpty()) item { Text("No other saved chats") }
                items(otherChats, key = Conversation::id) { chat ->
                    ListItem(headlineContent = { Text(chat.title) }, modifier = Modifier.clickable {
                        viewModel.assignProjectChat(chat.id, selected.id)
                        addChat = false
                    })
                }
            }
        },
        confirmButton = { TextButton(onClick = { addChat = false }) { Text("Close") } }
    )
}

@Composable
private fun ProjectEditor(
    viewModel: ChatViewModel, draft: ProjectDraft, onProviders: () -> Unit,
    onBack: () -> Unit, onSaved: (ChatFolder) -> Unit
) {
    val folder = draft.folder
    var name by draft.name
    var instructions by draft.instructions
    var model by draft.model
    var files by draft.files
    var pickingModel by rememberSaveable { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !importing) {
            importing = true
            error = null
            scope.launch {
                try {
                    val imported = viewModel.importProjectFile(uri)
                    if (files.sumOf { it.text.length } + imported.text.length > MAX_PROJECT_CONTEXT_CHARS) {
                        error = "Shared project files can contain up to 24,000 characters total."
                    } else files = files + imported
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = failure.message ?: "Could not read this document."
                } finally {
                    importing = false
                }
            }
        }
    }
    if (pickingModel) {
        BackHandler { pickingModel = false }
        ModelPicker(
            viewModel, model?.let(viewModel::modelForProject), branching = false,
            onDismiss = { pickingModel = false }, onSettings = onProviders,
            requiredInputs = setOf(ModelModality.TEXT), needsTextReply = true,
            onSelect = { selected ->
                model = ProjectModel(selected.provider.name, selected.id, selected.label.take(240))
                pickingModel = false
            }
        )
        return
    }
    BackHandler(enabled = !importing) { onBack() }
    val updated = folder.copy(name = name.trim(), project = ChatProject(instructions.trim(), model, files))
    SettingsForm(
        if (folder.name.isBlank()) "New project" else "Edit project",
        onBack, changed = updated != folder, saving = importing,
        onSave = {
            if (updated.name.isBlank() || updated.name.any(Char::isISOControl)) error = "Enter a project name."
            else try {
                viewModel.saveProject(updated)
                onSaved(updated)
            } catch (_: IllegalArgumentException) {
                error = "Check the project name, model, and shared files."
            }
        }
    ) {
        OutlinedTextField(name, { name = it.take(80); error = null }, Modifier.fillMaxWidth(),
            label = { Text("Project name") }, singleLine = true)
        OutlinedTextField(instructions, { instructions = it.filterNot { char -> char == '\u0000' }.take(MAX_PROJECT_INSTRUCTIONS) },
            Modifier.fillMaxWidth(), minLines = 3, maxLines = 7, label = { Text("Shared instructions") })
        SettingsSectionTitle("Default model")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(model?.label ?: "App default", Modifier.weight(1f))
            TextButton(onClick = { pickingModel = true }, enabled = !importing) { Text("Choose model") }
            if (model != null) TextButton(onClick = { model = null }, enabled = !importing) { Text("Clear") }
        }
        HorizontalDivider()
        SettingsSectionTitle("Shared files")
        Text("Messages in this project send the extracted file text to the selected model provider.",
            style = MaterialTheme.typography.bodySmall)
        for (file in files) {
            ListItem(
                headlineContent = { Text(file.name) },
                supportingContent = { Text("${file.text.length} characters") },
                trailingContent = {
                    TextButton(onClick = { files = files - file; error = null }, enabled = !importing) { Text("Remove") }
                }
            )
        }
        TextButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !importing && files.size < MAX_PROJECT_FILES) {
            Text(if (importing) "Reading file…" else "Add shared file")
        }
        error?.let { SettingsStatus(it, isError = true) }
    }
}
