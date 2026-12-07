package com.relaychat.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.TextView
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.relaychat.LiveReply
import com.relaychat.R
import com.relaychat.data.ChatModel
import com.relaychat.data.Message
import com.relaychat.data.MessageStatus
import com.relaychat.data.Provider
import com.relaychat.data.Role as MessageRole
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin

@Composable
fun ChatScreen(
    model: ChatModel,
    title: String?,
    loadingChat: Boolean,
    messages: List<Message>,
    searchTargetMessageId: String?,
    liveReply: LiveReply?,
    draft: String,
    busy: Boolean,
    canStop: Boolean,
    needsKey: Boolean,
    onDraft: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onPrompt: (String) -> Unit,
    onNewChat: () -> Unit,
    onHistory: () -> Unit,
    onSettings: () -> Unit,
    onPickModel: () -> Unit,
    onBranch: (Message) -> Unit
) {
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val demo = model.provider == Provider.DEMO

    Column(Modifier.fillMaxSize()) {
        ChatHeader(title != null, busy, onHistory, onNewChat)
        ModelControl(model, !busy && !loadingChat) {
            focus.clearFocus()
            onPickModel()
        }
        if (needsKey) {
            Surface(
                Modifier.padding(start = 18.dp, end = 18.dp, top = 8.dp),
                color = colors.primaryContainer,
                shape = RoundedCornerShape(11.dp)
            ) {
                Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
                    Text("Add an API key for " + model.provider.label + " to use this model.", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = onSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Open API keys")
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                loadingChat -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ReplyDots("Loading chat")
                }
                messages.isEmpty() -> Welcome(demo, !busy && !needsKey, onSettings) {
                    focus.clearFocus()
                    onPrompt(it)
                }
                else -> ConversationThread(title, messages, searchTargetMessageId, liveReply, busy, onRetry, onBranch)
            }
        }
        Composer(
            draft = draft,
            busy = busy,
            canStop = canStop,
            ready = !loadingChat && !needsKey,
            onDraft = onDraft,
            onSend = { focus.clearFocus(); onSend() },
            onStop = onStop
        )
    }
}

@Composable
private fun ChatHeader(hasChat: Boolean, busy: Boolean, onHistory: () -> Unit, onNewChat: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val outlined = ButtonDefaults.outlinedButtonColors(containerColor = colors.surface, contentColor = colors.onSurface)
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 16.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (hasChat) {
                TextButton(onClick = onHistory, modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 5.dp)) {
                    ActionLabel(GlyphShape.BACK, "Chats")
                }
                OutlinedButton(
                    onClick = onNewChat, enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(11.dp), colors = outlined,
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    ActionLabel(GlyphShape.PLUS, "New chat")
                }
            } else {
                Row(Modifier.weight(1f).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    BrandMark(32.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                }
                OutlinedButton(
                    onClick = onHistory, modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(11.dp), colors = outlined,
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    ActionLabel(GlyphShape.CHAT, "Chats")
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}

@Composable
private fun ModelControl(model: ChatModel, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val demo = model.provider == Provider.DEMO
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 14.dp),
        shape = RoundedCornerShape(12.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outline)
    ) {
        Row(
            Modifier.heightIn(min = 50.dp).padding(horizontal = 12.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Glyph(GlyphShape.DECK, colors.primary)
            Text(
                if (demo) "Demo model" else model.label,
                Modifier.weight(1f),
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                if (demo) "Offline" else model.provider.label,
                style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 120.dp)
            )
            Glyph(GlyphShape.DOWN, colors.onSurfaceVariant, 17.dp, "Choose a model")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Welcome(demo: Boolean, enabled: Boolean, onSettings: () -> Unit, onPrompt: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 18.dp)
    ) {
        Text("Start a chat", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(5.dp))
        Text(
            if (demo) "Try a sample prompt in the offline demo." else "Write a message or try a sample prompt.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant
        )
        Spacer(Modifier.height(18.dp))
        Surface(
            shape = RoundedCornerShape(13.dp),
            border = BorderStroke(1.dp, colors.outline),
            color = colors.surface
        ) {
            Column {
                starters.forEachIndexed { index, (prompt, icon) ->
                    if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                    Surface(onClick = { onPrompt(prompt) }, enabled = enabled, color = colors.surface) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                Modifier.size(30.dp).background(colors.primaryContainer, RoundedCornerShape(7.dp)),
                                contentAlignment = Alignment.Center
                            ) { Glyph(icon, colors.primary, 18.dp) }
                            Text(
                                prompt, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                                color = if (enabled) colors.onSurface else colors.onSurfaceVariant
                            )
                            Glyph(GlyphShape.RIGHT, colors.onSurfaceVariant, 16.dp)
                        }
                    }
                }
            }
        }
        if (demo) {
            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = colors.outlineVariant)
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.align(Alignment.CenterVertically).padding(vertical = 5.dp)) {
                    Text("Live replies", style = MaterialTheme.typography.titleMedium)
                    Text("Use your own provider key", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                TextButton(
                    onClick = onSettings, modifier = Modifier.align(Alignment.CenterVertically).heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 5.dp)
                ) {
                    Glyph(GlyphShape.KEY, colors.primary, 18.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("Add API key", textDecoration = TextDecoration.Underline)
                }
            }
        }
    }
}

