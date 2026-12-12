package com.relaychat.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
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
import com.relaychat.LauncherShortcut
import com.relaychat.ChatViewModel
import com.relaychat.data.GenerationPreferences
import com.relaychat.data.MessageStatus
import com.relaychat.data.branchMessages
import com.relaychat.data.chatInputRequirements
import com.relaychat.data.ModelModality
import com.relaychat.data.supportsChatInput
import com.relaychat.data.ChatInputHistory
import com.relaychat.data.chatInputHistory
import com.relaychat.data.validBranchCompaction
import com.relaychat.network.searchMode
import com.relaychat.network.supportsMcp
import kotlinx.coroutines.launch

private enum class Screen {
    CHAT, SETTINGS, API_KEYS, PROVIDER_MODELS, MODEL_PICKER, MODELS, BACKUP, APPEARANCE, ASSISTANTS, SPEECH, REQUEST_ACTIVITY,
    ACTIVE_TASKS, SAVED_PROMPTS, BOOKMARKS, WEB_SEARCH, MCP_SERVERS, SCHEDULED_PROMPTS, IMAGES, ABOUT, LIBRARY, PROJECTS
}

@Composable
internal fun RelayApp(
    viewModel: ChatViewModel, appearance: AppearanceMode, chatAppearance: ChatAppearanceState,
    shortcut: LauncherShortcut?, onShortcutHandled: () -> Unit
) {
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val assistants by viewModel.assistants.collectAsStateWithLifecycle()
    val savedPrompts by viewModel.savedPrompts.collectAsStateWithLifecycle(initialValue = emptyList())
    val selectedId by viewModel.selectedId.collectAsStateWithLifecycle()
    val savedTranscript by viewModel.transcript.collectAsStateWithLifecycle()
    val privateSession = viewModel.privateChat
    val chat = if (privateSession == null) conversations.firstOrNull { it.id == selectedId } else null
    val storedTranscript = if (privateSession == null) savedTranscript.takeIf { it.chatId == selectedId }
    else key(privateSession.id) { privateSession.transcript.collectAsStateWithLifecycle().value }
    val editPreview = viewModel.promptEditPreview?.takeIf { it.chatId == storedTranscript?.chatId }
    val transcript = editPreview?.copy(alternatives = storedTranscript?.alternatives.orEmpty()) ?: storedTranscript
    val liveReply = viewModel.liveReply
    if (!viewModel.busy && liveReply != null &&
        storedTranscript?.messages?.none { it.id == liveReply.messageId && it.status == MessageStatus.STREAMING } == true
    ) {
        LaunchedEffect(liveReply) { viewModel.clearSettledReply(liveReply) }
    }
    val draft = privateSession?.draft ?: viewModel.draft
    val attachments = privateSession?.draftAttachments ?: viewModel.draftAttachments
    val sendIssue = viewModel.sendIssue?.takeIf {
        it.chatId == (privateSession?.id ?: selectedId) && it.draft == draft && it.attachments == attachments
    }
    val savedCompaction = transcript?.compaction
    val summarizedPrefix = remember(transcript?.messages, savedCompaction) {
        savedCompaction?.let { summary -> transcript.messages.takeWhile { it.position <= summary.throughPosition } }
    }
    val compaction = remember(summarizedPrefix, savedCompaction) {
        savedCompaction?.takeIf { summarizedPrefix != null && it.matches(summarizedPrefix) }
    }
    val fullContextNextSend = viewModel.usesFullContextForNextSend(privateSession?.id ?: selectedId)
    val sendCompaction = compaction.takeUnless { fullContextNextSend }
    val inputHistory = remember(transcript?.messages, sendCompaction) {
        runCatching { transcript?.messages.orEmpty().chatInputHistory(sendCompaction) }.getOrDefault(ChatInputHistory())
    }
    val assistantId = when {
        privateSession != null -> privateSession.assistantId
        selectedId == null -> viewModel.draftAssistantId
        else -> chat?.assistantId
    }
    val assistant = assistants.firstOrNull { it.id == assistantId }
    val generation = viewModel.generationForComposer(chat, assistant)
    val folderState by viewModel.folderState.collectAsStateWithLifecycle()
    val projectId = if (privateSession != null) null else if (selectedId == null) viewModel.draftProjectId
        else folderState.assignments[selectedId]
    val projectName = folderState.folders.firstOrNull { it.id == projectId && it.project != null }?.name
    val composerSlot = com.relaychat.draftSlot(selectedId, projectId)
    val model = when {
        privateSession != null -> viewModel.modelFor(privateSession)
        selectedId == null -> viewModel.draftModel
        else -> chat?.let(viewModel::modelFor)
    }
    val activeProvider = model?.provider
    val providerConnected = activeProvider in viewModel.configured
    LaunchedEffect(activeProvider, providerConnected) {
        if (activeProvider != null && providerConnected && activeProvider !in viewModel.models) {
            viewModel.refreshModels(activeProvider)
        }
    }
    val activeChatId = privateSession?.id ?: selectedId
    var screen by rememberSaveable { mutableStateOf(Screen.CHAT) }
    var imagesFromBackup by rememberSaveable { mutableStateOf(false) }
    var chatOrigin by rememberSaveable { mutableStateOf<Screen?>(null) }
    var scheduleTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var schedulePrefill by rememberSaveable { mutableStateOf<SchedulePromptPrefill?>(null) }
    var scheduleJump by rememberSaveable { mutableIntStateOf(0) }
    var usageSpendLaunch by rememberSaveable { mutableIntStateOf(0) }
    var keysFrom by rememberSaveable { mutableStateOf(Screen.CHAT) }
    var catalogProviderId by rememberSaveable { mutableStateOf<String?>(null) }
    var chatCredentialProviderId by rememberSaveable { mutableStateOf<String?>(null) }
    var branchMessageId by rememberSaveable { mutableStateOf<String?>(null) }
    var quickModelsOpen by rememberSaveable(selectedId, privateSession?.id) { mutableStateOf(false) }
    var searchTargetMessageId by rememberSaveable { mutableStateOf<String?>(null) }
    var searchJump by rememberSaveable { mutableIntStateOf(0) }
    var savedSettingsOpen by rememberSaveable(selectedId) { mutableStateOf(false) }
    var privateSettingsOpen by remember(privateSession?.id) { mutableStateOf(false) }
    var confirmPrivateExit by remember(privateSession?.id) { mutableStateOf<(() -> Unit)?>(null) }
    val chatSettingsOpen = if (privateSession == null) savedSettingsOpen else privateSettingsOpen
    val showChatSettings: (Boolean) -> Unit = { open ->
        if (privateSession == null) savedSettingsOpen = open else privateSettingsOpen = open
    }
    var assistantsFrom by rememberSaveable { mutableStateOf(Screen.CHAT) }
    var promptsFrom by rememberSaveable { mutableStateOf(Screen.CHAT) }
    var webSearchFrom by rememberSaveable { mutableStateOf(Screen.CHAT) }
    var mcpFrom by rememberSaveable { mutableStateOf(Screen.SETTINGS) }
    var mcpForNextSend by remember(activeChatId, model?.provider?.name, model?.id) { mutableStateOf(false) }
    val mcpAvailable = privateSession == null && model?.supportsMcp() == true &&
        viewModel.mcpServers.orEmpty().any { it.enabled }
    val pageState = rememberSaveableStateHolder()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val drawerVisible = drawer.isOpen || drawer.targetValue == DrawerValue.Open
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val snackbars = remember { SnackbarHostState() }
    val speech = rememberChatSpeechController()
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val voice = remember(context, speech, viewModel) { HandsFreeVoice(context.applicationContext, speech, viewModel::sendVoicePrompt) }
    val canStartVoice by rememberUpdatedState(
        privateSession == null && viewModel.ready && providerConnected &&
            model?.supportsChatInput(ModelModality.TEXT) == true && !viewModel.busy && !viewModel.importingAttachment &&
            draft.isBlank() && attachments.isEmpty() && screen == Screen.CHAT && !drawerVisible
    )
    var microphoneChat by remember { mutableStateOf<String?>(null) }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed && canStartVoice && microphoneChat == viewModel.selectedId.value) {
            voice.start(microphoneChat)
        } else if (!allowed) {
            voice.fail("Allow microphone access to start hands-free voice.")
        }
    }
    val startVoice: () -> Unit = {
        if (!canStartVoice) {
            scope.launch { snackbars.showSnackbar("Choose a text model and clear the composer before starting voice chat.") }
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            voice.start(viewModel.selectedId.value)
        } else {
            microphoneChat = viewModel.selectedId.value
            microphone.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    DisposableEffect(lifecycleOwner, voice) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) voice.stop() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            voice.stop()
        }
    }
    LaunchedEffect(screen, drawerVisible, activeChatId, viewModel.activeReplyChatId, voice.phase) {
        if (!voice.active) return@LaunchedEffect
        if (screen != Screen.CHAT || drawerVisible || privateSession != null) voice.stop()
        else if (activeChatId != voice.chatId) {
            if (activeChatId != null && voice.chatId == null && viewModel.activeReplyChatId == activeChatId) {
                voice.followNewChat(activeChatId)
            } else voice.stop()
        }
    }
    LaunchedEffect(viewModel.busy, voice.phase) {
        if (!viewModel.busy && voice.phase == VoicePhase.WAITING) {
            delay(150)
            if (!viewModel.busy && voice.phase == VoicePhase.WAITING) voice.fail("Voice chat paused because the reply stopped.")
        }
    }
    LaunchedEffect(voice.error) {
        voice.error?.let {
            snackbars.showSnackbar(it)
            voice.clearError()
        }
    }
    var handledShare by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(viewModel.sharedInputRevision) {
        val revision = viewModel.sharedInputRevision
        if (revision > 0 && revision != handledShare) {
            handledShare = revision
            searchTargetMessageId = null
            chatOrigin = null
            screen = Screen.CHAT
            drawer.close()
        }
    }
    LaunchedEffect(viewModel.backupPageRequested) {
        if (viewModel.backupPageRequested) {
            screen = Screen.BACKUP
            scope.launch { drawer.close() }
            viewModel.acknowledgeBackupPage()
        }
    }
    LaunchedEffect(viewModel.schedulesRequested) {
        if (viewModel.schedulesRequested) {
            scheduleTarget = null
            schedulePrefill = null
            screen = Screen.SCHEDULED_PROMPTS
            drawer.close()
            viewModel.acknowledgeSchedules()
        }
    }
    LaunchedEffect(viewModel.usageSpendRequested) {
        if (viewModel.usageSpendRequested) {
            usageSpendLaunch++
            pageState.removeState(Screen.REQUEST_ACTIVITY.name)
            screen = Screen.REQUEST_ACTIVITY
            drawer.close()
            viewModel.acknowledgeUsageSpend()
        }
    }

    LaunchedEffect(viewModel.notice) {
        viewModel.notice?.let {
            snackbars.showSnackbar(it)
            viewModel.clearNotice()
        }
    }
    LaunchedEffect(privateSession?.id) { speech.stop() }
    LaunchedEffect(viewModel, speech, voice, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.completedReplies.collect { reply ->
                if (viewModel.privateChat == null && reply.chatId == viewModel.selectedId.value) {
                    if (!voice.read(reply) && speech.autoRead) speech.speak(reply.messageId, reply.text)
                }
            }
        }
    }

    val openPicker: (String?) -> Unit = { messageId ->
        pageState.removeState(Screen.MODEL_PICKER.name)
        branchMessageId = messageId
        quickModelsOpen = true
    }
    val pickerRequirements = { source: String? ->
        if (source == null) {
            chatInputRequirements(
                privateSession?.draft ?: viewModel.draft, attachments, inputHistory,
                generation.systemPrompt, hasSummary = sendCompaction != null
            )
        } else {
            val branchMessages = transcript?.messages.orEmpty().branchMessages(source)
            val branchCompaction = branchMessages.validBranchCompaction(compaction)
            branchMessages.chatInputRequirements(branchCompaction, generation.systemPrompt)
        }
    }
    val openKeys = {
        keysFrom = screen
        screen = Screen.API_KEYS
    }
    val openAssistants = {
        assistantsFrom = screen
        screen = Screen.ASSISTANTS
    }
    val openSavedPrompts = {
        promptsFrom = screen
        screen = Screen.SAVED_PROMPTS
    }
    val openWebSearch = {
        webSearchFrom = screen
        screen = Screen.WEB_SEARCH
    }
    val openMcp = {
        mcpFrom = screen
        screen = Screen.MCP_SERVERS
    }
    val closePage = {
        if (screen == Screen.MODEL_PICKER) {
            branchMessageId = null
        }
        screen = when (screen) {
            Screen.API_KEYS -> keysFrom
            Screen.PROVIDER_MODELS -> Screen.API_KEYS
            Screen.MODELS, Screen.BACKUP, Screen.APPEARANCE, Screen.SPEECH,
            Screen.REQUEST_ACTIVITY, Screen.ACTIVE_TASKS, Screen.ABOUT -> Screen.SETTINGS
            Screen.ASSISTANTS -> assistantsFrom
            Screen.SAVED_PROMPTS -> promptsFrom
            Screen.IMAGES -> if (imagesFromBackup) {
                imagesFromBackup = false
                Screen.BACKUP
            } else Screen.CHAT
            Screen.WEB_SEARCH -> webSearchFrom
            Screen.MCP_SERVERS -> mcpFrom
            Screen.SCHEDULED_PROMPTS -> {
                schedulePrefill = null
                if (scheduleTarget == null) Screen.CHAT else {
                    scheduleTarget = null
                    Screen.REQUEST_ACTIVITY
                }
            }
            else -> Screen.CHAT
        }
    }
    val closeDrawer: () -> Unit = {
        focus.clearFocus()
        scope.launch { drawer.close() }
    }
    val hasPrivateContent = privateSession != null && (
        privateSession.draft.isNotEmpty() || privateSession.draftAttachments.isNotEmpty() ||
            storedTranscript?.messages?.isNotEmpty() == true || viewModel.busy || viewModel.importingAttachment
    )
    val guardPrivateExit: (() -> Unit) -> Unit = { proceed ->
        if (hasPrivateContent) {
            focus.clearFocus()
            confirmPrivateExit = proceed
        } else proceed()
    }
    val openChat: (String, String?) -> Unit = { chatId, messageId ->
        val origin = screen.takeIf {
            it == Screen.BOOKMARKS || it == Screen.LIBRARY || it == Screen.SCHEDULED_PROMPTS ||
                it == Screen.REQUEST_ACTIVITY || it == Screen.ACTIVE_TASKS || it == Screen.PROJECTS
        }
        guardPrivateExit {
            chatOrigin = origin
            searchTargetMessageId = messageId
            if (messageId != null) searchJump++
            viewModel.openChat(chatId)
            screen = Screen.CHAT
            closeDrawer()
        }
    }
    val openNewChat = {
        chatOrigin = null
        searchTargetMessageId = null
        viewModel.newChat()
        screen = Screen.CHAT
        closeDrawer()
    }
    val newChat = { guardPrivateExit(openNewChat) }
    val confirmShortcutExit = shortcut == LauncherShortcut.NEW_CHAT && hasPrivateContent
    LaunchedEffect(shortcut, confirmShortcutExit) {
        if (shortcut == null) return@LaunchedEffect
        quickModelsOpen = false
        branchMessageId = null
        chatCredentialProviderId = null
        showChatSettings(false)
        confirmPrivateExit = null
        when (shortcut) {
            LauncherShortcut.NEW_CHAT -> {
                if (confirmShortcutExit) return@LaunchedEffect
                openNewChat()
            }
            LauncherShortcut.IMAGES -> {
                imagesFromBackup = false
                screen = Screen.IMAGES
                closeDrawer()
            }
        }
        onShortcutHandled()
    }
    val endPrivateChat = {
        guardPrivateExit {
            focus.clearFocus()
            viewModel.endPrivateChat()
            screen = Screen.CHAT
        }
    }
    val returnToOrigin: (() -> Unit)? = chatOrigin?.takeIf { privateSession == null }?.let { origin ->
        {
            chatOrigin = null
            searchTargetMessageId = null
            screen = origin
        }
    }
    BackHandler(screen != Screen.CHAT || (!drawerVisible && (privateSession != null || returnToOrigin != null))) {
        when {
            screen != Screen.CHAT -> closePage()
            privateSession != null -> endPrivateChat()
            else -> returnToOrigin?.invoke()
        }
    }

    RelayLayout(
        screen = screen,
        drawer = drawer,
        gesturesEnabled = screen == Screen.CHAT && drawer.isOpen,
        snackbars = snackbars,
        overlaySnackbar = screen != Screen.CHAT || drawerVisible,
        drawerContent = {
            if (screen == Screen.CHAT && drawerVisible) {
                ChatPageState(pageState, "chat-drawer", privateSession?.id) {
                    ChatDrawer(
                        conversations = conversations,
                        assistants = assistants,
                        activeId = if (privateSession == null) selectedId else null,
                        busy = viewModel.busy,
                        generatingTitleFor = viewModel.generatingTitleFor,
                        searchMessages = viewModel::searchMessages,
                        onClose = closeDrawer,
                        onSettings = {
                            scope.launch {
                                drawer.close()
                                screen = Screen.SETTINGS
                            }
                        },
                        onLibrary = {
                            focus.clearFocus()
                            scope.launch {
                                drawer.close()
                                screen = Screen.LIBRARY
                            }
                        },
                        onProjects = {
                            scope.launch {
                                drawer.close()
                                screen = Screen.PROJECTS
                            }
                        },
                        onScheduledPrompts = {
                            scope.launch {
                                drawer.close()
                                scheduleTarget = null
                                schedulePrefill = null
                                screen = Screen.SCHEDULED_PROMPTS
                            }
                        },
                        onNewChat = newChat,
                        onNewPrivateChat = ({
                            guardPrivateExit {
                                searchTargetMessageId = null
                                chatOrigin = null
                                savedSettingsOpen = false
                                viewModel.newPrivateChat()
                                closeDrawer()
                            }
                        }).takeIf { viewModel.ready && !viewModel.busy && !viewModel.importingAttachment },
                        onOpen = { openChat(it, null) },
                        onOpenMessage = openChat,
                        onRename = viewModel::rename,
                        onGenerateTitle = viewModel::generateTitle,
                        onSetPinned = viewModel::setPinned,
                        onSetArchived = viewModel::setArchived,
                        onDelete = viewModel::delete,
                        onDeleteFolder = viewModel::deleteFolder,
                        onDeleteMany = viewModel::deleteConversations
                    )
                }
            }
        }
    ) {
        when (screen) {
            Screen.CHAT -> ChatPageState(pageState, Screen.CHAT.name, privateSession?.id) {
                ChatScreen(
                    model = model,
                    contextLimit = model?.let(viewModel::contextLimitFor),
                    systemPrompt = generation.systemPrompt,
                    appearance = chatAppearance.value,
                    assistantBackground = assistant?.background,
                    assistantControl = {
                        AssistantControl(
                            assistant = assistant,
                            choices = assistants,
                            canAssign = if (privateSession == null) selectedId == null else transcript?.messages.isNullOrEmpty(),
                            enabled = viewModel.ready && !viewModel.busy && (privateSession != null || selectedId == null || chat != null),
                            onAssign = viewModel::selectAssistant,
                            onManage = openAssistants,
                            onSettings = { showChatSettings(true) }
                        )
                    },
                    title = if (privateSession == null) chat?.title else "Private chat",
                    projectName = projectName,
                    composerSlot = composerSlot,
                    chatId = selectedId,
                    privateSession = privateSession,
                    loadingChat = !viewModel.ready || transcript == null,
                    messages = transcript?.messages.orEmpty(),
                    compaction = compaction,
                    compacting = activeChatId != null && activeChatId == viewModel.compactingChatId,
                    fullContextNextSend = fullContextNextSend,
                    onCompactChat = activeChatId?.takeIf {
                        model != null && model.provider in viewModel.configured && model.supportsChatInput(ModelModality.TEXT)
                    }
                        ?.let { id -> { viewModel.compactChat(id) } },
                    onToggleFullContext = activeChatId?.let { id -> { viewModel.toggleFullContextForNextSend(id) } },
                    alternatives = transcript?.alternatives.orEmpty(),
                    searchTargetMessageId = searchTargetMessageId,
                    searchJump = searchJump,
                    liveReply = liveReply,
                    draft = draft,
                    attachments = attachments,
                    inputHistory = inputHistory,
                    importingAttachment = viewModel.importingAttachment,
                    busy = viewModel.busy,
                    canStop = viewModel.canStop,
                    hasApiKeys = viewModel.configured.isNotEmpty(),
                    needsKey = model != null && model.provider !in viewModel.configured,
                    speech = speech,
                    voicePhase = voice.phase,
                    onStartVoice = startVoice.takeIf { privateSession == null && model != null && !voice.active },
                    onStopVoice = voice::stop,
                    onDraft = { viewModel.updateDraft(it, privateSession?.id, composerSlot) },
                    onAttach = viewModel::attach,
                    onAttachDraftText = { original, proposed -> viewModel.attachDraftText(selectedId, privateSession?.id, original, proposed) },
                    onRemoveAttachment = { viewModel.removeDraftAttachment(it, privateSession?.id) },
                    onSend = {
                        viewModel.send(mcpForNextSend && mcpAvailable)
                        if (viewModel.busy) mcpForNextSend = false
                    },
                    onStop = viewModel::stop,
                    onRetry = viewModel::retry,
                    onSwitchAlternative = viewModel::switchAlternative,
                    onNewChat = newChat,
                    onEndPrivateChat = endPrivateChat.takeIf { privateSession != null },
                    onOpenDrawer = {
                        focus.clearFocus()
                        scope.launch { drawer.open() }
                    },
                    onBackToOrigin = returnToOrigin,
                    onSettings = {
                        if (model == null) openKeys() else chatCredentialProviderId = model.provider.name
                    },
                    onPickModel = { openPicker(null) },
                    onPickAttachmentModel = { openPicker(null) },
                    onBranch = if (privateSession == null) ({ openPicker(it.id) }) else null,
                    onEditPrompt = viewModel::editPrompt,
                    onDeleteMessage = viewModel::deleteMessage,
                    onSchedulePrompt = if (privateSession == null) ({ message ->
                        focus.clearFocus()
                        scheduleTarget = null
                        schedulePrefill = SchedulePromptPrefill(message.text, model)
                        screen = Screen.SCHEDULED_PROMPTS
                    }) else null,
                    onBookmark = if (privateSession == null) ({
                        viewModel.setBookmark(it.conversationId, it.id, it.bookmarkedAt == null)
                    }) else null,
                    savedPrompts = savedPrompts,
                    onInsertPrompt = { viewModel.insertSavedPrompt(it, privateSession?.id) },
                    onManagePrompts = openSavedPrompts,
                    webSearchEnabled = generation.webSearch == true,
                    webSearchMode = model?.searchMode(viewModel.tavilyConfigured, privateChat = privateSession != null),
                    onConfigureSearch = openWebSearch.takeIf { privateSession == null },
                    onWebSearchChange = viewModel::updateWebSearch,
                    mcpEnabled = mcpAvailable && mcpForNextSend,
                    onMcpChange = if (mcpAvailable) ({ mcpForNextSend = it }) else null,
                    onConfigureMcp = openMcp.takeIf { privateSession == null },
                    sendError = sendIssue?.reason,
                    showFirstReplyGuide = !viewModel.hasCompletedFirstReply,
                    firstReplyFailure = sendIssue?.failure,
                    onDismissSendError = viewModel::clearSendIssue,
                    notices = { if (!drawerVisible) SnackbarHost(snackbars, Modifier.padding(horizontal = 12.dp)) }
                )
            }
            Screen.SETTINGS -> pageState.SaveableStateProvider(Screen.SETTINGS.name) {
                SettingsScreen(
                    themeName = appearance.name.lowercase().replaceFirstChar { it.uppercase() },
                    providerCount = viewModel.configured.size,
                    retryLimit = viewModel.promptRetryLimit,
                    onRetryLimit = viewModel::setPromptRetryLimit,
                    onBack = closePage,
                    onProviders = openKeys,
                    onModels = { screen = Screen.MODELS },
                    onWebSearch = openWebSearch,
                    onMcpServers = openMcp,
                    onSavedPrompts = openSavedPrompts,
                    onAppearance = { screen = Screen.APPEARANCE },
                    onAssistants = openAssistants,
                    onSpeech = { screen = Screen.SPEECH },
                    onBackup = { screen = Screen.BACKUP },
                    onRequestActivity = { usageSpendLaunch = 0; screen = Screen.REQUEST_ACTIVITY },
                    onActiveTasks = { screen = Screen.ACTIVE_TASKS },
                    onAbout = { screen = Screen.ABOUT }
                )
            }
            Screen.ABOUT -> AboutScreen(closePage)
            Screen.API_KEYS -> pageState.SaveableStateProvider(Screen.API_KEYS.name) {
                ProviderSettingsScreen(viewModel, closePage, onBrowseModels = { provider ->
                    pageState.removeState(Screen.PROVIDER_MODELS.name)
                    catalogProviderId = provider.name
                    screen = Screen.PROVIDER_MODELS
                })
            }
            Screen.PROVIDER_MODELS -> pageState.SaveableStateProvider(Screen.PROVIDER_MODELS.name) {
                val provider = catalogProviderId?.let(viewModel.providerSettings::provider)
                if (provider == null) {
                    Column {
                        PageHeader("Provider models", closePage)
                        Text("This provider is unavailable.", Modifier.padding(18.dp))
                    }
                } else {
                    ModelPicker(viewModel, selected = null, branching = false, onDismiss = closePage,
                        onSettings = closePage, catalogProvider = provider)
                }
            }
            Screen.MODELS -> pageState.SaveableStateProvider(Screen.MODELS.name) {
                ModelPicker(viewModel, model, branching = false, onDismiss = closePage, onSettings = openKeys)
            }
            Screen.REQUEST_ACTIVITY -> pageState.SaveableStateProvider(Screen.REQUEST_ACTIVITY.name) {
                val schedules by viewModel.scheduledPrompts.collectAsStateWithLifecycle(initialValue = emptyList())
                val catalogs = viewModel.models
                RequestActivityScreen(
                    onBack = closePage,
                    providerLabels = viewModel.providerSettings.customProviders.associate { it.name to it.label },
                    conversationTitles = remember(conversations) { conversations.associate { it.id to it.title } },
                    scheduleTitles = remember(schedules) { schedules.associate { it.id to it.title } },
                    availableModels = remember(catalogs, model) { catalogs.values.flatten() + listOfNotNull(model) },
                    spendLaunch = usageSpendLaunch,
                    onOpenChat = { openChat(it, null) },
                    onOpenSchedule = {
                        scheduleTarget = it
                        schedulePrefill = null
                        scheduleJump++
                        screen = Screen.SCHEDULED_PROMPTS
                    }
                )
            }
            Screen.ACTIVE_TASKS -> {
                val taskChatId = viewModel.compactingChatId ?: viewModel.activeReplyChatId
                val replyChat = conversations.firstOrNull { it.id == taskChatId }
                val titleChat = conversations.firstOrNull { it.id == viewModel.generatingTitleFor }
                val privateTask = privateSession != null && privateSession.id == taskChatId
                val openReply: (() -> Unit)? = if (replyChat != null) ({ openChat(replyChat.id, null) })
                    else if (privateTask) ({ screen = Screen.CHAT }) else null
                ActiveTasksPanel(
                    isActive = taskChatId != null,
                    canStop = viewModel.canStop,
                    generatingTitle = viewModel.generatingTitleFor != null,
                    onStop = viewModel::stop,
                    onBack = closePage,
                    replyChatTitle = replyChat?.title ?: "Private chat".takeIf { privateTask },
                    replyModelLabel = (viewModel.activeCompactionModel ?: viewModel.activeReplyModel)?.label,
                    titleChatTitle = titleChat?.title,
                    titleModelLabel = viewModel.activeTitleModel?.label,
                    onOpenReply = openReply,
                    onOpenTitle = titleChat?.let { taskChat -> { openChat(taskChat.id, null) } },
                    compacting = viewModel.compactingChatId != null
                )
            }
            Screen.APPEARANCE -> ChatAppearanceSettings(chatAppearance, appearance, closePage)
            Screen.SPEECH -> SpeechSettings(speech, closePage)
            Screen.ASSISTANTS -> pageState.SaveableStateProvider(Screen.ASSISTANTS.name) {
                AssistantsScreen(assistants, viewModel, closePage, openKeys)
            }
            Screen.SAVED_PROMPTS -> SavedPromptsScreen(savedPrompts, viewModel, closePage)
            Screen.SCHEDULED_PROMPTS -> pageState.SaveableStateProvider(
                if (scheduleTarget == null) Screen.SCHEDULED_PROMPTS.name else "request-schedule"
            ) {
                ScheduledPromptsScreen(viewModel, model.takeIf { privateSession == null },
                    onOpenChat = { openChat(it, null) }, chatIds = conversations.mapTo(hashSetOf()) { it.id },
                    onProviders = openKeys, onBack = closePage,
                    savedPrompts = savedPrompts, onManagePrompts = openSavedPrompts,
                    targetScheduleId = scheduleTarget, scheduleJump = scheduleJump,
                    promptPrefill = schedulePrefill, onPromptPrefillHandled = { schedulePrefill = null })
            }
            Screen.IMAGES -> pageState.SaveableStateProvider(Screen.IMAGES.name) {
                ImagesScreen(viewModel, onProviders = openKeys, onBack = closePage, startInHistory = imagesFromBackup)
            }
            Screen.LIBRARY -> pageState.SaveableStateProvider(Screen.LIBRARY.name) {
                LibraryScreen(
                    viewModel = viewModel,
                    savedPrompts = savedPrompts,
                    onOpenBookmark = { openChat(it.conversationId, it.messageId) },
                    onProviders = openKeys,
                    onBack = closePage
                )
            }
            Screen.WEB_SEARCH -> WebSearchSettings(viewModel, closePage)
            Screen.MCP_SERVERS -> McpSettingsScreen(viewModel, closePage)
            Screen.PROJECTS -> pageState.SaveableStateProvider(Screen.PROJECTS.name) {
                ProjectsScreen(
                    viewModel, folderState, conversations, onBack = closePage, onProviders = openKeys,
                    onOpenChat = { openChat(it, null) },
                    onNewChat = { id ->
                        guardPrivateExit {
                            chatOrigin = Screen.PROJECTS
                            searchTargetMessageId = null
                            viewModel.newProjectChat(id)
                            screen = Screen.CHAT
                        }
                    }
                )
            }
            Screen.BOOKMARKS -> pageState.SaveableStateProvider(Screen.BOOKMARKS.name) {
                BookmarksScreen(
                    observeBookmarks = viewModel::bookmarks,
                    canRemove = !viewModel.busy,
                    onOpen = { openChat(it.conversationId, it.messageId) },
                    onRemove = { viewModel.setBookmark(it.conversationId, it.messageId, false) },
                    onBack = closePage
                )
            }
            Screen.BACKUP -> pageState.SaveableStateProvider(Screen.BACKUP.name) {
                BackupScreen(folders = folderState, onBack = closePage, onOpenImages = {
                    pageState.removeState(Screen.IMAGES.name)
                    imagesFromBackup = true
                    screen = Screen.IMAGES
                })
            }
            Screen.MODEL_PICKER -> ChatPageState(pageState, Screen.MODEL_PICKER.name, privateSession?.id) {
                val source = branchMessageId
                val requirements = pickerRequirements(source)
                ModelPicker(
                    viewModel = viewModel,
                    selected = model,
                    branching = branchMessageId != null,
                    onDismiss = closePage,
                    onSettings = openKeys,
                    requiredInputs = requirements.inputs,
                    onSelect = { choice ->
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
    }
    if (screen == Screen.CHAT && quickModelsOpen) {
        val source = branchMessageId
        QuickModelPicker(
            viewModel = viewModel,
            current = model,
            requiredInputs = pickerRequirements(source).inputs,
            branching = source != null,
            onBrowse = {
                quickModelsOpen = false
                screen = Screen.MODEL_PICKER
            },
            onDismiss = {
                quickModelsOpen = false
                branchMessageId = null
            },
            onSelect = { choice ->
                quickModelsOpen = false
                branchMessageId = null
                if (source == null) viewModel.selectModel(choice)
                else selectedId?.let { id ->
                    searchTargetMessageId = null
                    viewModel.branch(id, source, choice)
                }
            }
        )
    }
    chatCredentialProviderId?.let(viewModel.providerSettings::provider)?.let { provider ->
        ProviderCredentialDialog(viewModel, provider) { chatCredentialProviderId = null }
    }
    AskSelectedTextDialog(viewModel, savedPrompts)
    viewModel.mcpApproval?.let { request ->
        McpApprovalDialog(request) { allowed -> viewModel.answerMcpApproval(request, allowed) }
    }
    if (confirmShortcutExit || confirmPrivateExit != null) {
        val dismiss = {
            if (confirmShortcutExit) onShortcutHandled()
            confirmPrivateExit = null
        }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("End private chat?") },
            text = { Text("Ending this private chat discards its messages, draft, and attachments.") },
            confirmButton = {
                TextButton(onClick = {
                    val proceed = if (confirmShortcutExit) openNewChat else confirmPrivateExit
                    dismiss()
                    proceed?.invoke()
                }) { Text("End private chat") }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text("Keep private chat") } }
        )
    }
    if (screen == Screen.CHAT && chatSettingsOpen) {
        PrivateComposition(privateSession?.id) {
            ChatSettingsDialog(
                overrides = privateSession?.overrides ?: if (selectedId == null) viewModel.draftOverrides
                else GenerationPreferences.decode(chat?.assistantOverrides),
                assistant = assistant,
                modelOverride = privateSession?.modelOverride ?: chat?.assistantModelOverride ?: viewModel.hasDraftModelOverride,
                onDismiss = { showChatSettings(false) },
                onSave = { overrides, resetModel ->
                    viewModel.saveChatOverrides(selectedId, overrides, resetModel)
                    showChatSettings(false)
                }
            )
        }
    }
}

