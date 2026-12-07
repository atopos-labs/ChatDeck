package com.relaychat.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.relaychat.data.ChatAttachment
import com.relaychat.data.Message
import com.relaychat.data.MessageStatus
import com.relaychat.data.Role
import com.relaychat.data.decodeAttachments
import java.text.NumberFormat

@Composable
internal fun ChatContextMeter(limit: Int, messages: List<Message>, draft: String, attachments: List<ChatAttachment>) {
    val historyCharacters = remember(messages) {
        messages.asSequence().filter { it.role == Role.USER || it.status == MessageStatus.COMPLETE }.sumOf { message ->
            val textFiles = runCatching { decodeAttachments(message.attachmentData) }.getOrDefault(emptyList()).filter { it.isText }
            message.text.length.toLong() + textFiles.sumOf { it.size }
        }
    }
    // The active provider remains the authority for tokenization. Use an estimate for this prospective request.
    val characters = historyCharacters + draft.length + attachments.filter { it.isText }.sumOf { it.size }
    val estimate = (characters + 3) / 4
    val numbers = remember { NumberFormat.getIntegerInstance() }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 6.dp)) {
        Text(
            "Estimated text context ${numbers.format(estimate)} / ${numbers.format(limit)} tokens",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(progress = { (estimate.toFloat() / limit).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
    }
}
