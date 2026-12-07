package com.relaychat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.relaychat.AppearanceMode
import com.relaychat.ChatViewModel

private enum class Screen { CHAT, HISTORY, API_KEYS, MODEL_PICKER, BACKUP }

@Composable
fun RelayApp(viewModel: ChatViewModel, appearance: AppearanceMode) {
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val selectedId by viewModel.selectedId.collectAsStateWithLifecycle()
    val transcript by viewModel.transcript.collectAsStateWithLifecycle()
    val chat = conversations.firstOrNull { it.id == selectedId }
    val model = if (selectedId == null) viewModel.draftModel else chat?.let(viewModel::modelFor)
    var screen by rememberSaveable { mutableStateOf(Screen.CHAT) }
    var keysFrom by rememberSaveable { mutableStateOf(Screen.CHAT) }
    var branchMessageId by rememberSaveable { mutableStateOf<String?>(null) }
    var searchTargetMessageId by rememberSaveable { mutableStateOf<String?>(null) }
    var appearanceOpen by rememberSaveable { mutableStateOf(false) }
    val pageState = rememberSaveableStateHolder()
    val snackbars = remember { SnackbarHostState() }
    val speech = rememberChatSpeechController()
    val lifecycleOwner = LocalLifecycleOwner.current
    val colors = MaterialTheme.colorScheme

    LaunchedEffect(viewModel.notice) {
        viewModel.notice?.let {
            snackbars.showSnackbar(it)
            viewModel.clearNotice()
        }
    }
    LaunchedEffect(viewModel, speech, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.completedReplies.collect { reply ->
                if (speech.autoRead && reply.chatId == viewModel.selectedId.value) {
                    speech.speak(reply.messageId, reply.text)
                }
            }
        }
    }

    val openPicker: (String?) -> Unit = { messageId ->
        pageState.removeState(Screen.MODEL_PICKER.name)
        branchMessageId = messageId
        screen = Screen.MODEL_PICKER
    }
    val openKeys = {
        keysFrom = screen
        screen = Screen.API_KEYS
    }
    val closePage = {
        if (screen == Screen.MODEL_PICKER) branchMessageId = null
        screen = when (screen) {
            Screen.API_KEYS -> keysFrom
            Screen.BACKUP -> Screen.HISTORY
            else -> Screen.CHAT
        }
    }
    val openChat: (String, String?) -> Unit = { chatId, messageId ->
        searchTargetMessageId = messageId
        viewModel.openChat(chatId)
        screen = Screen.CHAT
    }
    val newChat = {
        searchTargetMessageId = null
        pageState.removeState(Screen.HISTORY.name)
        viewModel.newChat()
        screen = Screen.CHAT
    }
    BackHandler(screen != Screen.CHAT, closePage)

    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Box(Modifier.safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 660.dp).fillMaxSize()) {
                when (screen) {
                    Screen.CHAT -> ChatScreen(
                        model = model,
                        title = chat?.title,
                        loadingChat = !viewModel.ready || (selectedId != null && transcript.chatId != selectedId),
                        messages = if (transcript.chatId == selectedId) transcript.messages else emptyList(),
                        searchTargetMessageId = searchTargetMessageId,
                        liveReply = viewModel.liveReply,
                        draft = viewModel.draft,
                        attachments = viewModel.draftAttachments,
                        importingAttachment = viewModel.importingAttachment,
                        busy = viewModel.busy,
                        canStop = viewModel.canStop,
                        hasApiKeys = viewModel.configured.isNotEmpty(),
                        needsKey = model != null && model.provider !in viewModel.configured,
                        speech = speech,
                        onDraft = viewModel::updateDraft,
                        onAttach = viewModel::attach,
                        onRemoveAttachment = viewModel::removeDraftAttachment,
                        onSend = viewModel::send,
                        onStop = viewModel::stop,
                        onRetry = viewModel::retry,
                        onNewChat = newChat,
                        onHistory = { screen = Screen.HISTORY },
                        onSettings = openKeys,
                        onPickModel = { openPicker(null) },
                        onBranch = { openPicker(it.id) },
                        onEditPrompt = viewModel::editPrompt,
                        onDeleteMessage = viewModel::deleteMessage
                    )
                    Screen.HISTORY -> pageState.SaveableStateProvider(Screen.HISTORY.name) {
                        HistoryScreen(
                            conversations = conversations,
                            activeId = selectedId,
                            busy = viewModel.busy,
                            searchMessages = viewModel::searchMessages,
                            onBack = closePage,
                            onSettings = openKeys,
                            onAppearance = { appearanceOpen = true },
                            onBackup = { screen = Screen.BACKUP },
                            onNewChat = newChat,
                            onOpen = { openChat(it, null) },
                            onOpenMessage = { chatId, messageId -> openChat(chatId, messageId) },
                            onRename = viewModel::rename,
                            onSetPinned = viewModel::setPinned,
                            onDelete = viewModel::delete,
                            onDeleteMany = viewModel::deleteConversations
                        )
                    }
                    Screen.API_KEYS -> SettingsScreen(viewModel, speech, closePage)
                    Screen.BACKUP -> pageState.SaveableStateProvider(Screen.BACKUP.name) {
                        BackupScreen(onBack = closePage)
                    }
                    Screen.MODEL_PICKER -> pageState.SaveableStateProvider(Screen.MODEL_PICKER.name) {
                        ModelPicker(
                            viewModel = viewModel,
                            selected = model,
                            branching = branchMessageId != null,
                            onDismiss = closePage,
                            onSettings = openKeys,
                            onSelect = { choice ->
                                val source = branchMessageId
                                val id = selectedId
                                closePage()
                                if (source == null) viewModel.selectModel(choice)
                                else if (id != null) {
                                    searchTargetMessageId = null
                                    viewModel.branch(id, source, choice)
                                }
                            }
                        )
                    }
                }
                SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter).padding(horizontal = 12.dp))
            }
        }
    }
    if (appearanceOpen) {
        AppearanceDialog(appearance, onDismiss = { appearanceOpen = false }) { mode ->
            viewModel.setAppearance(mode)
            appearanceOpen = false
        }
    }
}

