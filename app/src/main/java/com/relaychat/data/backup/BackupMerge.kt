package com.relaychat.data.backup

import com.relaychat.data.AssistantProfile
import com.relaychat.data.ChatAttachment
import com.relaychat.data.Conversation
import com.relaychat.data.Message
import com.relaychat.data.MessageStatus
import com.relaychat.data.ReplyAlternative
import com.relaychat.data.encodeAttachments

internal data class BackupMergePlan(
    val conversations: List<Conversation>,
    val messages: List<Message>,
    val assistants: List<AssistantProfile> = emptyList(),
    val replyAlternatives: List<ReplyAlternative> = emptyList(),
    val conversationsUnchanged: Int,
    val conversationsConflicted: Int,
    val messagesSkippedInExistingChats: Int,
    val messagesSkippedByIdConflict: Int,
    val assistantsSkipped: Int = 0,
    val replyAlternativesSkipped: Int = 0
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
 * A version 2 document predates assistant profiles, conversation assistant settings, reply
 * metadata, and reply alternatives. Those fields are not compared for older documents so restoring
 * an old backup remains a no-op instead of reporting every chat as a conflict.
 *
 * Assistants are returned before conversations, conversations before messages, and messages before
 * reply alternatives so the caller can insert them in foreign-key order. An assistant, chat, or
 * message ID that already exists on this device always wins and is never overwritten.
 */
internal fun planMerge(
    snapshot: BackupSnapshot,
    existingConversations: List<Conversation>,
    existingMessages: List<Message>,
    existingAssistants: List<AssistantProfile> = emptyList()
): BackupMergePlan {
    val existingConversationsById = existingConversations.associateBy { it.id }
    val existingMessageIds = existingMessages.mapTo(HashSet(existingMessages.size)) { it.id }
    val existingAssistantIds = existingAssistants.mapTo(HashSet(existingAssistants.size)) { it.id }
    val assistantsToInsert = ArrayList<AssistantProfile>()
    var assistantsSkipped = 0
    snapshot.assistants.forEach { backup ->
        if (existingAssistantIds.add(backup.id)) {
            assistantsToInsert += backup.toAssistant()
        } else {
            assistantsSkipped++
        }
    }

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
    val insertedMessageIds = HashSet<String>()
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
                insertedMessageIds += message.id
            } else {
                messagesSkippedByIdConflict++
            }
        }
    }

    val replyAlternatives = snapshot.replyAlternatives.filter { it.messageId in insertedMessageIds }
        .map { it.toReplyAlternative() }
    return BackupMergePlan(
        conversations = conversationsToInsert,
        messages = messagesToInsert,
        assistants = assistantsToInsert,
        replyAlternatives = replyAlternatives,
        conversationsUnchanged = unchanged,
        conversationsConflicted = conflicted,
        messagesSkippedInExistingChats = messagesSkippedInExistingChats,
        messagesSkippedByIdConflict = messagesSkippedByIdConflict,
        assistantsSkipped = assistantsSkipped,
        replyAlternativesSkipped = snapshot.replyAlternatives.size - replyAlternatives.size
    )
}

private fun Conversation.matches(backup: BackupConversation, version: Int): Boolean =
    title == backup.title &&
        provider == backup.provider &&
        modelId == backup.modelId &&
        modelLabel == backup.modelLabel &&
        updatedAt == backup.updatedAt &&
        pinned == backup.pinned &&
        (version < 5 || archived == backup.archived) &&
        (version < 2 || (createdAt == backup.createdAt && customProviderId == backup.customProviderId)) &&
        (version < 3 ||
            (assistantId == backup.assistantId &&
                assistantOverrides == backup.assistantOverrides &&
                assistantModelOverride == backup.assistantModelOverride))

private fun BackupConversation.toConversation() = Conversation(
    id = id,
    title = title,
    provider = provider,
    modelId = modelId,
    modelLabel = modelLabel,
    updatedAt = updatedAt,
    pinned = pinned,
    createdAt = createdAt,
    customProviderId = customProviderId,
    assistantId = assistantId,
    assistantOverrides = assistantOverrides,
    assistantModelOverride = assistantModelOverride,
    archived = archived
)

private fun BackupAssistant.toAssistant() = AssistantProfile(
    id = id,
    name = name,
    providerId = providerId,
    modelId = modelId,
    modelLabel = modelLabel,
    avatar = avatar,
    background = background,
    generationData = generationData,
    archived = archived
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
    createdAt = createdAt,
    variantOrdinal = variantOrdinal,
    replyMetadata = replyMetadata,
    bookmarkedAt = bookmarkedAt
)

private fun BackupReplyAlternative.toReplyAlternative() = ReplyAlternative(
    messageId = messageId,
    ordinal = ordinal,
    text = text,
    status = status.normalized(),
    error = error,
    createdAt = createdAt,
    replyMetadata = replyMetadata
)

internal fun MessageStatus.normalized(): MessageStatus =
    if (this == MessageStatus.STREAMING) MessageStatus.STOPPED else this
