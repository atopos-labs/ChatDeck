package com.relaychat.data.backup

import com.relaychat.data.AssistantProfile
import com.relaychat.data.ChatAttachment
import com.relaychat.data.ChatCompaction
import com.relaychat.data.Conversation
import com.relaychat.data.Message
import com.relaychat.data.SavedPrompt
import com.relaychat.data.MessageStatus
import com.relaychat.data.ReplyAlternative
import com.relaychat.data.decodeAttachments
import com.relaychat.data.encodeAttachments
import com.relaychat.data.validCompaction

internal data class BackupMergePlan(
    val conversations: List<Conversation>,
    val messages: List<Message>,
    val matchingLocalAttachments: List<BackupAttachment>,
    val assistants: List<AssistantProfile> = emptyList(),
    val replyAlternatives: List<ReplyAlternative> = emptyList(),
    val compactions: List<ChatCompaction> = emptyList(),
    val savedPrompts: List<SavedPrompt>,
    val savedPromptsUnchanged: Int,
    val savedPromptsConflicted: Int,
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
 * Each version is compared using the fields it can store, so older backups do not report
 * conflicts for features introduced in later versions.
 *
 * Assistants are returned before conversations, conversations before messages, and messages before
 * reply alternatives so the caller can insert them in foreign-key order. An assistant, chat, or
 * message ID that already exists on this device always wins and is never overwritten.
 */
internal fun planMerge(
    snapshot: BackupSnapshot,
    existingConversations: List<Conversation>,
    existingMessages: List<Message>,
    existingAssistants: List<AssistantProfile> = emptyList(),
    existingReplyAlternatives: List<ReplyAlternative> = emptyList(),
    existingCompactions: List<ChatCompaction> = emptyList(),
    existingSavedPrompts: List<SavedPrompt> = emptyList()
): BackupMergePlan {
    val existingConversationsById = existingConversations.associateBy { it.id }
    val existingCompactionsByChat = existingCompactions.associateBy { it.conversationId }
    val existingMessagesByConversation = existingMessages.groupBy { it.conversationId }
    val existingAlternativesByMessage = existingReplyAlternatives.groupBy { it.messageId }
    val messagesByConversation = snapshot.messages.groupBy { it.conversationId }
    val alternativesByMessage = snapshot.replyAlternatives.groupBy { it.messageId }
    val attachmentsByMessage = snapshot.attachments.groupBy { it.messageId }
    val version = snapshot.formatVersion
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

    val promptsById = existingSavedPrompts.associateBy { it.id }
    val newPrompts = snapshot.savedPrompts.filter { it.id !in promptsById }
    val matchingPrompts = snapshot.savedPrompts.count { it == promptsById[it.id] }

    val matchingLocalAttachments = ArrayList<BackupAttachment>()
    val conversationsToInsert = ArrayList<Conversation>()
    var unchanged = 0
    var conflicted = 0

    val messagesToInsert = ArrayList<Message>()
    val compactionsToInsert = ArrayList<ChatCompaction>()
    val insertedMessageIds = HashSet<String>()
    var messagesSkippedInExistingChats = 0
    var messagesSkippedByIdConflict = 0
    snapshot.conversations.forEach { backup ->
        val messages = messagesByConversation[backup.id].orEmpty().sortedBy { it.position }
        val current = existingConversationsById[backup.id]
        if (current != null) {
            val localMessages = existingMessagesByConversation[backup.id].orEmpty().sortedBy { it.position }
            localMessages.forEach { local ->
                val candidates = attachmentsByMessage[local.id].orEmpty()
                if (candidates.isNotEmpty()) {
                    val descriptors = runCatching { decodeAttachments(local.attachmentData) }.getOrNull().orEmpty()
                    matchingLocalAttachments += candidates.filter {
                        it.conversationId == local.conversationId && it.toChatAttachment() in descriptors
                    }
                }
            }
            val matches = current.matches(backup, version) &&
                (version < 7 || localMessages.validCompaction(existingCompactionsByChat[backup.id])
                    .sameSummaryAs(backup.compaction)) &&
                localMessages.size == messages.size &&
                messages.indices.all { index ->
                    val message = messages[index]
                    localMessages[index].matches(message, version, attachmentsByMessage[message.id].orEmpty()) &&
                        (version < 3 || replyAlternativesMatch(
                            alternativesByMessage[message.id].orEmpty(),
                            existingAlternativesByMessage[message.id].orEmpty()
                        ))
                }
            if (matches) unchanged++ else conflicted++
            messagesSkippedInExistingChats += messages.size
            return@forEach
        }
        conversationsToInsert += backup.toConversation()
        val startOfChat = messagesToInsert.size
        messages.forEach { message ->
            if (existingMessageIds.add(message.id)) {
                messagesToInsert += message.toMessage(attachmentsByMessage[message.id].orEmpty())
                insertedMessageIds += message.id
            } else {
                messagesSkippedByIdConflict++
            }
        }
        messagesToInsert.subList(startOfChat, messagesToInsert.size)
            .validCompaction(backup.compaction)?.let { compactionsToInsert += it }
    }

    val replyAlternatives = snapshot.replyAlternatives.filter { it.messageId in insertedMessageIds }
        .map { it.toReplyAlternative() }
    return BackupMergePlan(
        conversations = conversationsToInsert,
        messages = messagesToInsert,
        matchingLocalAttachments = matchingLocalAttachments,
        assistants = assistantsToInsert,
        savedPrompts = newPrompts,
        savedPromptsUnchanged = matchingPrompts,
        savedPromptsConflicted = snapshot.savedPrompts.size - matchingPrompts - newPrompts.size,
        replyAlternatives = replyAlternatives,
        compactions = compactionsToInsert,
        conversationsUnchanged = unchanged,
        conversationsConflicted = conflicted,
        messagesSkippedInExistingChats = messagesSkippedInExistingChats,
        messagesSkippedByIdConflict = messagesSkippedByIdConflict,
        assistantsSkipped = assistantsSkipped,
        replyAlternativesSkipped = snapshot.replyAlternatives.size - replyAlternatives.size
    )
}

internal fun BackupMergePlan.attachmentsForRestore(
    snapshot: BackupSnapshot,
    fileExists: (String) -> Boolean
): List<BackupAttachment> {
    val insertedMessageIds = messages.mapTo(HashSet()) { it.id }
    val newAttachments = snapshot.attachments.filter { it.messageId in insertedMessageIds }
    val missingAttachments = matchingLocalAttachments.distinctBy { it.id }.filter { !fileExists(it.id) }
    return (newAttachments + missingAttachments).distinctBy { it.id }
}

// The transcript is compared separately, so differing encodings of the same valid prefix
// do not turn an otherwise matching compaction into a conflict.
private fun ChatCompaction?.sameSummaryAs(backup: ChatCompaction?): Boolean =
    this?.throughPosition == backup?.throughPosition && this?.summary == backup?.summary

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

private fun Message.matches(backup: BackupMessage, version: Int, attachments: List<BackupAttachment>): Boolean =
    id == backup.id &&
        position == backup.position &&
        role == backup.role &&
        text == backup.text &&
        status.normalized() == backup.status.normalized() &&
        error == backup.error &&
        (version < 2 || (createdAt == backup.createdAt &&
            runCatching { decodeAttachments(attachmentData) }.getOrNull() == attachments.map { it.toChatAttachment() })) &&
        (version < 3 || (variantOrdinal == backup.variantOrdinal && replyMetadata == backup.replyMetadata)) &&
        (version < 4 || bookmarkedAt == backup.bookmarkedAt)

private fun replyAlternativesMatch(backup: List<BackupReplyAlternative>, existing: List<ReplyAlternative>): Boolean =
    backup.sortedBy { it.ordinal }.map { it.toReplyAlternative() } ==
        existing.sortedBy { it.ordinal }.map { it.copy(status = it.status.normalized()) }

private fun BackupAttachment.toChatAttachment() = ChatAttachment(id, name, mediaType, size)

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

internal fun BackupMessage.toMessage(attachments: List<BackupAttachment>) = Message(
    id = id,
    conversationId = conversationId,
    position = position,
    role = role,
    text = text,
    status = status.normalized(),
    error = error,
    attachmentData = encodeAttachments(attachments.map { it.toChatAttachment() }),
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