@Composable
private fun AppearanceDialog(
    selected: AppearanceMode,
    onDismiss: () -> Unit,
    onSelect: (AppearanceMode) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Appearance") },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                AppearanceMode.entries.forEach { option ->
                    val label = when (option) {
                        AppearanceMode.LIGHT -> "Light"
                        AppearanceMode.DARK -> "Dark"
                        AppearanceMode.SYSTEM -> "System"
                    }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(option == selected, role = Role.RadioButton, onClick = { onSelect(option) })
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = option == selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(label, style = MaterialTheme.typography.titleMedium)
                            if (option == AppearanceMode.SYSTEM) {
                                Text("Follow Android settings", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun PageHeader(title: String, onBack: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlyphButton(GlyphShape.BACK, "Back", onBack)
            Spacer(Modifier.width(5.dp))
            Text(
                title, Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            trailing()
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
fun GlyphButton(
    shape: GlyphShape,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    iconSize: Dp = 20.dp
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.defaultMinSize(48.dp, 48.dp)) {
        Glyph(shape, if (enabled) tint else tint.copy(alpha = 0.38f), iconSize, label)
    }
}

@Composable
fun BrandMark(size: Dp = 30.dp, filled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(size).background(
            if (filled) colors.inverseSurface else colors.primaryContainer,
            RoundedCornerShape(size * 0.29f)
        ),
        contentAlignment = Alignment.Center
    ) {
        Glyph(GlyphShape.DECK, if (filled) colors.inverseOnSurface else colors.primary, size * 0.65f)
    }
}

@Composable
internal fun ActionLabel(icon: GlyphShape, label: String, compact: Boolean = false) {
    Glyph(icon, LocalContentColor.current, if (compact) 16.dp else 18.dp)
    Spacer(Modifier.width(6.dp))
    Text(label, style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge)
}
