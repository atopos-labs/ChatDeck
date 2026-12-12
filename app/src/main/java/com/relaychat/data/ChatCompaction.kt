package com.relaychat.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import java.nio.ByteBuffer
import java.security.MessageDigest

internal const val COMPACTION_RECENT_TURNS = 4

@Entity(foreignKeys = [ForeignKey(
    entity = Conversation::class,
    parentColumns = ["id"],
    childColumns = ["conversationId"],
    onDelete = ForeignKey.CASCADE
)])
data class ChatCompaction(
    @PrimaryKey val conversationId: String,
    val throughPosition: Int,
    val fingerprint: String,
    val summary: String
) {
    internal fun matches(prefix: List<Message>): Boolean =
        prefix.lastOrNull()?.let { it.conversationId == conversationId && it.position == throughPosition } == true &&
            prefix.compactionFingerprint() == fingerprint

    internal fun asTurn() = ChatTurn(Role.USER,
        "Summary of earlier conversation for reference:\n$summary\n\nEnd of earlier conversation summary.")
}

internal fun List<Message>.compactionPrefix(recentTurns: Int = COMPACTION_RECENT_TURNS): List<Message> {
    val firstRecent = asReversed().asSequence().filter { it.role == Role.USER }
        .drop(recentTurns - 1).firstOrNull() ?: return emptyList()
    return takeWhile { it.position < firstRecent.position }.takeIf { prefix -> prefix.any { it.role == Role.USER } }.orEmpty()
}

internal fun List<Message>.validCompaction(compaction: ChatCompaction?): ChatCompaction? =
    compaction?.takeIf { it.matches(takeWhile { message -> message.position <= it.throughPosition }) }

internal fun List<Message>.branchPromptIndex(index: Int): Int {
    val chosen = getOrNull(index) ?: return -1
    if (chosen.role == Role.USER) return index
    val prompt = getOrNull(index - 1) ?: return -1
    return if (prompt.role == Role.USER && prompt.position == chosen.position - 1) index - 1 else -1
}

internal fun List<Message>.branchMessages(messageId: String): List<Message> =
    take(branchPromptIndex(indexOfFirst { it.id == messageId }) + 1)

internal fun List<Message>.validBranchCompaction(saved: ChatCompaction?): ChatCompaction? =
    validCompaction(saved)?.takeIf { last().position > it.throughPosition }

internal fun List<Message>.compactionForBranch(saved: ChatCompaction?, cloned: List<Message>): ChatCompaction? {
    val active = validBranchCompaction(saved) ?: return null
    val clonedPrefix = cloned.take(size - recentMessages(active).size)
    val lastSummarizedMessage = clonedPrefix.last()
    return active.copy(
        conversationId = lastSummarizedMessage.conversationId,
        throughPosition = lastSummarizedMessage.position,
        fingerprint = clonedPrefix.compactionFingerprint()
    )
}

internal fun List<Message>.recentMessages(active: ChatCompaction?): List<Message> =
    if (active == null) this else dropWhile { it.position <= active.throughPosition }

internal fun List<Message>.requestMessages(): List<Message> =
    filter { it.role == Role.USER || it.status == MessageStatus.COMPLETE }.dropWhile { it.role == Role.ASSISTANT }

internal fun List<Message>.compactionFingerprint(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val size = ByteBuffer.allocate(Int.SIZE_BYTES)
    for (message in this) {
        for (field in listOf(message.id, message.position.toString(), message.role.name, message.status.name,
            message.text, message.attachmentData)) {
            val bytes = field.toByteArray(Charsets.UTF_8)
            digest.update(size.putInt(0, bytes.size).array())
            digest.update(bytes)
        }
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
}

internal fun List<Message>.textContextCharacters(): Long = requestMessages().sumOf { message ->
    val textFiles = runCatching { decodeAttachments(message.attachmentData) }.getOrDefault(emptyList()).filter { it.isText }
    message.text.length.toLong() + textFiles.sumOf { it.size }
}

internal fun estimatedTextTokens(characters: Long): Long = (characters + 3) / 4

internal fun pendingTextContextCharacters(prompt: String, attachments: List<ChatAttachment>, systemPrompt: String?): Long =
    prompt.trim().length.toLong() + attachments.filter { it.isText }.sumOf { it.size } + systemPrompt.orEmpty().length

internal fun List<Message>.compactedTextContextCharacters(active: ChatCompaction?): Long =
    recentMessages(active).textContextCharacters() + (active?.asTurn()?.text?.length ?: 0)

internal data class ChatContextEstimate(val textTokens: Long, val mediaFiles: Int)

internal data class ChatContextHistory(val textCharacters: Long, val mediaFiles: Int) {
    fun estimate(
        prompt: String, attachments: List<ChatAttachment>, systemPrompt: String?, includeText: Boolean = true
    ): ChatContextEstimate {
        val textTokens = if (includeText) {
            estimatedTextTokens(textCharacters + pendingTextContextCharacters(prompt, attachments, systemPrompt))
        } else 0
        return ChatContextEstimate(textTokens, mediaFiles + attachments.count { !it.isText })
    }
}

internal fun List<Message>.chatContextHistory(active: ChatCompaction?): ChatContextHistory {
    val history = recentMessages(active).requestMessages()
    val files = history.flatMap { runCatching { decodeAttachments(it.attachmentData) }.getOrDefault(emptyList()) }
    val characters = history.sumOf { it.text.length.toLong() } + files.filter { it.isText }.sumOf { it.size } +
        (active?.asTurn()?.text?.length ?: 0)
    return ChatContextHistory(characters, files.count { !it.isText })
}

internal fun shouldAutoCompact(contextLimit: Int?, inputTokens: Long, reservedOutputTokens: Int): Boolean {
    if (contextLimit == null || contextLimit <= 0) return false
    val threshold = (contextLimit * 85L + 99) / 100
    val remainingInput = (contextLimit.toLong() - reservedOutputTokens).coerceAtLeast(1)
    return inputTokens >= minOf(threshold, remainingInput)
}

internal fun compactionChunks(excerpts: Sequence<String>, maxChars: Int): Sequence<String> = sequence {
    require(maxChars >= 2)
    val chunk = StringBuilder()
    for (excerpt in excerpts) {
        var start = 0
        while (start < excerpt.length) {
            var end = start + (maxChars - chunk.length).coerceAtMost(excerpt.length - start)
            if (end < excerpt.length && excerpt[end].isLowSurrogate() && end > start && excerpt[end - 1].isHighSurrogate()) end--
            chunk.append(excerpt, start, end)
            start = end
            if (start < excerpt.length || chunk.length == maxChars) {
                yield(chunk.toString())
                chunk.clear()
            }
        }
    }
    if (chunk.isNotEmpty()) yield(chunk.toString())
}
