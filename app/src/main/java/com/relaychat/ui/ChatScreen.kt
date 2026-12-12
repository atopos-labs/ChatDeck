package com.relaychat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.core.net.toUri
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.util.TypedValue
import android.widget.TextView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.relaychat.data.Provider
import com.relaychat.data.ChatModel
import com.relaychat.data.Message
import com.relaychat.data.MessageStatus
import com.relaychat.data.RequestFailure
import com.relaychat.data.SavedPrompt
import com.relaychat.data.Role as MessageRole
import com.relaychat.data.decodeAttachments
import com.relaychat.data.hasRetryableReply
import com.relaychat.data.branchPromptIndex
import com.relaychat.data.inputModality
import com.relaychat.data.supportsChatInput
import com.relaychat.data.replyChartHint
import com.relaychat.data.ChatInputHistory
import com.relaychat.data.chatInputRequirements
import com.relaychat.data.ModelModality
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.inlineparser.MarkwonInlineParserPlugin
import io.noties.markwon.ext.latex.JLatexMathPlugin
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatScreen(
    model: ChatModel?,
    contextLimit: Int?,
    systemPrompt: String?,
    appearance: ChatAppearance,
    assistantBackground: AssistantBackground?,
    assistantControl: @Composable () -> Unit,
    title: String?,
    projectName: String?,
    composerSlot: String,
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
    inputHistory: ChatInputHistory,
    importingAttachment: Boolean,
    busy: Boolean,
    canStop: Boolean,
    hasApiKeys: Boolean,
    needsKey: Boolean,
    speech: ChatSpeechController,
    voicePhase: VoicePhase,
    onStartVoice: (() -> Unit)?,
    onStopVoice: () -> Unit,
    onDraft: (String) -> Unit,
    onAttach: (uris: List<Uri>, chatId: String?, privateId: String?) -> Unit,
    onRemoveAttachment: (ChatAttachment) -> Unit,
    onAttachDraftText: (original: String, proposed: String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onSwitchAlternative: (String, Int) -> Unit,
    onNewChat: () -> Unit,
    onEndPrivateChat: (() -> Unit)?,
    onOpenDrawer: () -> Unit,
    onBackToOrigin: (() -> Unit)?,
    onSettings: () -> Unit,
    onPickModel: () -> Unit,
    onPickAttachmentModel: () -> Unit,
    onBranch: ((Message) -> Unit)?,
    onEditPrompt: (String, String) -> Unit,
    onDeleteMessage: (String) -> Unit,
    onSchedulePrompt: ((Message) -> Unit)?,
    onBookmark: ((Message) -> Unit)?,
    savedPrompts: List<SavedPrompt>,
    onInsertPrompt: (String) -> Unit,
    onManagePrompts: () -> Unit,
    webSearchEnabled: Boolean = false,
    webSearchMode: WebSearchMode?,
    onConfigureSearch: (() -> Unit)?,
    onWebSearchChange: (Boolean) -> Unit,
    mcpEnabled: Boolean,
    onMcpChange: ((Boolean) -> Unit)?,
    onConfigureMcp: (() -> Unit)?,
    sendError: String?,
    onDismissSendError: () -> Unit,
    showFirstReplyGuide: Boolean = false,
    firstReplyFailure: RequestFailure? = null,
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
        needsKey -> ComposerSetup(if (model.provider == Provider.CHATGPT) "Connect ChatGPT" else if (model.provider.enabled) "Add API key" else "Enable provider", GlyphShape.KEY, onSettings)
        else -> null
    }
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val setupInComposer = messages.isNotEmpty() || keyboardVisible || draft.isNotEmpty() || attachments.isNotEmpty()
    val hasComposedInput = draft.isNotBlank() || attachments.isNotEmpty()
    val firstReplyStep = if (showFirstReplyGuide && privateSession == null && !loadingChat) {
        when {
            setup != null && (!hasApiKeys || needsKey) -> FirstReplyStep.PROVIDER
            setup != null || (!hasComposedInput && model?.supportsChatInput(ModelModality.TEXT) == false) -> FirstReplyStep.MODEL
            else -> FirstReplyStep.PROMPT
        }
    } else null
    var editingId by rememberSaveable(messageChatId) { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable(messageChatId) { mutableStateOf<String?>(null) }
    var exportOpen by rememberSaveable(messageChatId) { mutableStateOf(false) }
    var findQuery by remember(chatId, privateSession?.id, searchJump) { mutableStateOf<String?>(null) }
    var findMatchIndex by remember(chatId, privateSession?.id, searchJump) { mutableIntStateOf(0) }
    var outlineOpen by remember(chatId, privateSession?.id, searchJump) { mutableStateOf(false) }
    var localTarget by remember(chatId, privateSession?.id, searchJump) { mutableStateOf<String?>(null) }
    var localJump by remember(chatId, privateSession?.id, searchJump) { mutableIntStateOf(0) }
    val finding = findQuery != null
    val term = findQuery?.trim().orEmpty()
    val matches = remember(messages, term) { findChatOccurrences(messages, term) }
    val matchIndex = findMatchIndex.coerceAtMost(matches.lastIndex.coerceAtLeast(0))
    val currentMatch = matches.getOrNull(matchIndex)
    val prompts = remember(messages, finding) {
        if (finding) messages.filter { it.role == MessageRole.USER } else emptyList()
    }
    val closeFind = {
        focus.clearFocus()
        currentMatch?.let { localTarget = it.message.id; localJump++ }
        findQuery = null
        findMatchIndex = 0
    }
    BackHandler(enabled = finding, onBack = closeFind)

    Column(Modifier.fillMaxSize()) {
        if (finding) {
            ChatFindBar(
                query = findQuery.orEmpty(),
                matches = matches,
                matchIndex = matchIndex,
                onQuery = { value ->
                    findQuery = value.take(120)
                    findMatchIndex = 0
                    localJump++
                },
                onStep = { direction ->
                    if (matches.isNotEmpty()) {
                        findMatchIndex = (matchIndex + direction).mod(matches.size)
                        localJump++
                    }
                },
                onOutline = ({ focus.clearFocus(); outlineOpen = true }).takeIf { prompts.isNotEmpty() },
                onClose = closeFind
            )
        } else {
            ChatHeader(
                title = title,
                busy = busy,
                onOpenDrawer = onOpenDrawer,
                onBackToOrigin = onBackToOrigin,
                onNewChat = onNewChat,
                onEndPrivateChat = onEndPrivateChat,
                onFind = ({ findQuery = "" }).takeIf { !loadingChat && messages.isNotEmpty() },
                onExport = ({ exportOpen = true }).takeIf { privateSession == null && !busy && !loadingChat && messages.isNotEmpty() },
                modelControl = {
                    ModelControl(title, model, !busy && !loadingChat, onEndPrivateChat != null) {
                        focus.clearFocus()
                        onPickModel()
                    }
                },
                assistantControl = assistantControl
            )
        }
        if (!finding) {
            if (projectName != null) {
                Text("Project · $projectName", Modifier.padding(horizontal = 18.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            val estimatedInstructions = listOfNotNull(systemPrompt, model?.replyChartHint).joinToString("\n\n")
            ChatContextMeter(privateSession?.id ?: chatId, contextLimit,
                messages, draft, attachments, estimatedInstructions, model?.supportsChatInput(ModelModality.TEXT) != false, compaction, compacting, fullContextNextSend, !busy && !loadingChat && !importingAttachment,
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
                    LoadingStatus("Loading chat")
                }
                messages.isEmpty() -> Welcome(
                    model = model,
                    setup = setup,
                    setupInComposer = setupInComposer,
                    privateChat = privateSession != null,
                    firstReplyStep = firstReplyStep,
                    hasComposedInput = hasComposedInput,
                    firstReplyFailed = sendError != null,
                    allowGuideActions = !busy && !importingAttachment,
                    showStarters = canReply && !busy && !importingAttachment && !setupInComposer,
                    onStarter = onInsertPrompt,
                    onPickModel = { focus.clearFocus(); onPickModel() }
                )
                else -> key(messageChatId) {
                    ConversationThread(
                        messages, if (finding) currentMatch?.message?.id else localTarget ?: searchTargetMessageId,
                        searchJump, localJump, finding, liveReply, busy, canReply, onRetry, onBranch,
                        onEdit = { editingId = it.id }, onDelete = { deletingId = it.id }, speech = speech,
                        appearance = appearance, alternatives = alternatives, onSwitchAlternative = onSwitchAlternative,
                        attachmentStore = privateSession?.attachmentStore, onBookmark = onBookmark,
                        onSchedulePrompt = onSchedulePrompt
                    )
                }
            }
        }
        if (model?.provider == Provider.CHATGPT && !needsKey) ChatGptUsageLink("Using ChatGPT plan · Manage usage")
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
                        val idle = !busy && !loadingChat && !importingAttachment
                        FlowRow {
                            TextButton(
                                onClick = { focus.clearFocus(); onSend() },
                                enabled = idle && canReply && hasComposedInput
                            ) { Text("Retry", color = colors.onErrorContainer) }
                            if (idle && firstReplyStep != null && setup == null) {
                                when (firstReplyFailure) {
                                    RequestFailure.AUTHENTICATION, RequestFailure.CONFIGURATION, RequestFailure.REDIRECT ->
                                        TextButton(onClick = { focus.clearFocus(); onSettings() }) { Text("Check provider") }
                                    RequestFailure.MODEL_NOT_FOUND, RequestFailure.PAYMENT, RequestFailure.RATE_LIMIT ->
                                        TextButton(onClick = { focus.clearFocus(); onPickModel() }) { Text("Choose another model") }
                                    else -> Unit
                                }
                            }
                        }
                    }
                    GlyphButton(GlyphShape.CLOSE, "Dismiss send error", onDismissSendError, tint = colors.onErrorContainer)
                }
            }
        }
        if (!finding) Composer(
            draft = draft,
            attachments = attachments,
            inputHistory = inputHistory,
            systemPrompt = systemPrompt,
            hasSummary = compaction != null && !fullContextNextSend,
            chatId = composerSlot,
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
            mcpEnabled = mcpEnabled,
            onMcpChange = onMcpChange,
            onConfigureMcp = onConfigureMcp,
            voicePhase = voicePhase,
            onStartVoice = onStartVoice,
            onStopVoice = onStopVoice,
            onDraft = onDraft,
            savedPrompts = savedPrompts,
            onInsertPrompt = onInsertPrompt,
            onManagePrompts = onManagePrompts,
            onAttach = onAttach,
            onRemoveAttachment = onRemoveAttachment,
            onAttachDraftText = onAttachDraftText,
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
            confirmButton = { TextButton(onClick = speech::clearError) { Text("OK") } },
            dismissButton = if (speech.initializationError != null) {
                { TextButton(onClick = speech::retryInitialization) { Text("Retry speech") } }
            } else null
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
    onBackToOrigin: (() -> Unit)?,
    onNewChat: () -> Unit,
    onEndPrivateChat: (() -> Unit)?,
    onFind: (() -> Unit)?,
    onExport: (() -> Unit)?,
    modelControl: @Composable () -> Unit,
    assistantControl: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var actionsOpen by remember { mutableStateOf(false) }
    val directFind = LocalWindowInfo.current.containerDpSize.width / LocalDensity.current.fontScale >= 480.dp
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBackToOrigin == null) {
            GlyphButton(GlyphShape.MENU, "Open chat history", onOpenDrawer, tint = colors.onSurface)
        } else {
            GlyphButton(GlyphShape.BACK, "Back to list", onBackToOrigin, tint = colors.onSurface)
        }
        Box(Modifier.weight(1f).padding(horizontal = 2.dp)) { modelControl() }
        if (directFind && onFind != null) GlyphButton(GlyphShape.SEARCH, "Find in chat", onFind)
        assistantControl()
        if (onEndPrivateChat != null) {
            GlyphButton(GlyphShape.CLOSE, "End private chat", onEndPrivateChat)
        }
        if ((onFind != null && !directFind) || onExport != null || (title != null && onEndPrivateChat == null)) {
            Box {
                GlyphButton(GlyphShape.MORE, "More chat actions", { actionsOpen = true })
                DropdownMenu(actionsOpen, onDismissRequest = { actionsOpen = false }) {
                    if (onFind != null && !directFind) {
                        ActionMenuItem(GlyphShape.SEARCH, "Find in chat", onClick = { actionsOpen = false; onFind() })
                    }
                    if (onExport != null) {
                        ActionMenuItem(GlyphShape.EXPORT, "Export chat", onClick = { actionsOpen = false; onExport() })
                    }
                    if (title != null && onEndPrivateChat == null) {
                        ActionMenuItem(GlyphShape.PLUS, "New chat", enabled = !busy,
                            onClick = { actionsOpen = false; onNewChat() })
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelControl(title: String?, model: ChatModel?, enabled: Boolean, privateChat: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val name = title ?: stringResource(R.string.app_name)
    val detail = model?.label ?: "Choose a model"
    Surface(
        onClick = onClick, enabled = enabled, color = colors.background, shape = MaterialTheme.shapes.small,
        modifier = Modifier.semantics { contentDescription = "$name. $detail. Change model" }
    ) {
        Column(Modifier.heightIn(min = 48.dp).padding(horizontal = 5.dp, vertical = 2.dp),
            verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (privateChat) Glyph(GlyphShape.LOCK, colors.onSurfaceVariant, 15.dp)
                Text(name, Modifier.weight(1f, fill = false).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Glyph(GlyphShape.DOWN, colors.onSurfaceVariant, 13.dp)
            }
            BoxWithConstraints {
                val style = MaterialTheme.typography.labelSmall
                val measurer = rememberTextMeasurer()
                val width = constraints.maxWidth
                val visible = remember(detail, width, measurer, style) {
                    modelHeaderLabel(detail) { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width <= width }
                }
                Text(visible, color = colors.onSurfaceVariant, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private data class StarterPrompt(val icon: GlyphShape, val label: String, val prompt: String)

private val starterPrompts = listOf(
    StarterPrompt(GlyphShape.CALENDAR, "Plan a project",
        "Help me turn a project idea into a concrete plan. Start by asking me about my goal and timeline."),
    StarterPrompt(GlyphShape.LAYERS, "Learn a topic",
        "Help me learn a new topic. Ask me what I want to learn and what I already know."),
    StarterPrompt(GlyphShape.EDIT, "Edit my writing",
        "Help me revise something I wrote. Ask me for the draft, the audience, and the tone I want.")
)

private enum class FirstReplyStep(val number: Int) {
    PROVIDER(1), MODEL(2), PROMPT(3)
}

@Composable
private fun Welcome(
    model: ChatModel?,
    setup: ComposerSetup?,
    setupInComposer: Boolean,
    privateChat: Boolean,
    firstReplyStep: FirstReplyStep?,
    hasComposedInput: Boolean,
    firstReplyFailed: Boolean,
    allowGuideActions: Boolean,
    showStarters: Boolean,
    onStarter: (String) -> Unit,
    onPickModel: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val height = maxHeight
        val condensed = maxWidth / LocalDensity.current.fontScale < 290.dp
        val titleStyle = if (condensed) MaterialTheme.typography.displaySmall.copy(fontSize = 28.sp, lineHeight = 34.sp)
        else MaterialTheme.typography.displaySmall
        Column(
            Modifier.widthIn(max = 460.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .heightIn(min = height).padding(horizontal = 24.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)
        ) {
            if (privateChat) Glyph(GlyphShape.LOCK, colors.onSurfaceVariant, 26.dp)
            if (firstReplyStep != null) {
                Text("Step ${firstReplyStep.number} of 3", color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge)
            }
            Text(
                when {
                    privateChat -> "Start a private chat"
                    firstReplyStep != null -> "Get your first reply"
                    setup != null -> "Get started"
                    else -> "What’s on your mind?"
                },
                Modifier.semantics { heading() }, style = titleStyle, textAlign = TextAlign.Center
            )
            if (privateChat) {
                Text(
                    "This chat disappears when you leave it. Your model provider still receives what you send.",
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center
                )
            }
            if (setup != null) {
                Text(
                    when {
                        model?.provider?.enabled == false -> "Enable ${model.provider.label} to use this model."
                        model?.provider == Provider.CHATGPT -> "Connect your ChatGPT account to use your plan for this chat."
                        model != null -> "Add an API key for ${model.provider.label} to use this model."
                        setup.icon == GlyphShape.KEY ->
                            "Connect your ChatGPT plan or a provider API key to start chatting."
                        else -> "Your provider is connected. Choose a model for this chat."
                    },
                    Modifier.widthIn(max = 300.dp), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant, textAlign = TextAlign.Center
                )
                if (!setupInComposer) {
                    Button(
                        onClick = setup.open, modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        ActionLabel(setup.icon, setup.label)
                    }
                }
            } else if (firstReplyStep == FirstReplyStep.MODEL) {
                Text(
                    "Choose a model that accepts text to try a starter prompt.",
                    Modifier.widthIn(max = 300.dp), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant, textAlign = TextAlign.Center
                )
                Button(onClick = onPickModel, enabled = allowGuideActions) {
                    ActionLabel(GlyphShape.LAYERS, "Choose a text model")
                }
            } else if (firstReplyStep == FirstReplyStep.PROMPT) {
                Text(
                    when {
                        firstReplyFailed -> "Your draft is ready to retry once you fix the issue below."
                        hasComposedInput -> "Review your draft, then tap Send to get a reply."
                        else -> "Add an editable starter or write your own prompt, then tap Send."
                    },
                    Modifier.widthIn(max = 300.dp), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant, textAlign = TextAlign.Center
                )
                if (showStarters) {
                    Button(onClick = { onStarter("Give me one practical tip for staying focused, in two sentences.") }) {
                        ActionLabel(GlyphShape.PROMPT, "Add starter prompt")
                    }
                }
            } else if (!privateChat && showStarters) {
                Column(Modifier.widthIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    starterPrompts.forEach { starter ->
                        Surface(
                            onClick = { onStarter(starter.prompt) }, modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerLow
                        ) {
                            Row(
                                Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(11.dp)
                            ) {
                                Glyph(starter.icon, colors.primary, 18.dp)
                                Text(starter.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                Glyph(GlyphShape.RIGHT, colors.onSurfaceVariant, 14.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class ComposerSetup(val label: String, val icon: GlyphShape, val open: () -> Unit)

// One editor per draft. Acknowledging a keystroke must not reset selection or IME composition.
internal class DraftEditor(initial: String) {
    val field = TextFieldState(initial)
    private var synced = initial

    fun applyDraft(draft: String) {
        if (draft == synced) return
        synced = draft
        field.setTextAndPlaceCursorAtEnd(draft)
    }

    fun publishEdit(onDraft: (String) -> Unit) {
        val text = field.text.toString()
        if (text == synced) return
        synced = text
        onDraft(text)
    }

    val oversized = Channel<String>(Channel.CONFLATED)
    val limit = InputTransformation {
        if (length > ChatViewModel.MAX_PROMPT_CHARS) {
            oversized.trySend(asCharSequence().toString())
            revertAllChanges()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Composer(
    draft: String,
    attachments: List<ChatAttachment>,
    inputHistory: ChatInputHistory,
    systemPrompt: String?,
    hasSummary: Boolean,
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
    mcpEnabled: Boolean,
    onMcpChange: ((Boolean) -> Unit)?,
    onConfigureMcp: (() -> Unit)?,
    voicePhase: VoicePhase,
    onStartVoice: (() -> Unit)?,
    onStopVoice: () -> Unit,
    onDraft: (String) -> Unit,
    savedPrompts: List<SavedPrompt>,
    onInsertPrompt: (String) -> Unit,
    onManagePrompts: () -> Unit,
    onAttach: (uris: List<Uri>, chatId: String?, privateId: String?) -> Unit,
    onRemoveAttachment: (ChatAttachment) -> Unit,
    onAttachDraftText: (original: String, proposed: String) -> Unit,
    onPickAttachmentModel: () -> Unit,
    onNewChat: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val font = remember(appearance.font, appearance.fontPath) { appearance.fontFamily() }
    val composerStyle = chatContentStyle(appearance.textSizeSp, font).copy(color = colors.onSurface)
    val draftMedia = attachments.filter { it.inputModality != null }
    val historyMedia = inputHistory.attachments.filter { it.inputModality != null }
    val requirements = chatInputRequirements(draft, attachments, inputHistory, systemPrompt, hasSummary)
    val unsupportedDraft = attachments.filter { it.isUnsupportedBy(model) }
    val unsupportedHistory = inputHistory.attachments.filter { it.isUnsupportedBy(model) }
    val historyOverLimit = chatInputRequirements("", history = inputHistory).exceedsMediaLimit(model?.provider)
    val overLimit = requirements.exceedsMediaLimit(model?.provider)
    val attachmentWarning = when {
        historyOverLimit -> "Earlier attachments exceed the 12 MB media limit."
        overLimit -> "Attachments exceed the 12 MB media limit."
        else -> model?.let(requirements::failureFor)
    }
    var focused by remember { mutableStateOf(false) }
    val composerBorder by animateColorAsState(if (focused) colors.outline else colors.outlineVariant,
        tween(CONTENT_MOTION_MS), label = "Composer focus")
    val availableWidth = LocalWindowInfo.current.containerDpSize.width.value / LocalDensity.current.fontScale
    val separateInputRow = availableWidth < 290 * appearance.textSizeSp.toFloat() / DEFAULT_CHAT_TEXT_SIZE_SP
    // A rejected edit can contain private text. Keep it only while this composer displays its original draft.
    var oversizedText by remember(chatId, privateSession?.id, draft) { mutableStateOf<String?>(null) }
    val editor = remember(chatId, privateSession?.id) { DraftEditor(draft) }
    val publish by rememberUpdatedState(onDraft)
    val handleOversized by rememberUpdatedState<(String) -> Unit> { proposed ->
        if (proposed.length <= AttachmentStore.TEXT_LIMIT && canAttach && attachments.size < AttachmentStore.MAX_FILES) {
            oversizedText = proposed
        } else onDraft(proposed)
    }
    SideEffect { editor.applyDraft(draft) }
    LaunchedEffect(editor) {
        launch { for (text in editor.oversized) handleOversized(text) }
        snapshotFlow { editor.field.text }.collect { editor.publishEdit(publish) }
    }
    val messageField: @Composable (Modifier) -> Unit = { fieldModifier ->
        BasicTextField(
            state = editor.field,
            inputTransformation = editor.limit,
            modifier = fieldModifier.onFocusChanged { focused = it.hasFocus }
                .semantics { contentDescription = "Message" },
            textStyle = composerStyle,
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = if (privateSession == null) KeyboardOptions.Default else KeyboardOptions(autoCorrectEnabled = false),
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
            decorator = { field ->
                Box(Modifier.heightIn(min = 40.dp).padding(horizontal = 10.dp, vertical = 7.dp), contentAlignment = Alignment.CenterStart) {
                    if (editor.field.text.isEmpty()) {
                        Text(
                            stringResource(R.string.message_placeholder),
                            color = colors.onSurfaceVariant, style = composerStyle
                        )
                    }
                    field()
                }
            }
        )
    }
    var promptsOpen by rememberSaveable(chatId, privateSession?.id) { mutableStateOf(false) }
    var reviewingAttachments by rememberSaveable(chatId, privateSession?.id) { mutableStateOf(false) }
    Column {
        if (attachmentWarning != null && setupAction == null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 17.dp).semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(attachmentWarning, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.error)
                if (overLimit || unsupportedDraft.isNotEmpty() || unsupportedHistory.isNotEmpty()) {
                    TextButton(onClick = { reviewingAttachments = true }, enabled = !busy && !importingAttachment) { Text("Review files") }
                } else {
                    TextButton(onClick = onPickAttachmentModel, enabled = !busy && !importingAttachment) { Text("Switch model") }
                }
            }
        }
        Surface(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 10.dp),
            shape = MaterialTheme.shapes.large,
            color = colors.surfaceContainerLowest,
            border = BorderStroke(1.dp, composerBorder),
            shadowElevation = 3.dp
        ) {
            Column(Modifier.padding(horizontal = 6.dp, vertical = 3.dp)) {
                if (attachments.isNotEmpty() || importingAttachment) {
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (attachments.isNotEmpty()) {
                            key(chatId, privateSession?.id) {
                                AttachmentStrip(
                                    attachments, onRemove = onRemoveAttachment.takeIf { !busy && !importingAttachment },
                                    store = privateSession?.attachmentStore
                                )
                            }
                        }
                        if (importingAttachment) LoadingStatus("Reading attachments")
                    }
                }
                if (draft.length >= AttachmentStore.DRAFT_TEXT_OFFER_LENGTH && draft.isNotBlank() &&
                    attachments.size < AttachmentStore.MAX_FILES) {
                    TextButton(onClick = { onAttachDraftText(draft, draft) }, enabled = canAttach) {
                        ActionLabel(GlyphShape.PROMPT, "Move draft to .txt file")
                    }
                }
                if (webSearchEnabled && webSearchMode != null) {
                    TextButton(onClick = { onWebSearchChange(false) }, enabled = ready && canAttach,
                        modifier = Modifier.padding(start = 6.dp)) {
                        ActionLabel(GlyphShape.SEARCH, "Web search on")
                        Glyph(GlyphShape.CLOSE, LocalContentColor.current, 14.dp)
                    }
                }
                if (mcpEnabled && onMcpChange != null) {
                    TextButton(onClick = { onMcpChange(false) }, enabled = ready && canAttach,
                        modifier = Modifier.padding(start = 6.dp)) {
                        ActionLabel(GlyphShape.PLUG, "MCP tools for next message")
                        Glyph(GlyphShape.CLOSE, LocalContentColor.current, 14.dp)
                    }
                }
                if (voicePhase != VoicePhase.OFF) {
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(voicePhase.label, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = onStopVoice) { Text("Stop voice") }
                    }
                }
                if (separateInputRow) messageField(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    key(privateSession?.id) {
                        AttachMenu(canAttach, chatId, privateSession?.id, onAttach, privateSession?.cameraDirectory) { close ->
                            HorizontalDivider()
                            ActionMenuItem(GlyphShape.PROMPT, "Saved prompts") { close(); promptsOpen = true }
                            if (webSearchMode != null) {
                                val label = if (webSearchEnabled) "Turn off web search" else "Turn on web search"
                                ActionMenuItem(GlyphShape.SEARCH, label, enabled = ready) {
                                    close()
                                    onWebSearchChange(!webSearchEnabled)
                                }
                            } else if (model != null && onConfigureSearch != null) {
                                ActionMenuItem(GlyphShape.SEARCH, "Set up web search") { close(); onConfigureSearch() }
                            }
                            if (onMcpChange != null) {
                                val label = if (mcpEnabled) "Turn off MCP tools" else "Use MCP tools"
                                ActionMenuItem(GlyphShape.PLUG, label, enabled = ready) {
                                    close()
                                    onMcpChange(!mcpEnabled)
                                }
                            } else if (onConfigureMcp != null) {
                                ActionMenuItem(GlyphShape.PLUG, "MCP server settings") { close(); onConfigureMcp() }
                            }
                            if (onStartVoice != null) {
                                ActionMenuItem(GlyphShape.MICROPHONE, "Start hands-free voice", enabled = ready) {
                                    close()
                                    onStartVoice()
                                }
                            }
                        }
                    }
                    if (separateInputRow) Spacer(Modifier.weight(1f)) else messageField(Modifier.weight(1f))
                    if (!busy && voicePhase == VoicePhase.OFF) DictationButton(draft, onDraft, enabled = canAttach)
                    if (busy || (setupAction == null && (draft.isNotBlank() || attachments.isNotEmpty()))) {
                        Button(
                            onClick = if (busy) onStop else onSend,
                            enabled = if (busy) canStop else ready && !importingAttachment && attachmentWarning == null,
                            modifier = Modifier.size(48.dp), shape = CircleShape,
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            if (busy) Glyph(GlyphShape.STOP, LocalContentColor.current, 17.dp, "Stop", filled = true)
                            else Glyph(GlyphShape.SEND, LocalContentColor.current, 22.dp, "Send")
                        }
                    }
                }
                if (setupAction != null && !busy) {
                    Button(onClick = setupAction.open, modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp)) {
                        ActionLabel(setupAction.icon, setupAction.label)
                    }
                }
            }
        }
    }
    oversizedText?.let { proposed ->
        AlertDialog(
            onDismissRequest = { oversizedText = null },
            title = { Text("Attach the full text?") },
            text = { Text("This edit exceeds the 32,000-character message limit. Move the full edited draft to Draft.txt and leave the message field empty?") },
            confirmButton = {
                TextButton(onClick = {
                    oversizedText = null
                    onAttachDraftText(draft, proposed)
                }, enabled = canAttach && attachments.size < AttachmentStore.MAX_FILES) { Text("Attach Draft.txt") }
            },
            dismissButton = { TextButton(onClick = { oversizedText = null }) { Text("Cancel") } }
        )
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
    model != null && !model.supportsChatInput(inputModality ?: ModelModality.TEXT)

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
    onBookmark: ((Message) -> Unit)?,
    onSchedulePrompt: ((Message) -> Unit)?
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
    var lastMessageHeight by remember(lastMessageId) { mutableIntStateOf(0) }
    var viewportHeight by remember(chatId) { mutableIntStateOf(0) }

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
    // Follow changes in measured height so each incoming token does not reset the list position.
    LaunchedEffect(lastMessageId, lastMessageHeight, viewportHeight, follow, holdPrompt, messages.last().status, finding) {
        if (finding || dragged) return@LaunchedEffect
        if (follow && list.canScrollForward) list.scrollToItem(messages.size)
        else if (holdPrompt) {
            val promptIndex = messages.indexOfLast { it.role == MessageRole.USER }
            if (promptIndex >= 0 && (list.firstVisibleItemIndex != promptIndex || list.firstVisibleItemScrollOffset != 0)) {
                list.scrollToItem(promptIndex)
            }
            if (messages.last().status != MessageStatus.STREAMING) holdPrompt = false
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().onSizeChanged { viewportHeight = it.height },
            state = list,
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
                val live = liveReply?.takeIf { it.messageId == message.id && message.status == MessageStatus.STREAMING }
                val highlight = if (message.id == searchTargetMessageId) {
                    Modifier.border(1.dp, outline, RoundedCornerShape(13.dp)).padding(8.dp)
                } else Modifier
                val motion = if (message.role == MessageRole.USER) {
                    Modifier.animateItem(fadeInSpec = tween(CONTENT_MOTION_MS), placementSpec = null, fadeOutSpec = null)
                } else Modifier
                val measured = if (index == messages.lastIndex) {
                    Modifier.onSizeChanged { lastMessageHeight = it.height }
                } else Modifier
                Box(motion.then(measured).then(highlight)) {
                    Column {
                        MessageItem(
                            message, live, !busy, index == messages.lastIndex,
                            if (message.role == MessageRole.USER) canRetry else canRetryLast,
                            onRetry, onBranch.takeIf { messages.branchPromptIndex(index) >= 0 },
                            onEdit, onDelete, speech, appearance, attachmentStore, onBookmark,
                            onSchedulePrompt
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
    onBookmark: ((Message) -> Unit)?,
    onSchedulePrompt: ((Message) -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val font = remember(appearance.font, appearance.fontPath) { appearance.fontFamily() }
    val messageStyle = chatContentStyle(appearance.textSizeSp, font)
    val text = live?.text ?: message.text
    val bookmark = onBookmark?.let { toggle -> { toggle(message) } }

    if (message.role == MessageRole.USER) {
        val files = remember(message.attachmentData) { runCatching { decodeAttachments(message.attachmentData) }.getOrDefault(emptyList()) }
        val compact = LocalWindowInfo.current.containerDpSize.width / LocalDensity.current.fontScale < 295.dp
        Column(
            Modifier.fillMaxWidth().padding(start = if (compact) 18.dp else 38.dp),
            horizontalAlignment = Alignment.End
        ) {
            Surface(
                color = colors.primaryContainer,
                shape = RoundedCornerShape(20.dp)
            ) {
                Column {
                    if (text.isNotEmpty()) SelectionContainer {
                        Text(
                            text, Modifier.padding(horizontal = 15.dp, vertical = 11.dp),
                            color = colors.onPrimaryContainer,
                            style = messageStyle
                        )
                    }
                    if (files.any { it.isImage }) {
                        AttachmentStrip(files, Modifier.padding(8.dp), store = attachmentStore)
                    } else if (files.isNotEmpty()) {
                        AttachmentList(files, store = attachmentStore)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                MessageActions(
                    enabled = idle, onEdit = { onEdit(message) }.takeIf { canRetry }, onDelete = { onDelete(message) },
                    bookmarked = message.bookmarkedAt != null, onBookmark = bookmark,
                    onSchedule = onSchedulePrompt?.takeIf {
                        message.text.isNotBlank() && message.text.length <= ChatViewModel.MAX_PROMPT_CHARS
                    }?.let { schedule -> { schedule(message) } }
                )
                if (onBranch != null) {
                    GlyphButton(GlyphShape.BRANCH, "Try this prompt with another model", { onBranch(message) }, enabled = idle, tint = colors.primary, iconSize = 17.dp)
                }
            }
        }
        return
    }

    val metadata = live?.metadata ?: remember(message.replyMetadata) { decodeReplyMetadata(message.replyMetadata) }
    Column(Modifier.fillMaxWidth()) {
        val attribution = listOfNotNull(metadata.modelLabel, metadata.providerLabel)
            .filter { it.isNotBlank() }.distinct().joinToString(" · ")
        if (attribution.isNotEmpty()) {
            Text(attribution, Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        ReplyReasoning(message.id, metadata.reasoning, messageStyle)
        if (text.isNotEmpty()) {
            MarkdownWithCodeBlocks(
                text, appearance.textSizeSp, streaming = message.status == MessageStatus.STREAMING,
                animateCharts = isLast, sources = metadata.sources
            ) { Markdown(it, appearance) }
        }
        when (message.status) {
            MessageStatus.STREAMING -> {
                if (live != null && live.retryNumber > 0) {
                    LoadingStatus("Retrying prompt · ${live.retryNumber} of ${live.retryLimit}")
                } else if (text.isBlank()) {
                    LoadingStatus(when {
                        !metadata.reasoning.isNullOrBlank() -> "Thinking…"
                        else -> "Waiting for reply"
                    })
                }
            }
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
                    val label = stringResource(R.string.reply_clip_label, stringResource(R.string.app_name))
                    GlyphButton(GlyphShape.COPY, "Copy", {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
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
    bookmarked: Boolean, onBookmark: (() -> Unit)?, onBranch: (() -> Unit)? = null,
    onSchedule: (() -> Unit)? = null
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
            if (onSchedule != null) ActionMenuItem(GlyphShape.CALENDAR, "Schedule this prompt", onClick = {
                expanded = false
                onSchedule()
            })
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
    val mathSize = with(LocalDensity.current) { appearance.textSizeSp.sp.toPx() }
    val markwon = remember(context, mathSize, bodyColor) {
        Markwon.builder(context)
            .usePlugin(MarkwonInlineParserPlugin.create())
            .usePlugin(JLatexMathPlugin.create(mathSize) { config ->
                config.inlinesEnabled(true)
                config.theme().textColor(bodyColor)
            })
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    builder.headingBreakHeight(0)
                        .headingTextSizeMultipliers(floatArrayOf(1.32f, 1.2f, 1.12f, 1.06f, 1f, 1f))
                }

                override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                    builder.linkResolver { view, link ->
                        val uri = link.toUri()
                        if (uri.scheme == "https" || uri.scheme == "http") {
                            try {
                                view.context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(view.context, "No browser is available to open this link.", Toast.LENGTH_LONG).show()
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
            val content = text to markwon
            if (view.tag != content) {
                markwon.setMarkdown(view, normalizeReplyMath(text))
                view.tag = content
            }
        }
    )
}

@Composable
internal fun LoadingStatus(label: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(Modifier.size(6.dp).background(colors.primary, CircleShape))
        Text(label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}
