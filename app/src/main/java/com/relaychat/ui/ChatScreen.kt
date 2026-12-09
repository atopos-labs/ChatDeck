package com.relaychat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.text.format.Formatter
import android.util.TypedValue
import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.TextViewCompat
import com.relaychat.ChatViewModel
import com.relaychat.LiveReply
import com.relaychat.PrivateChatSession
import com.relaychat.data.AttachmentStore
import com.relaychat.data.AssistantBackground
import com.relaychat.data.decodeReplyMetadata
import com.relaychat.network.WebSearchMode
import com.relaychat.R
import com.relaychat.data.ChatAttachment
import com.relaychat.data.ChatCompaction
import com.relaychat.data.ChatModel
import com.relaychat.data.Message
import com.relaychat.data.MessageStatus
import com.relaychat.data.SavedPrompt
import com.relaychat.data.Role as MessageRole
import com.relaychat.data.decodeAttachments
import com.relaychat.data.hasRetryableReply
import com.relaychat.data.inputModality
import com.relaychat.data.supportsAttachmentInput
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin

@Composable
internal fun ChatScreen(
    model: ChatModel?,
    contextLimit: Int?,
    systemPrompt: String?,
    appearance: ChatAppearance,
    assistantBackground: AssistantBackground?,
    assistantControl: @Composable () -> Unit,
    title: String?,
    chatId: String?,
    privateSession: PrivateChatSession?,
    loadingChat: Boolean,
    messages: List<Message>,
    compaction: ChatCompaction?,
    compacting: Boolean,
    fullContextNextSend: Boolean,
    onCompactChat: (() -> Unit)?,
    onToggleFullContext: (() -> Unit)?,
    alternatives: Map<String, Int>,
    searchTargetMessageId: String?,
    searchJump: Int,
    liveReply: LiveReply?,
    draft: String,
    attachments: List<ChatAttachment>,
    historyAttachments: List<ChatAttachment>,
    importingAttachment: Boolean,
    busy: Boolean,
    canStop: Boolean,
    hasApiKeys: Boolean,
    needsKey: Boolean,
    speech: ChatSpeechController,
    onDraft: (String) -> Unit,
    onAttach: (uris: List<Uri>, chatId: String?, privateId: String?) -> Unit,
    onRemoveAttachment: (ChatAttachment) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onSwitchAlternative: (String, Int) -> Unit,
    onNewChat: () -> Unit,
    onEndPrivateChat: (() -> Unit)?,
    onOpenDrawer: () -> Unit,
    onSettings: () -> Unit,
    onPickModel: () -> Unit,
    onPickAttachmentModel: () -> Unit,
    onBranch: ((Message) -> Unit)?,
    onEditPrompt: (String, String) -> Unit,
    onDeleteMessage: (String) -> Unit,
    onBookmark: ((Message) -> Unit)?,
    savedPrompts: List<SavedPrompt>,
    onInsertPrompt: (String) -> Unit,
    onManagePrompts: () -> Unit,
    webSearchEnabled: Boolean = false,
    webSearchMode: WebSearchMode?,
    onConfigureSearch: (() -> Unit)?,
    onWebSearchChange: (Boolean) -> Unit,
    sendError: String?,
    onDismissSendError: () -> Unit,
    notices: @Composable () -> Unit
) {
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val canReply = model != null && !needsKey
    val messageChatId = privateSession?.id ?: chatId
    val setup = when {
        loadingChat -> null
        model == null && !hasApiKeys -> ComposerSetup("Connect a provider", GlyphShape.KEY, onSettings)
        model == null -> ComposerSetup("Choose a model", GlyphShape.LAYERS, onPickModel)
        needsKey -> ComposerSetup(if (model.provider.enabled) "Add API key" else "Enable provider", GlyphShape.KEY, onSettings)
        else -> null
    }
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val setupInComposer = messages.isNotEmpty() || keyboardVisible || draft.isNotEmpty() || attachments.isNotEmpty()
    var editingId by rememberSaveable(messageChatId) { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable(messageChatId) { mutableStateOf<String?>(null) }
    var exportOpen by rememberSaveable(messageChatId) { mutableStateOf(false) }
    var findQuery by remember(chatId, privateSession?.id, searchJump) { mutableStateOf<String?>(null) }
    var findMatchId by remember(chatId, privateSession?.id, searchJump) { mutableStateOf<String?>(null) }
    var outlineOpen by remember(chatId, privateSession?.id, searchJump) { mutableStateOf(false) }
    var localTarget by remember(chatId, privateSession?.id, searchJump) { mutableStateOf<String?>(null) }
    var localJump by remember(chatId, privateSession?.id, searchJump) { mutableIntStateOf(0) }
    val finding = findQuery != null
    val term = findQuery?.trim().orEmpty()
    val matches = remember(messages, term) {
        if (term.isEmpty()) emptyList() else messages.filter { it.text.contains(term, ignoreCase = true) }
    }
    val matchIndex = matches.indexOfFirst { it.id == findMatchId }.coerceAtLeast(0)
    val currentMatch = matches.getOrNull(matchIndex)
    val prompts = remember(messages, finding) {
        if (finding) messages.filter { it.role == MessageRole.USER } else emptyList()
    }
    val closeFind = {
        focus.clearFocus()
        currentMatch?.let { localTarget = it.id; localJump++ }
        findQuery = null
        findMatchId = null
    }
    BackHandler(enabled = finding, onBack = closeFind)

    Column(Modifier.fillMaxSize()) {
        if (finding) {
            ChatFindBar(
                query = findQuery.orEmpty(),
                matches = matches,
                matchIndex = matchIndex,
                onQuery = { value -> findQuery = value.take(120); findMatchId = null },
                onStep = { direction ->
                    if (matches.isNotEmpty()) {
                        findMatchId = matches[(matchIndex + direction).mod(matches.size)].id
                        localJump++
                    }
                },
                onOutline = ({ focus.clearFocus(); outlineOpen = true }).takeIf { prompts.isNotEmpty() },
                onClose = closeFind
            )
        } else {
            ChatHeader(
                title, busy, onOpenDrawer, onNewChat, onEndPrivateChat,
                onFind = ({ findQuery = "" }).takeIf { !loadingChat && messages.isNotEmpty() },
                onExport = ({ exportOpen = true }).takeIf { privateSession == null && !busy && !loadingChat && messages.isNotEmpty() }
            )
        }
        if (!finding) {
            Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ModelControl(model, !busy && !loadingChat, Modifier.weight(1f)) {
                    focus.clearFocus()
                    onPickModel()
                }
                assistantControl()
            }
            ChatContextMeter(privateSession?.id ?: chatId, contextLimit,
                messages, draft, attachments, systemPrompt, compaction, compacting, fullContextNextSend, !busy && !loadingChat && !importingAttachment,
                onCompactChat, onToggleFullContext)
            if (setup != null && messages.isNotEmpty()) {
                Text(
                    if (needsKey) "Reconnect the provider for this chat." else "Choose a model to continue this chat.",
                    Modifier.padding(start = 18.dp, end = 18.dp, top = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().enterOnChange(messageChatId).background(assistantThreadColor(assistantBackground))) {
            when {
                loadingChat -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ReplyDots("Loading chat")
                }
                messages.isEmpty() -> Welcome(
                    model = model,
                    setup = setup,
                    setupInComposer = setupInComposer,
                    privateChat = privateSession != null,
                    showStarters = canReply && !busy && !importingAttachment && !setupInComposer,
                    onStarter = onInsertPrompt
                )
                else -> key(messageChatId) {
                    ConversationThread(
                        messages, if (finding) currentMatch?.id else localTarget ?: searchTargetMessageId,
                        searchJump, localJump, finding, liveReply, busy, canReply, onRetry, onBranch,
                        onEdit = { editingId = it.id }, onDelete = { deletingId = it.id }, speech = speech,
                        appearance = appearance, alternatives = alternatives, onSwitchAlternative = onSwitchAlternative,
                        attachmentStore = privateSession?.attachmentStore, onBookmark = onBookmark
                    )
                }
            }
        }
        notices()
        if (sendError != null) {
            Surface(
                Modifier.fillMaxWidth().padding(horizontal = 17.dp, vertical = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.errorContainer, contentColor = colors.onErrorContainer, shape = RoundedCornerShape(10.dp)
            ) {
                Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 7.dp)) {
                        Text("Send failed", style = MaterialTheme.typography.titleSmall)
                        Text(sendError, style = MaterialTheme.typography.bodySmall)
                    }
                    GlyphButton(GlyphShape.CLOSE, "Dismiss send error", onDismissSendError, tint = colors.onErrorContainer)
                }
            }
        }
        if (!finding) Composer(
            draft = draft,
            attachments = attachments,
            historyAttachments = historyAttachments,
            chatId = chatId,
            privateSession = privateSession,
            importingAttachment = importingAttachment,
            busy = busy,
            canStop = canStop,
            ready = !loadingChat && canReply,
            canAttach = !loadingChat && !busy && !importingAttachment,
            setupAction = setup.takeIf { setupInComposer },
            appearance = appearance,
            model = model,
            webSearchEnabled = webSearchEnabled,
            webSearchMode = webSearchMode,
            onConfigureSearch = onConfigureSearch,
            onWebSearchChange = onWebSearchChange,
            onDraft = onDraft,
            savedPrompts = savedPrompts,
            onInsertPrompt = onInsertPrompt,
            onManagePrompts = onManagePrompts,
            onAttach = onAttach,
            onRemoveAttachment = onRemoveAttachment,
            onPickAttachmentModel = { focus.clearFocus(); onPickAttachmentModel() },
            onNewChat = { focus.clearFocus(); onNewChat() },
            onSend = { focus.clearFocus(); onSend() },
            onStop = onStop
        )
    }
    if (outlineOpen && prompts.isNotEmpty()) {
        PromptOutlineDialog(prompts, onSelect = { prompt ->
            closeFind()
            localTarget = prompt.id
            localJump++
            outlineOpen = false
        }, onDismiss = { outlineOpen = false })
    }
    if (privateSession == null && exportOpen && !loadingChat && messages.isNotEmpty()) {
        ChatExportDialog(title ?: "Chat", messages.map { it.toExportMessage() }) { exportOpen = false }
    }
    messages.firstOrNull { it.id == editingId }?.let { message ->
        EditPromptDialog(message, busy, onDismiss = { editingId = null }) { value ->
            onEditPrompt(message.id, value)
            editingId = null
        }
    }
    messages.firstOrNull { it.id == deletingId }?.let { message ->
        AlertDialog(
            onDismissRequest = { deletingId = null },
            title = { Text("Delete message?") },
            text = { Text("This deletes the selected message from this conversation.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = { onDeleteMessage(message.id); deletingId = null }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deletingId = null }) { Text("Cancel") } }
        )
    }
    speech.error?.let { error ->
        AlertDialog(
            onDismissRequest = speech::clearError,
            text = { Text(error) },
            confirmButton = { TextButton(onClick = speech::clearError) { Text("OK") } }
        )
    }
}

@Composable
private fun EditPromptDialog(message: Message, busy: Boolean, onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    var input by rememberSaveable(message.id) { mutableStateOf(message.text) }
    var overLimit by rememberSaveable(message.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit prompt") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("A successful reply replaces the messages after this prompt. The current conversation stays intact if generation fails or you stop it.")
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        overLimit = it.length > ChatViewModel.MAX_PROMPT_CHARS
                        if (!overLimit) input = it
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Prompt") },
                    isError = overLimit,
                    supportingText = if (overLimit) ({ Text(ChatViewModel.PROMPT_LENGTH_ERROR) }) else null,
                    maxLines = 8
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && input.trim().isNotEmpty() && input.trim() != message.text, onClick = { onSubmit(input) }) {
                Text("Generate reply")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ChatHeader(
    title: String?,
    busy: Boolean,
    onOpenDrawer: () -> Unit,
    onNewChat: () -> Unit,
    onEndPrivateChat: (() -> Unit)?,
    onFind: (() -> Unit)?,
    onExport: (() -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    var actionsOpen by remember { mutableStateOf(false) }
    Column {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            val compact = maxWidth / LocalDensity.current.fontScale < 400.dp
            Row(
                Modifier.fillMaxWidth().heightIn(min = 58.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlyphButton(GlyphShape.MENU, "Open chat history", onOpenDrawer)
                if (onEndPrivateChat != null) Glyph(GlyphShape.LOCK, colors.primary, 18.dp, "Private chat")
                Text(
                    title ?: stringResource(R.string.app_name),
                    Modifier.weight(1f).padding(horizontal = 6.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (onFind != null) GlyphButton(GlyphShape.SEARCH, "Find in chat", onFind)
                if (compact && onExport != null) {
                    Box {
                        GlyphButton(GlyphShape.MORE, "More chat actions", { actionsOpen = true })
                        DropdownMenu(actionsOpen, onDismissRequest = { actionsOpen = false }) {
                            ActionMenuItem(GlyphShape.EXPORT, "Export chat", onClick = { actionsOpen = false; onExport() })
                            if (title != null) {
                                ActionMenuItem(GlyphShape.PLUS, "New chat", enabled = !busy,
                                    onClick = { actionsOpen = false; onNewChat() })
                            }
                        }
                    }
                } else {
                    if (onExport != null) GlyphButton(GlyphShape.EXPORT, "Export chat", onExport)
                    if (onEndPrivateChat != null) GlyphButton(GlyphShape.CLOSE, "End private chat", onEndPrivateChat)
                    else if (title != null) GlyphButton(GlyphShape.PLUS, "New chat", onNewChat, enabled = !busy)
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}

@Composable
private fun ModelControl(model: ChatModel?, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics {
            if (model != null) contentDescription = "${model.label}, ${model.provider.label}. Change model"
        },
        shape = RoundedCornerShape(12.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outline)
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (model == null) {
                Text("Choose a model", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium)
            } else {
                Box(Modifier.clearAndSetSemantics {}) { ProviderMark(model.provider, 24.dp) }
                val style = MaterialTheme.typography.titleMedium
                BoxWithConstraints(Modifier.weight(1f)) {
                    val width = constraints.maxWidth
                    val measurer = rememberTextMeasurer()
                    val label = remember(model.label, style, width, measurer) {
                        modelHeaderLabel(model.label) { candidate ->
                            measurer.measure(candidate, style, softWrap = false, maxLines = 1).size.width <= width
                        }
                    }
                    Column(Modifier.clearAndSetSemantics {}) {
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style)
                        Text(model.provider.label, style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Glyph(GlyphShape.DOWN, colors.onSurfaceVariant, 14.dp)
        }
    }
}

private val starterPrompts = listOf(
    "Plan a project" to "Help me turn a project idea into a concrete plan. Start by asking me about my goal and timeline.",
    "Learn a topic" to "Help me learn a new topic. Ask me what I want to learn and what I already know.",
    "Improve my writing" to "Help me revise something I wrote. Ask me for the draft, the audience, and the tone I want."
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Welcome(
    model: ChatModel?,
    setup: ComposerSetup?,
    setupInComposer: Boolean,
    privateChat: Boolean,
    showStarters: Boolean,
    onStarter: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)) {
        Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = RoundedCornerShape(12.dp), color = colors.primaryContainer) {
                        Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                            Glyph(if (privateChat) GlyphShape.LOCK else GlyphShape.DECK, colors.onPrimaryContainer, 24.dp)
                        }
                    }
                    Text(
                        when {
                            privateChat -> "Start a private chat"
                            setup != null -> "Get started"
                            else -> "Start a chat"
                        },
                        Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium
                    )
                }
                if (privateChat) {
                    Text("This chat disappears when you leave it. Your model provider still receives what you send.",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                if (setup != null) {
                    Text(
                        when {
                            model?.provider?.enabled == false -> "Enable ${model.provider.label} to use this model."
                            model != null -> "Add an API key for ${model.provider.label} to use this model."
                            setup.icon == GlyphShape.KEY ->
                                "Add an API key from a provider you use. Requests use that provider’s quota and billing."
                            else -> "Your provider is connected. Choose a model for this chat."
                        },
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant
                    )
                    if (!setupInComposer) {
                        Button(onClick = setup.open) { ActionLabel(setup.icon, setup.label) }
                    }
                } else if (!privateChat && showStarters) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        starterPrompts.forEach { (label, prompt) ->
                            SuggestionChip(onClick = { onStarter(prompt) }, label = { Text(label) })
                        }
                    }
                }
            }
        }
    }
}

private data class ComposerSetup(val label: String, val icon: GlyphShape, val open: () -> Unit)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Composer(
    draft: String,
    attachments: List<ChatAttachment>,
    historyAttachments: List<ChatAttachment>,
    chatId: String?,
    privateSession: PrivateChatSession?,
    importingAttachment: Boolean,
    busy: Boolean,
    canStop: Boolean,
    ready: Boolean,
    canAttach: Boolean,
    setupAction: ComposerSetup?,
    appearance: ChatAppearance,
    model: ChatModel?,
    webSearchEnabled: Boolean,
    webSearchMode: WebSearchMode?,
    onConfigureSearch: (() -> Unit)?,
    onWebSearchChange: (Boolean) -> Unit,
    onDraft: (String) -> Unit,
    savedPrompts: List<SavedPrompt>,
    onInsertPrompt: (String) -> Unit,
    onManagePrompts: () -> Unit,
    onAttach: (uris: List<Uri>, chatId: String?, privateId: String?) -> Unit,
    onRemoveAttachment: (ChatAttachment) -> Unit,
    onPickAttachmentModel: () -> Unit,
    onNewChat: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val font = remember(appearance.font, appearance.fontPath) { appearance.fontFamily() }
    val composerStyle = chatContentStyle(appearance.textSizeSp, font).copy(color = colors.onSurface)
    val draftMedia = attachments.filter { it.inputModality != null }
    val historyMedia = historyAttachments.filter { it.inputModality != null }
    val unsupportedDraft = draftMedia.filter { it.isUnsupportedBy(model) }
    val unsupportedHistory = historyMedia.filter { it.isUnsupportedBy(model) }
    val historyBytes = historyMedia.sumOf { it.size }
    val historyOverLimit = historyBytes > AttachmentStore.MAX_INLINE_BYTES
    val overLimit = historyBytes + draftMedia.sumOf { it.size } > AttachmentStore.MAX_INLINE_BYTES
    val attachmentWarning = when {
        historyOverLimit -> "Earlier attachments exceed the 12 MB media limit."
        overLimit -> "Attachments exceed the 12 MB media limit."
        unsupportedDraft.isNotEmpty() || unsupportedHistory.isNotEmpty() -> "This model can’t read some attachments."
        else -> null
    }
    var focused by remember { mutableStateOf(false) }
    val composerBorder by animateColorAsState(if (focused) colors.primary else colors.outlineVariant,
        tween(CONTENT_MOTION_MS), label = "Composer focus")
    var promptsOpen by rememberSaveable(chatId, privateSession?.id) { mutableStateOf(false) }
    var reviewingAttachments by rememberSaveable(chatId, privateSession?.id) { mutableStateOf(false) }
    Column {
        HorizontalDivider(color = colors.outlineVariant)
        if (attachments.isNotEmpty() || importingAttachment) {
            Column(Modifier.padding(horizontal = 17.dp, vertical = 4.dp)) {
                if (attachments.isNotEmpty()) {
                    val count = attachments.size
                    val description = if (count == 1) "1 attachment" else "$count attachments"
                    val total = Formatter.formatShortFileSize(LocalContext.current, attachments.sumOf { it.size })
                    Text("$description · $total total", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    Column(Modifier.heightIn(max = 96.dp).verticalScroll(rememberScrollState())) {
                        AttachmentList(
                            attachments, onRemove = onRemoveAttachment.takeIf { !busy && !importingAttachment },
                            store = privateSession?.attachmentStore
                        )
                    }
                }
                if (importingAttachment) ReplyDots("Reading attachments")
            }
        }
        if (attachmentWarning != null && setupAction == null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 17.dp).semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(attachmentWarning, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.error)
                TextButton(onClick = { reviewingAttachments = true }, enabled = !busy && !importingAttachment) { Text("Review files") }
            }
        }
        Surface(
            Modifier.fillMaxWidth().padding(horizontal = 17.dp, vertical = 10.dp),
            shape = RoundedCornerShape(20.dp),
            color = colors.surfaceContainerLow,
            border = BorderStroke(if (focused) 2.dp else 1.dp, composerBorder)
        ) {
            Column(Modifier.padding(horizontal = 5.dp, vertical = 4.dp)) {
                BasicTextField(
                    value = draft,
                    onValueChange = onDraft,
                    modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.hasFocus }
                        .semantics { contentDescription = "Message" },
                    textStyle = composerStyle,
                    cursorBrush = SolidColor(colors.primary),
                    keyboardOptions = if (privateSession == null) KeyboardOptions.Default else KeyboardOptions(autoCorrectEnabled = false),
                    maxLines = 5,
                    decorationBox = { field ->
                        Box(Modifier.heightIn(min = 40.dp).padding(horizontal = 10.dp, vertical = 7.dp), contentAlignment = Alignment.CenterStart) {
                            if (draft.isEmpty()) {
                                Text(
                                    stringResource(R.string.message_placeholder),
                                    color = colors.onSurfaceVariant, style = composerStyle
                                )
                            }
                            field()
                        }
                    }
                )
                FlowRow(
                    Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    FlowRow(Modifier.align(Alignment.CenterVertically)) {
                        key(privateSession?.id) {
                            AttachMenu(canAttach, chatId, privateSession?.id, onAttach, privateSession?.cameraDirectory)
                        }
                        GlyphButton(GlyphShape.PROMPT, "Saved prompts", { promptsOpen = true }, enabled = canAttach)
                        DictationButton(draft, onDraft, enabled = canAttach)
                        if (webSearchMode != null) {
                            FilledTonalIconToggleButton(
                                checked = webSearchEnabled, onCheckedChange = onWebSearchChange,
                                enabled = ready && canAttach,
                                colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                                    checkedContainerColor = colors.secondary, checkedContentColor = colors.onSecondary
                                ),
                                modifier = Modifier.semantics { stateDescription = if (webSearchEnabled) "On" else "Off" }
                            ) {
                                Glyph(GlyphShape.SEARCH, LocalContentColor.current, 20.dp, webSearchMode.label)
                            }
                        } else if (model != null && onConfigureSearch != null) {
                            GlyphButton(GlyphShape.SEARCH, "Set up web search", onConfigureSearch, enabled = canAttach)
                        }
                    }
                    Button(
                        onClick = if (busy) onStop else setupAction?.open ?: onSend,
                        enabled = if (busy) canStop else setupAction != null ||
                            (ready && !importingAttachment && attachmentWarning == null && (draft.isNotBlank() || attachments.isNotEmpty())),
                        modifier = Modifier.align(Alignment.CenterVertically).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (busy) colors.primary else colors.secondary,
                            contentColor = if (busy) colors.onPrimary else colors.onSecondary,
                            disabledContainerColor = colors.primaryContainer,
                            disabledContentColor = colors.onSurfaceVariant
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        when {
                            busy -> Glyph(GlyphShape.STOP, LocalContentColor.current, 20.dp, "Stop", filled = true)
                            setupAction != null -> ActionLabel(setupAction.icon, setupAction.label)
                            else -> Glyph(GlyphShape.SEND, LocalContentColor.current, 21.dp, "Send")
                        }
                    }
                }
            }
        }
    }
    if (reviewingAttachments && attachmentWarning != null) {
        val draftFiles = if (overLimit) draftMedia else unsupportedDraft
        val historyFiles = if (overLimit) historyMedia else unsupportedHistory
        AlertDialog(
            onDismissRequest = { reviewingAttachments = false },
            title = { Text("Review attachments") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(attachmentWarning)
                    if (draftFiles.isNotEmpty()) {
                        Text("In your draft", style = MaterialTheme.typography.titleSmall)
                        AttachmentList(draftFiles, onRemove = onRemoveAttachment, store = privateSession?.attachmentStore)
                    }
                    if (historyFiles.isNotEmpty()) {
                        Text("From earlier messages", style = MaterialTheme.typography.titleSmall)
                        AttachmentList(historyFiles.distinctBy { it.id }, store = privateSession?.attachmentStore)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { reviewingAttachments = false }) { Text("Done") } },
            dismissButton = {
                if (historyOverLimit || !overLimit) {
                    TextButton(onClick = {
                        reviewingAttachments = false
                        if (historyOverLimit) onNewChat() else onPickAttachmentModel()
                    }) { Text(if (historyOverLimit) "New chat" else "Switch model") }
                }
            }
        )
    }
    if (promptsOpen) {
        val used = if (draft.isBlank()) 0 else draft.length + 2
        SavedPromptPicker(
            savedPrompts,
            onUse = { promptsOpen = false; onInsertPrompt(it) },
            onManage = { promptsOpen = false; onManagePrompts() },
            onDismiss = { promptsOpen = false },
            useLabel = "Insert into draft",
            maxLength = (ChatViewModel.MAX_PROMPT_CHARS - used).coerceAtLeast(0),
            privateChat = privateSession != null
        )
    }
}

private fun ChatAttachment.isUnsupportedBy(model: ChatModel?): Boolean =
    model != null && inputModality?.let(model::supportsAttachmentInput) == false

@Composable
private fun ConversationThread(
    messages: List<Message>,
    searchTargetMessageId: String?,
    searchJump: Int,
    localJump: Int,
    finding: Boolean,
    liveReply: LiveReply?,
    busy: Boolean,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onBranch: ((Message) -> Unit)?,
    onEdit: (Message) -> Unit,
    onDelete: (Message) -> Unit,
    speech: ChatSpeechController,
    appearance: ChatAppearance,
    alternatives: Map<String, Int>,
    onSwitchAlternative: (String, Int) -> Unit,
    attachmentStore: AttachmentStore?,
    onBookmark: ((Message) -> Unit)?
) {
    val targetIndex = remember(messages, searchTargetMessageId) {
        if (searchTargetMessageId == null) -1 else messages.indexOfFirst { it.id == searchTargetMessageId }
    }
    val scrollScope = rememberCoroutineScope()
    val list = rememberLazyListState(initialFirstVisibleItemIndex = targetIndex.coerceAtLeast(0))
    val dragged by list.interactionSource.collectIsDraggedAsState()
    val chatId = messages.first().conversationId
    val lastMessageId = messages.last().id
    val canRetryLast = canRetry && messages.hasRetryableReply()
    val outline = MaterialTheme.colorScheme.outline
    var follow by rememberSaveable(chatId) { mutableStateOf(targetIndex < 0 && !appearance.keepPromptVisible) }
    var holdPrompt by remember(chatId) { mutableStateOf(false) }
    var previousLastMessageId by remember(chatId) { mutableStateOf(lastMessageId) }

    LaunchedEffect(searchJump, localJump, targetIndex) {
        if (targetIndex >= 0) {
            follow = false
            holdPrompt = false
            list.scrollToItem(targetIndex)
        }
    }

    LaunchedEffect(dragged, list.canScrollForward, appearance.keepPromptVisible) {
        if (dragged) {
            follow = false
            holdPrompt = false
        } else if (!finding && !appearance.keepPromptVisible && list.layoutInfo.totalItemsCount > 0 && !list.canScrollForward) {
            follow = true
        }
    }
    LaunchedEffect(lastMessageId) {
        if (previousLastMessageId != lastMessageId) {
            previousLastMessageId = lastMessageId
            follow = !finding && !appearance.keepPromptVisible
            holdPrompt = !finding && appearance.keepPromptVisible && messages.last().role == MessageRole.ASSISTANT
        }
    }
    LaunchedEffect(lastMessageId, liveReply?.text?.length, follow, holdPrompt, messages.last().status, finding) {
        if (finding) return@LaunchedEffect
        if (follow && !dragged) list.scrollToItem(messages.size)
        else if (holdPrompt && !dragged) {
            val promptIndex = messages.indexOfLast { it.role == MessageRole.USER }
            if (promptIndex >= 0) list.scrollToItem(promptIndex)
            if (messages.last().status != MessageStatus.STREAMING) holdPrompt = false
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
                val live = liveReply?.takeIf { it.messageId == message.id && message.status == MessageStatus.STREAMING }
                val highlight = if (message.id == searchTargetMessageId) {
                    Modifier.border(1.dp, outline, RoundedCornerShape(13.dp)).padding(8.dp)
                } else Modifier
                Box(Modifier.animateItem(fadeInSpec = tween(CONTENT_MOTION_MS), placementSpec = null, fadeOutSpec = null).then(highlight)) {
                    Column {
                        MessageItem(
                            message, live, !busy, index == messages.lastIndex,
                            if (message.role == MessageRole.USER) canRetry else canRetryLast,
                            onRetry, onBranch, onEdit, onDelete, speech, appearance, attachmentStore, onBookmark
                        )
                        val total = alternatives[message.id] ?: 0
                        if (total > 1 && message.status != MessageStatus.STREAMING) {
                            ReplyVersions(message.variantOrdinal, total, !busy) { offset -> onSwitchAlternative(message.id, offset) }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(2.dp)) }
        }
        AnimatedVisibility(
            visible = !finding && list.canScrollForward && !follow,
            modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
            enter = fadeIn() + scaleIn(initialScale = 0.9f),
            exit = fadeOut() + scaleOut(targetScale = 0.9f)
        ) {
            SmallFloatingActionButton(
                onClick = {
                    holdPrompt = false
                    scrollScope.launch {
                        list.animateScrollToItem(messages.size)
                        follow = true
                    }
                },
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface
            ) {
                Glyph(GlyphShape.JUMP_DOWN, MaterialTheme.colorScheme.onSurface, description = "Jump to latest")
            }
        }
    }
}

@Composable
private fun ReplyVersions(ordinal: Int, total: Int, enabled: Boolean, onSwitch: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        GlyphButton(GlyphShape.BACK, "Previous reply version", { onSwitch(-1) }, enabled = enabled && ordinal > 0)
        Text("Reply ${ordinal + 1} of $total", style = MaterialTheme.typography.labelMedium)
        GlyphButton(GlyphShape.RIGHT, "Next reply version", { onSwitch(1) }, enabled = enabled && ordinal + 1 < total)
    }
}

@Composable
private fun MessageItem(
    message: Message,
    live: LiveReply?,
    idle: Boolean,
    isLast: Boolean,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onBranch: ((Message) -> Unit)?,
    onEdit: (Message) -> Unit,
    onDelete: (Message) -> Unit,
    speech: ChatSpeechController,
    appearance: ChatAppearance,
    attachmentStore: AttachmentStore?,
    onBookmark: ((Message) -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val font = remember(appearance.font, appearance.fontPath) { appearance.fontFamily() }
    val messageStyle = chatContentStyle(appearance.textSizeSp, font)
    val text = live?.text ?: message.text
    val bookmark = onBookmark?.let { toggle -> { toggle(message) } }

    if (message.role == MessageRole.USER) {
        val files = remember(message.attachmentData) { runCatching { decodeAttachments(message.attachmentData) }.getOrDefault(emptyList()) }
        Column(Modifier.fillMaxWidth().padding(start = 15.dp), horizontalAlignment = Alignment.End) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("You", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                MessageActions(
                    enabled = idle, onEdit = { onEdit(message) }.takeIf { canRetry }, onDelete = { onDelete(message) },
                    bookmarked = message.bookmarkedAt != null, onBookmark = bookmark
                )
                if (onBranch != null) {
                    GlyphButton(GlyphShape.BRANCH, "Try this prompt with another model", { onBranch(message) }, enabled = idle, tint = colors.primary, iconSize = 17.dp)
                }
            }
            Surface(
                color = colors.primaryContainer,
                shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = 14.dp, bottomEnd = 4.dp)
            ) {
                Column {
                    if (text.isNotEmpty()) SelectionContainer {
                        Text(
                            text, Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                            color = colors.onPrimaryContainer,
                            style = messageStyle
                        )
                    }
                    if (files.isNotEmpty()) AttachmentList(files, store = attachmentStore)
                }
            }
        }
        return
    }

    val metadata = live?.metadata ?: remember(message.replyMetadata) { decodeReplyMetadata(message.replyMetadata) }
    val answer = remember(text, metadata.sources) { inlineReplyCitations(text, metadata.sources) }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Top) {
            BrandMark(25.dp, filled = false)
            Spacer(Modifier.width(7.dp))
            Column(Modifier.weight(1f)) {
                Text(metadata.modelLabel ?: stringResource(R.string.app_name), style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                metadata.providerLabel?.takeUnless { it == metadata.modelLabel }?.let { provider ->
                    Text(provider, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        ReplyReasoning(message.id, metadata.reasoning, messageStyle)
        if (answer.isNotEmpty()) MarkdownWithCodeBlocks(answer, appearance.textSizeSp) { Markdown(it, appearance) }
        when (message.status) {
            MessageStatus.STREAMING -> ReplyDots(if (live?.retrying == true) "Retrying request" else "Waiting for reply")
            MessageStatus.STOPPED -> Text(
                "Reply stopped", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
            )
            MessageStatus.FAILED -> Text(
                message.error ?: "Couldn’t finish the reply.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.error,
                modifier = Modifier.padding(top = if (text.isEmpty()) 0.dp else 6.dp)
            )
            MessageStatus.COMPLETE -> Unit
        }
        ReplyDetails(message.id, metadata, message.status)
        if (message.status != MessageStatus.STREAMING) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (text.isNotEmpty()) {
                    GlyphButton(GlyphShape.COPY, "Copy", {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val label = context.getString(R.string.reply_clip_label, context.getString(R.string.app_name))
                        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
                    }, iconSize = 17.dp)
                    val reading = speech.speakingMessageId == message.id
                    GlyphButton(
                        if (reading) GlyphShape.STOP else GlyphShape.SPEECH,
                        if (reading) "Stop reading" else "Read aloud",
                        { if (reading) speech.stop() else speech.speak(message.id, text) }, iconSize = 17.dp
                    )
                }
                if (isLast) GlyphButton(GlyphShape.RETRY, "Retry", onRetry, enabled = idle && canRetry, iconSize = 17.dp)
                MessageActions(
                    enabled = idle, onEdit = null, onDelete = { onDelete(message) },
                    bookmarked = message.bookmarkedAt != null, onBookmark = bookmark,
                    onBranch = onBranch?.let { branch -> { branch(message) } }
                )
            }
        }
    }
}

@Composable
private fun MessageActions(
    enabled: Boolean, onEdit: (() -> Unit)?, onDelete: () -> Unit,
    bookmarked: Boolean, onBookmark: (() -> Unit)?, onBranch: (() -> Unit)? = null
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        GlyphButton(
            GlyphShape.MORE, "Message actions", { expanded = true }, enabled = enabled, iconSize = 17.dp,
            tint = if (bookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
        DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            if (onEdit != null) ActionMenuItem(GlyphShape.EDIT, "Edit prompt", onClick = { expanded = false; onEdit() })
            if (onBranch != null) ActionMenuItem(GlyphShape.BRANCH, "Try another model", onClick = { expanded = false; onBranch() })
            if (onBookmark != null) DropdownMenuItem(
                text = { Text(if (bookmarked) "Remove bookmark" else "Bookmark message") },
                leadingIcon = { Glyph(GlyphShape.BOOKMARK, MaterialTheme.colorScheme.onSurfaceVariant, 17.dp) },
                onClick = { expanded = false; onBookmark() }
            )
            ActionMenuItem(GlyphShape.DELETE, "Delete message", onClick = { expanded = false; onDelete() })
        }
    }
}

@Composable
private fun Markdown(text: String, appearance: ChatAppearance) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val bodyColor = colors.onSurface.toArgb()
    val linkColor = colors.primary.toArgb()
    val face = remember(appearance.font, appearance.fontPath) {
        when (appearance.font) {
            ChatFont.SYSTEM -> Typeface.DEFAULT
            ChatFont.SERIF -> Typeface.SERIF
            ChatFont.MONOSPACE -> Typeface.MONOSPACE
            ChatFont.IMPORTED -> runCatching { Typeface.createFromFile(appearance.fontPath) }.getOrDefault(Typeface.DEFAULT)
        }
    }
    val markwon = remember(context) {
        Markwon.builder(context)
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                    builder.linkResolver { view, link ->
                        val uri = Uri.parse(link)
                        if (uri.scheme == "https" || uri.scheme == "http") {
                            try {
                                view.context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                            } catch (_: ActivityNotFoundException) {
                                view.announceForAccessibility("No browser is available to open this link.")
                            }
                        }
                    }
                }
            })
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(TablePlugin.create(context))
            .build()
    }
    AndroidView(
        modifier = Modifier.fillMaxWidth(),
        factory = {
            TextView(it).apply {
                includeFontPadding = false
                setTextIsSelectable(true)
            }
        },
        update = { view ->
            view.textSize = appearance.textSizeSp.toFloat()
            view.typeface = face
            TextViewCompat.setLineHeight(view, TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, chatLineHeight(appearance.textSizeSp).toFloat(), view.resources.displayMetrics
            ).toInt())
            view.setTextColor(bodyColor)
            view.setLinkTextColor(linkColor)
            if (view.tag != text) {
                markwon.setMarkdown(view, text)
                view.tag = text
            }
        }
    )
}

@Composable
internal fun ReplyDots(label: String) {
    val color = MaterialTheme.colorScheme.primary
    val pulse = if (motionEnabled()) rememberInfiniteTransition(label = "Reply activity").animateFloat(
        initialValue = 0.35f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(550), RepeatMode.Reverse), label = "Pulse"
    ) else null
    Canvas(Modifier.size(30.dp, 17.dp).semantics { contentDescription = label }) {
        for (index in 0..2) {
            drawCircle(
                color.copy(alpha = ((pulse?.value ?: 1f) - (index * 0.14f)).coerceAtLeast(0.18f)),
                radius = 2.dp.toPx(),
                center = Offset((4 + index * 9).dp.toPx(), size.height / 2)
            )
        }
    }
}