@Composable
private fun ChatPageState(
    state: SaveableStateHolder, page: String, privateId: String?, content: @Composable () -> Unit
) {
    if (privateId == null) state.SaveableStateProvider(page, content)
    else PrivateComposition(privateId, content)
}

@Composable
private fun PrivateComposition(privateId: String?, content: @Composable () -> Unit) {
    if (privateId == null) content()
    else key(privateId) { CompositionLocalProvider(LocalSaveableStateRegistry provides null, content = content) }
}

@Composable
private fun RelayLayout(
    screen: Screen,
    drawer: DrawerState,
    gesturesEnabled: Boolean,
    snackbars: SnackbarHostState,
    overlaySnackbar: Boolean,
    drawerContent: @Composable () -> Unit,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val drawerWidth = (maxWidth - 36.dp).coerceIn(0.dp, 344.dp)
            ModalNavigationDrawer(
                drawerState = drawer,
                gesturesEnabled = gesturesEnabled,
                drawerContent = {
                    ModalDrawerSheet(
                        drawerState = drawer,
                        modifier = Modifier.width(drawerWidth),
                        drawerContainerColor = colors.surfaceContainerLowest,
                        content = { drawerContent() }
                    )
                }
            ) {
                Box(Modifier.safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 660.dp).fillMaxSize().enterOnChange(screen)) { content() }
                }
            }
            if (overlaySnackbar) {
                SnackbarHost(
                    snackbars,
                    Modifier.align(Alignment.BottomCenter).safeDrawingPadding().imePadding()
                        .widthIn(max = 660.dp).padding(start = 12.dp, end = 12.dp, bottom = if (drawer.isOpen) 56.dp else 0.dp)
                )
            }
        }
    }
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
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlyphButton(
    shape: GlyphShape,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    iconSize: Dp = 20.dp
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        enableUserInput = enabled
    ) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.defaultMinSize(48.dp, 48.dp)) {
            Glyph(shape, if (enabled) tint else tint.copy(alpha = 0.38f), iconSize, label)
        }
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

@Composable
internal fun ActionMenuItem(icon: GlyphShape, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { Glyph(icon, LocalContentColor.current) },
        enabled = enabled,
        onClick = onClick
    )
}
