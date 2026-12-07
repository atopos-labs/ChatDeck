package com.relaychat.data.backup

import com.relaychat.data.ChatAttachment
import com.relaychat.data.Conversation
import com.relaychat.data.Message
import com.relaychat.data.MessageStatus
import com.relaychat.data.encodeAttachments

internal data class BackupMergePlan(
    val conversations: List<Conversation>,
    val messages: List<Message>,
    val conversationsUnchanged: Int,
    val conversationsConflicted: Int,
    val messagesSkippedInExistingChats: Int,
    val messagesSkippedByIdConflict: Int
) {
    val messagesSkipped: Int
        get() = messagesSkippedInExistingChats + messagesSkippedByIdConflict
}

/**
 * Resolves a backup against the data already on this device without touching existing rows.
 *
 * Chats are matched by ID. A matching chat with identical logical content is already present; a
 * matching chat with different content is a conflict and the device copy wins. Messages are only
 * restored for chats that are added, because merging messages into an existing conversation could
 * resurrect deleted messages or reorder a chat. Messages whose ID already exists are skipped.
 * Attachments are folded into their message's `attachmentData` only when that message is inserted.
 *
 * A version 1 document predates timestamps, custom-provider references, folders, and attachments.
 * Those fields are not compared for version 1 so restoring an old backup remains a no-op instead
 * of reporting every chat as a conflict.
 *
 * Conversations are returned before messages so the caller can insert them in foreign-key order.
 */
internal fun planMerge(
    snapshot: BackupSnapshot,
    existingConversations: List<Conversation>,
    existingMessages: List<Message>
): BackupMergePlan {
    val existingConversationsById = existingConversations.associateBy { it.id }
    val existingMessageIds = existingMessages.mapTo(HashSet(existingMessages.size)) { it.id }
    val newConversationIds = HashSet<String>()
    val conversationsToInsert = ArrayList<Conversation>()
    var unchanged = 0
    var conflicted = 0

    snapshot.conversations.forEach { backup ->
        val current = existingConversationsById[backup.id]
        when {
            current == null -> {
                conversationsToInsert += backup.toConversation()
                newConversationIds += backup.id
            }
            current.matches(backup, snapshot.formatVersion) -> unchanged++
            else -> conflicted++
        }
    }

    val messagesByConversation = snapshot.messages.groupBy { it.conversationId }
    val attachmentsByMessage = snapshot.attachments.groupBy { it.messageId }
    val messagesToInsert = ArrayList<Message>()
    var messagesSkippedInExistingChats = 0
    var messagesSkippedByIdConflict = 0
    snapshot.conversations.forEach { conversation ->
        val messages = messagesByConversation[conversation.id].orEmpty().sortedBy { it.position }
        if (conversation.id !in newConversationIds) {
            messagesSkippedInExistingChats += messages.size
            return@forEach
        }
        messages.forEach { message ->
            if (existingMessageIds.add(message.id)) {
                messagesToInsert += message.toMessage(attachmentsByMessage[message.id].orEmpty())
            } else {
                messagesSkippedByIdConflict++
            }
        }
    }

    return BackupMergePlan(
        conversations = conversationsToInsert,
        messages = messagesToInsert,
        conversationsUnchanged = unchanged,
        conversationsConflicted = conflicted,
        messagesSkippedInExistingChats = messagesSkippedInExistingChats,
        messagesSkippedByIdConflict = messagesSkippedByIdConflict
    )
}

private fun Conversation.matches(backup: BackupConversation, version: Int): Boolean =
    title == backup.title &&
        provider == backup.provider &&
        modelId == backup.modelId &&
        modelLabel == backup.modelLabel &&
        updatedAt == backup.updatedAt &&
        pinned == backup.pinned &&
        (version < 2 || (createdAt == backup.createdAt && customProviderId == backup.customProviderId))

private fun BackupConversation.toConversation() = Conversation(
    id = id,
    title = title,
    provider = provider,
    modelId = modelId,
    modelLabel = modelLabel,
    updatedAt = updatedAt,
    pinned = pinned,
    createdAt = createdAt,
    customProviderId = customProviderId
)

private fun BackupMessage.toMessage(attachments: List<BackupAttachment>) = Message(
    id = id,
    conversationId = conversationId,
    position = position,
    role = role,
    text = text,
    status = status.normalized(),
    error = error,
    attachmentData = encodeAttachments(attachments.map { attachment ->
        ChatAttachment(attachment.id, attachment.name, attachment.mediaType, attachment.size)
    }),
    createdAt = createdAt
)

internal fun MessageStatus.normalized(): MessageStatus =
    if (this == MessageStatus.STREAMING) MessageStatus.STOPPED else this
