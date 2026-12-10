package com.relaychat.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.relaychat.data.ChatAttachment
import com.relaychat.data.ChatCompaction
import com.relaychat.data.COMPACTION_RECENT_TURNS
import com.relaychat.data.Message
import com.relaychat.data.Role
import com.relaychat.data.compactionPrefix
import com.relaychat.data.chatContextHistory
import com.relaychat.data.recentMessages
import java.text.NumberFormat

@Composable
internal fun ChatContextMeter(
    chatId: String?, limit: Int?, messages: List<Message>, draft: String, attachments: List<ChatAttachment>,
    systemPrompt: String?, includesText: Boolean,
    compaction: ChatCompaction?, compacting: Boolean, fullContextNextSend: Boolean, enabled: Boolean,
    onCompact: (() -> Unit)?, onToggleFullContext: (() -> Unit)?
) {
    val olderTurns = remember(messages, compaction) {
        messages.compactionPrefix().recentMessages(compaction).any { it.role == Role.USER }
    }
    val canCompact = onCompact != null && olderTurns
    val fullHistory = remember(messages) { messages.chatContextHistory(null) }
    val requestHistory = remember(messages, compaction, fullHistory) {
        if (compaction == null) fullHistory else messages.chatContextHistory(compaction)
    }
    val before = fullHistory.estimate(draft, attachments, systemPrompt, includesText)
    val after = requestHistory.estimate(draft, attachments, systemPrompt, includesText)
    val next = if (fullContextNextSend) before else after
    val hasMedia = next.mediaFiles > 0
    if ((limit == null || !includesText) && !hasMedia && compaction == null && !canCompact && !compacting && !fullContextNextSend) return

    var showOptions by remember(chatId) { mutableStateOf(false) }
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val capacity = limit?.takeUnless { hasMedia }?.let { " / ${numbers.format(it)}" }.orEmpty()
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 6.dp)) {
        if (includesText) {
            val unit = if (capacity.isEmpty() && next.textTokens == 1L) "token" else "tokens"
            Text("Estimated text context ${numbers.format(next.textTokens)}$capacity $unit",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (hasMedia) {
            val files = if (next.mediaFiles == 1) "1 media attachment" else "${next.mediaFiles} media attachments"
            Text("$files · media tokens unknown", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (limit != null && limit > 0 && includesText && !hasMedia) {
            Spacer(Modifier.height(4.dp))
            val fraction = animateFloatAsState((next.textTokens.toFloat() / limit).coerceIn(0f, 1f),
                tween(CONTENT_MOTION_MS), label = "Context usage")
            LinearProgressIndicator(progress = { fraction.value }, modifier = Modifier.fillMaxWidth())
        }
        if (fullContextNextSend) {
            Text("Full context will be used for the next send", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (compaction != null || canCompact || compacting || fullContextNextSend) {
            TextButton(onClick = { showOptions = true }, enabled = enabled && !compacting) {
                Text(if (compacting) "Compacting chat…" else if (canCompact) "Compact chat" else "Chat context")
            }
        }
    }

    if (showOptions) {
        val close = { showOptions = false }
        AlertDialog(
            onDismissRequest = close,
            title = { Text(if (canCompact) "Compact chat" else "Chat context") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (compaction != null && includesText) {
                        Text("Estimated text tokens before compaction ${numbers.format(before.textTokens)}")
                        Text("Estimated text tokens after compaction ${numbers.format(after.textTokens)}")
                    }
                    if (canCompact) {
                        Text("Your selected model summarizes older text using API tokens. The latest $COMPACTION_RECENT_TURNS user turns and replies stay verbatim. Older media is represented by filenames.")
                    }
                    if (limit != null) Text("Automatic compaction uses estimated text tokens. Media tokens depend on the provider.")
                    if (hasMedia) Text("The total context size is unknown because this request includes media.")
                    Text("The full transcript stays available to read and search.")
                    if ((compaction != null || fullContextNextSend) && onToggleFullContext != null) {
                        TextButton(onClick = { close(); onToggleFullContext() }, enabled = enabled) {
                            Text(if (fullContextNextSend) "Cancel full context for next send" else "Use full context for next send")
                        }
                    }
                }
            },
            confirmButton = {
                if (canCompact) {
                    TextButton(onClick = { close(); onCompact?.invoke() }, enabled = enabled) { Text("Compact") }
                } else TextButton(onClick = close) { Text("Done") }
            },
            dismissButton = if (canCompact) ({ TextButton(onClick = close) { Text("Cancel") } }) else null
        )
    }
}