private val starters = listOf(
    "Plan a rainy weekend" to GlyphShape.RAIN,
    "Explain what an API is" to GlyphShape.CODE,
    "Write a thank-you note" to GlyphShape.NOTE
)

@Composable
private fun Composer(
    draft: String,
    busy: Boolean,
    canStop: Boolean,
    ready: Boolean,
    onDraft: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    Column {
        HorizontalDivider(color = colors.outlineVariant)
        Surface(
            Modifier.fillMaxWidth().padding(horizontal = 17.dp, vertical = 10.dp),
            shape = RoundedCornerShape(13.dp),
            color = colors.surface,
            border = BorderStroke(if (focused) 2.dp else 1.dp, if (focused) colors.primary else colors.outline)
        ) {
            Row(Modifier.padding(start = 13.dp, end = 5.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.Bottom) {
                BasicTextField(
                    value = draft,
                    onValueChange = onDraft,
                    modifier = Modifier.weight(1f).onFocusChanged { focused = it.hasFocus }
                        .semantics { contentDescription = "Message" },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    maxLines = 5,
                    decorationBox = { field ->
                        Box(Modifier.heightIn(min = 48.dp).padding(end = 8.dp, top = 9.dp, bottom = 9.dp), contentAlignment = Alignment.CenterStart) {
                            if (draft.isEmpty()) {
                                Text(
                                    stringResource(R.string.message_placeholder),
                                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium
                                )
                            }
                            field()
                        }
                    }
                )
                Button(
                    onClick = if (busy) onStop else onSend,
                    enabled = if (busy) canStop else ready && draft.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (busy) colors.primary else colors.secondary,
                        contentColor = if (busy) colors.onPrimary else colors.onSecondary,
                        disabledContainerColor = colors.primaryContainer,
                        disabledContentColor = colors.onSurfaceVariant
                    ),
                    contentPadding = PaddingValues(horizontal = 15.dp, vertical = 8.dp)
                ) {
                    Text(if (busy) "Stop" else "Send")
                }
            }
        }
    }
}

@Composable
private fun ConversationThread(
    title: String?,
    messages: List<Message>,
    searchTargetMessageId: String?,
    liveReply: LiveReply?,
    busy: Boolean,
    onRetry: () -> Unit,
    onBranch: (Message) -> Unit
) {
    val targetIndex = remember(messages, searchTargetMessageId) {
        if (searchTargetMessageId == null) -1 else messages.indexOfFirst { it.id == searchTargetMessageId }
    }
    val titleItems = if (title == null) 0 else 1
    val list = rememberLazyListState(initialFirstVisibleItemIndex = if (targetIndex < 0) 0 else targetIndex + titleItems)
    val dragged by list.interactionSource.collectIsDraggedAsState()
    val chatId = messages.first().conversationId
    val lastMessageId = messages.last().id
    val outline = MaterialTheme.colorScheme.outline
    var follow by rememberSaveable(chatId) { mutableStateOf(targetIndex < 0) }
    var previousLastMessageId by remember(chatId) { mutableStateOf(lastMessageId) }

    LaunchedEffect(dragged, list.canScrollForward) {
        if (dragged) follow = false
        else if (list.layoutInfo.totalItemsCount > 0 && !list.canScrollForward) follow = true
    }
    LaunchedEffect(lastMessageId) {
        if (previousLastMessageId != lastMessageId) {
            previousLastMessageId = lastMessageId
            follow = true
        }
    }
    LaunchedEffect(lastMessageId, liveReply?.text?.length, follow, messages.last().status, titleItems) {
        if (follow && !dragged) list.scrollToItem(messages.size + titleItems)
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = list,
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (title != null) {
            item(key = "title") {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            }
        }
        itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
            val live = liveReply?.takeIf { it.messageId == message.id && message.status == MessageStatus.STREAMING }
            val highlight = if (message.id == searchTargetMessageId) {
                Modifier.border(1.dp, outline, RoundedCornerShape(13.dp)).padding(8.dp)
            } else Modifier
            Box(highlight) {
                MessageItem(message, live?.text ?: message.text, !busy, index == messages.lastIndex, onRetry, onBranch)
            }
        }
        item { Spacer(Modifier.height(2.dp)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageItem(
    message: Message,
    text: String,
    idle: Boolean,
    isLast: Boolean,
    onRetry: () -> Unit,
    onBranch: (Message) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current

    if (message.role == MessageRole.USER) {
        Column(Modifier.fillMaxWidth().padding(start = 15.dp), horizontalAlignment = Alignment.End) {
            Text("You", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                GlyphButton(GlyphShape.BRANCH, "Try this prompt with another model", { onBranch(message) }, enabled = idle, tint = colors.primary, iconSize = 17.dp)
                Surface(
                    modifier = Modifier.weight(1f, fill = false),
                    color = colors.primaryContainer,
                    shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = 14.dp, bottomEnd = 4.dp)
                ) {
                    SelectionContainer {
                        Text(
                            text, Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                            color = colors.onPrimaryContainer, style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }
        }
        return
    }

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandMark(25.dp, filled = false)
            Spacer(Modifier.width(7.dp))
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
        Spacer(Modifier.height(7.dp))
        if (text.isNotEmpty()) Markdown(text)
        when (message.status) {
            MessageStatus.STREAMING -> ReplyDots("Waiting for reply")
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
        if (message.status != MessageStatus.STREAMING) {
            HorizontalDivider(Modifier.padding(top = 9.dp, bottom = 2.dp), color = colors.outlineVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                if (text.isNotEmpty()) {
                    ReplyAction(GlyphShape.COPY, "Copy", enabled = true) {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val label = context.getString(R.string.reply_clip_label, context.getString(R.string.app_name))
                        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
                    }
                }
                ReplyAction(GlyphShape.BRANCH, "Try another model", idle) { onBranch(message) }
                if (isLast) ReplyAction(GlyphShape.RETRY, "Retry", idle, onRetry)
            }
        }
    }
}

@Composable
private fun ReplyAction(icon: GlyphShape, label: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 7.dp, vertical = 5.dp)
    ) {
        ActionLabel(icon, label, compact = true)
    }
}

@Composable
private fun Markdown(text: String) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val bodyColor = colors.onSurface.toArgb()
    val linkColor = colors.primary.toArgb()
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
                textSize = 17f
                setLineSpacing(0f, 1.25f)
                includeFontPadding = false
                setTextIsSelectable(true)
            }
        },
        update = { view ->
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
private fun ReplyDots(label: String) {
    val color = MaterialTheme.colorScheme.primary
    val pulse by rememberInfiniteTransition(label = "Reply activity").animateFloat(
        initialValue = 0.35f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(550), RepeatMode.Reverse), label = "Pulse"
    )
    Canvas(Modifier.size(30.dp, 17.dp).semantics { contentDescription = label }) {
        for (index in 0..2) {
            drawCircle(
                color.copy(alpha = (pulse - (index * 0.14f)).coerceAtLeast(0.18f)),
                radius = 2.dp.toPx(),
                center = Offset((4 + index * 9).dp.toPx(), size.height / 2)
            )
        }
    }
}
