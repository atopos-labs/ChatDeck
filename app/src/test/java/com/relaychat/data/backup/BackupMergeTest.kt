package com.relaychat.data.backup

import com.relaychat.data.AssistantBackground
import com.relaychat.data.AssistantProfile
import com.relaychat.data.ChatAttachment
import com.relaychat.data.Conversation
import com.relaychat.data.Message
import com.relaychat.data.MessageStatus
import com.relaychat.data.Provider
import com.relaychat.data.SavedPrompt
import com.relaychat.data.Role
import com.relaychat.data.decodeAttachments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupMergeTest {
    @Test
    fun promptOnlyRestoreMatchesByIdPreservesLocalEditsAndIsRepeatable() {
        val new = SavedPrompt("new", "Draft", "Hello {{name}}")
        val identical = new.copy(id = "existing")
        val conflict = SavedPrompt("edited", "Draft", "Backup version")
        val local = listOf(identical, conflict.copy(text = "Local version"))
        val backup = BackupSnapshot(emptyList(), emptyList(), savedPrompts = listOf(new, identical, conflict))

        val first = planMerge(backup, emptyList(), emptyList(), existingSavedPrompts = local)
        assertEquals(listOf(new), first.savedPrompts)
        assertEquals(1, first.savedPromptsUnchanged)
        assertEquals(1, first.savedPromptsConflicted)

        val repeat = planMerge(backup, emptyList(), emptyList(), existingSavedPrompts = local + first.savedPrompts)
        assertTrue(repeat.savedPrompts.isEmpty())
        assertEquals(2, repeat.savedPromptsUnchanged)
        assertEquals(1, repeat.savedPromptsConflicted)
    }

    private val backupChat = BackupConversation(
        id = "chat-1",
        title = "Backup title",
        provider = Provider.OPENAI,
        modelId = "gpt-4.1-mini",
        modelLabel = "GPT-4.1 mini",
        updatedAt = 1_700_000_000_000,
        pinned = true
    )
    private val backupMessages = listOf(
        BackupMessage("msg-1", "chat-1", 0, Role.USER, "Hello", MessageStatus.COMPLETE, null),
        BackupMessage("msg-2", "chat-1", 1, Role.ASSISTANT, "Hi", MessageStatus.STREAMING, null)
    )

    @Test
    fun mergeInsertsChatsBeforeMessagesAndNormalizesInterruptedReplies() {
        val secondChat = backupChat.copy(id = "chat-2", title = "Another chat")
        val plan = planMerge(
            BackupSnapshot(
                conversations = listOf(backupChat, secondChat),
                messages = backupMessages + BackupMessage(
                    "msg-3", "chat-2", 0, Role.USER, "Second", MessageStatus.COMPLETE, null
                )
            ),
            existingConversations = emptyList(),
            existingMessages = emptyList()
        )

        assertEquals(listOf("chat-1", "chat-2"), plan.conversations.map { it.id })
        assertEquals(listOf("msg-1", "msg-2", "msg-3"), plan.messages.map { it.id })
        assertEquals(listOf("chat-1", "chat-1", "chat-2"), plan.messages.map { it.conversationId })
        assertEquals(MessageStatus.STOPPED, plan.messages[1].status)
        assertTrue(plan.conversations.all { it.id in plan.messages.map { message -> message.conversationId } })
        assertEquals(0, plan.conversationsUnchanged)
        assertEquals(0, plan.conversationsConflicted)
        assertEquals(0, plan.messagesSkippedInExistingChats)
        assertEquals(0, plan.messagesSkippedByIdConflict)
    }

    @Test
    fun identicalChatIsLeftUntouchedAndItsMessagesAreSkipped() {
        val plan = planMerge(
            BackupSnapshot(listOf(backupChat), backupMessages),
            existingConversations = listOf(backupChat.toConversation()),
            existingMessages = backupMessages.map { it.toMessage() }
        )

        assertTrue(plan.conversations.isEmpty())
        assertTrue(plan.messages.isEmpty())
        assertEquals(1, plan.conversationsUnchanged)
        assertEquals(0, plan.conversationsConflicted)
        assertEquals(2, plan.messagesSkippedInExistingChats)
        assertEquals(0, plan.messagesSkippedByIdConflict)
    }

    @Test
    fun removedBookmarkConflictsOnlyForBackupsThatStoreBookmarks() {
        val messages = listOf(backupMessages.first(), backupMessages.last().copy(bookmarkedAt = 42))
        val local = backupMessages.map { it.toMessage() }

        val current = planMerge(BackupSnapshot(listOf(backupChat), messages), listOf(backupChat.toConversation()), local)
        val legacy = planMerge(
            BackupSnapshot(listOf(backupChat), backupMessages, formatVersion = 3),
            listOf(backupChat.toConversation()),
            messages.map { it.toMessage() }
        )

        assertEquals(1, current.conversationsConflicted)
        assertEquals(2, current.messagesSkippedInExistingChats)
        assertTrue(current.messages.isEmpty())
        assertEquals(1, legacy.conversationsUnchanged)
    }

    @Test
    fun changedAndMissingMessagesConflictWhenChatMetadataMatches() {
        val snapshot = BackupSnapshot(listOf(backupChat), backupMessages)
        val local = backupMessages.map { it.toMessage() }
        for (changed in listOf(local.dropLast(1), listOf(local.first().copy(text = "Edited"), local.last()))) {
            val plan = planMerge(snapshot, listOf(backupChat.toConversation()), changed)

            assertEquals(1, plan.conversationsConflicted)
            assertTrue(plan.messages.isEmpty())
        }
    }

    @Test
    fun restoreRepairsOnlyMissingFilesStillReferencedByAnExistingMessage() {
        val attachment = BackupAttachment("file-id", "msg-1", "chat-1", "photo.png", "image/png", 3)
        val snapshot = BackupSnapshot(listOf(backupChat), backupMessages, attachments = listOf(attachment))
        val original = planMerge(snapshot, emptyList(), emptyList())

        fun restoreAfter(messages: List<Message>, exists: Boolean = false): List<BackupAttachment> {
            val plan = planMerge(snapshot, original.conversations, messages)
            assertTrue(plan.messages.isEmpty())
            return plan.attachmentsForRestore(snapshot) { exists }
        }

        assertEquals(listOf(attachment), restoreAfter(original.messages))
        assertTrue(restoreAfter(original.messages, exists = true).isEmpty())
        assertTrue(restoreAfter(original.messages.drop(1)).isEmpty())
        val renamed = original.messages.first().copy(
            attachmentData = original.messages.first().attachmentData.replace("photo.png", "renamed.png")
        )
        assertTrue(restoreAfter(listOf(renamed) + original.messages.drop(1)).isEmpty())
    }

    @Test
    fun matchingAttachmentAndReplyAlternativeAreComparedAtTheirIntroducedVersions() {
        val attachment = BackupAttachment("file-id", "msg-1", "chat-1", "photo.png", "image/png", 3)
        val alternative = BackupReplyAlternative("msg-2", 1, "Earlier", MessageStatus.STREAMING, null, null)
        val snapshot = BackupSnapshot(
            listOf(backupChat), backupMessages, attachments = listOf(attachment), replyAlternatives = listOf(alternative)
        )
        val local = planMerge(snapshot, emptyList(), emptyList())
        val conversations = local.conversations

        assertEquals(1, planMerge(snapshot, conversations, local.messages,
            existingReplyAlternatives = local.replyAlternatives).conversationsUnchanged)
        assertEquals(1, planMerge(snapshot, conversations, local.messages).conversationsConflicted)
        assertEquals(1, planMerge(
            snapshot.copy(formatVersion = 2, replyAlternatives = emptyList()),
            conversations,
            local.messages
        ).conversationsUnchanged)
        assertEquals(1, planMerge(
            snapshot.copy(formatVersion = 1, attachments = emptyList(), replyAlternatives = emptyList()),
            conversations,
            local.messages
        ).conversationsUnchanged)
        assertEquals(1, planMerge(
            snapshot.copy(attachments = emptyList()),
            conversations,
            local.messages,
            existingReplyAlternatives = local.replyAlternatives
        ).conversationsConflicted)
    }

    @Test
    fun mergeRestoresArchivedChatsAndKeepsLocalArchiveStateOnConflict() {
        val archivedBackup = BackupSnapshot(listOf(backupChat.copy(archived = true)), backupMessages)
        val localChat = backupChat.toConversation()

        val added = planMerge(archivedBackup, emptyList(), emptyList())
        val conflict = planMerge(archivedBackup, listOf(localChat), backupMessages.map { it.toMessage() })
        val legacy = planMerge(
            BackupSnapshot(listOf(backupChat), backupMessages, formatVersion = 4),
            listOf(localChat.copy(archived = true)), backupMessages.map { it.toMessage() }
        )

        assertTrue(added.conversations.single().archived)
        assertEquals(1, conflict.conversationsConflicted)
        assertTrue(conflict.conversations.isEmpty())
        assertEquals(1, legacy.conversationsUnchanged)
    }

    @Test
    fun chatWithSameIdButDifferentContentIsAConflictAndDeviceCopyWins() {
        val plan = planMerge(
            BackupSnapshot(listOf(backupChat), backupMessages),
            existingConversations = listOf(backupChat.copy(title = "Device title").toConversation()),
            existingMessages = emptyList()
        )

        assertTrue(plan.conversations.isEmpty())
        assertTrue(plan.messages.isEmpty())
        assertEquals(0, plan.conversationsUnchanged)
        assertEquals(1, plan.conversationsConflicted)
        assertEquals(2, plan.messagesSkippedInExistingChats)
        assertEquals(0, plan.messagesSkippedByIdConflict)
    }

    @Test
    fun messageIdCollisionDoesNotBlockANewChat() {
        val plan = planMerge(
            BackupSnapshot(
                conversations = listOf(backupChat.copy(id = "chat-2")),
                messages = listOf(
                    BackupMessage("msg-1", "chat-2", 0, Role.USER, "Collision", MessageStatus.COMPLETE, null),
                    BackupMessage("msg-9", "chat-2", 1, Role.ASSISTANT, "Kept", MessageStatus.COMPLETE, null)
                )
            ),
            existingConversations = listOf(backupChat.toConversation()),
            existingMessages = listOf(backupMessages.first().toMessage())
        )

        assertEquals(listOf("chat-2"), plan.conversations.map { it.id })
        assertEquals(listOf("msg-9"), plan.messages.map { it.id })
        assertEquals(0, plan.messagesSkippedInExistingChats)
        assertEquals(1, plan.messagesSkippedByIdConflict)
    }

    @Test
    fun customProviderIdDifferenceIsAConflict() {
        val plan = planMerge(
            BackupSnapshot(
                listOf(backupChat.copy(customProviderId = "custom_aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")),
                emptyList()
            ),
            existingConversations = listOf(
                backupChat.toConversation().copy(customProviderId = "custom_bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")
            ),
            existingMessages = emptyList()
        )

        assertTrue(plan.conversations.isEmpty())
        assertEquals(0, plan.conversationsUnchanged)
        assertEquals(1, plan.conversationsConflicted)
    }

    @Test
    fun createdAtDifferenceIsAConflictForVersion2() {
        val plan = planMerge(
            BackupSnapshot(
                listOf(backupChat.copy(createdAt = 1_600_000_000_000)),
                emptyList()
            ),
            existingConversations = listOf(backupChat.toConversation().copy(createdAt = 1_650_000_000_000)),
            existingMessages = emptyList()
        )

        assertTrue(plan.conversations.isEmpty())
        assertEquals(0, plan.conversationsUnchanged)
        assertEquals(1, plan.conversationsConflicted)
    }

    @Test
    fun version1IgnoresFieldsItCouldNotStore() {
        val plan = planMerge(
            BackupSnapshot(listOf(backupChat), backupMessages, formatVersion = 1),
            existingConversations = listOf(
                backupChat.toConversation().copy(
                    createdAt = 1_650_000_000_000,
                    customProviderId = "custom_aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
                )
            ),
            existingMessages = backupMessages.map { it.toMessage() }
        )

        assertTrue(plan.conversations.isEmpty())
        assertTrue(plan.messages.isEmpty())
        assertEquals(1, plan.conversationsUnchanged)
        assertEquals(0, plan.conversationsConflicted)
    }

    @Test
    fun insertedMessageCarriesAttachmentDescriptorsAndTimestamps() {
        val attachment = BackupAttachment(
            id = "11111111-1111-4111-8111-111111111111",
            messageId = "msg-1",
            conversationId = "chat-1",
            name = "photo.png",
            mediaType = "image/png",
            size = 3
        )
        val plan = planMerge(
            BackupSnapshot(
                conversations = listOf(backupChat),
                messages = listOf(backupMessages.first().copy(createdAt = 1_600_000_000_100)),
                attachments = listOf(attachment)
            ),
            existingConversations = emptyList(),
            existingMessages = emptyList()
        )

        val inserted = plan.messages.single()
        assertEquals(1_600_000_000_100L, inserted.createdAt)
        assertEquals(
            listOf(ChatAttachment(attachment.id, attachment.name, attachment.mediaType, attachment.size)),
            decodeAttachments(inserted.attachmentData)
        )
    }

    @Test
    fun insertedChatCarriesAssistantSettingsReplyMetadataAndAlternatives() {
        val assistant = BackupAssistant(
            id = "assistant-1",
            name = "Trip planner",
            providerId = "OPENAI",
            modelId = "gpt-4.1-mini",
            modelLabel = "GPT-4.1 mini",
            avatar = "🧭",
            background = AssistantBackground.ACCENT,
            generationData = "{\"temperature\":0.5}",
            archived = false
        )
        val plan = planMerge(
            BackupSnapshot(
                conversations = listOf(
                    backupChat.copy(
                        assistantId = assistant.id,
                        assistantOverrides = "{\"topP\":0.9}",
                        assistantModelOverride = true
                    )
                ),
                messages = listOf(
                    backupMessages[0],
                    backupMessages[1].copy(
                        variantOrdinal = 1,
                        replyMetadata = "{\"reasoning\":\"second\"}"
                    )
                ),
                replyAlternatives = listOf(
                    BackupReplyAlternative(
                        messageId = "msg-2",
                        ordinal = 0,
                        text = "Earlier",
                        status = MessageStatus.COMPLETE,
                        error = null,
                        createdAt = 1_600_000_000_150,
                        replyMetadata = "{\"reasoning\":\"first\"}"
                    )
                ),
                assistants = listOf(assistant)
            ),
            existingConversations = emptyList(),
            existingMessages = emptyList()
        )

        assertEquals(listOf("assistant-1"), plan.assistants.map { it.id })
        assertEquals(assistant.generationData, plan.assistants.single().generationData)
        assertEquals("assistant-1", plan.conversations.single().assistantId)
        assertEquals("{\"topP\":0.9}", plan.conversations.single().assistantOverrides)
        assertTrue(plan.conversations.single().assistantModelOverride)
        assertEquals(1, plan.messages[1].variantOrdinal)
        assertEquals("{\"reasoning\":\"second\"}", plan.messages[1].replyMetadata)
        assertEquals(0, plan.replyAlternatives.single().ordinal)
        assertEquals("{\"reasoning\":\"first\"}", plan.replyAlternatives.single().replyMetadata)
        assertEquals(0, plan.replyAlternativesSkipped)
        assertEquals(0, plan.assistantsSkipped)
    }

    @Test
    fun existingAssistantIdWinsAndAlternativesAreSkippedWithTheirChat() {
        val assistant = AssistantProfile(
            id = "assistant-1",
            name = "Device assistant",
            providerId = "OPENAI",
            modelId = "gpt-4.1-mini",
            modelLabel = "GPT-4.1 mini",
            avatar = "",
            background = AssistantBackground.DEFAULT,
            generationData = null
        )
        val plan = planMerge(
            BackupSnapshot(
                conversations = listOf(backupChat.copy(assistantId = assistant.id)),
                messages = backupMessages,
                assistants = listOf(
                    BackupAssistant(
                        id = assistant.id,
                        name = "Backup assistant",
                        providerId = "OPENAI",
                        modelId = "gpt-4.1-mini",
                        modelLabel = "GPT-4.1 mini",
                        avatar = "",
                        background = AssistantBackground.DEFAULT,
                        generationData = null,
                        archived = false
                    )
                ),
                replyAlternatives = listOf(
                    BackupReplyAlternative(
                        messageId = "msg-2",
                        ordinal = 0,
                        text = "Earlier",
                        status = MessageStatus.COMPLETE,
                        error = null,
                        createdAt = null
                    )
                )
            ),
            existingConversations = listOf(backupChat.copy(assistantId = assistant.id).toConversation()),
            existingMessages = emptyList(),
            existingAssistants = listOf(assistant)
        )

        assertTrue(plan.assistants.isEmpty())
        assertEquals(1, plan.assistantsSkipped)
        assertTrue(plan.replyAlternatives.isEmpty())
        assertEquals(1, plan.replyAlternativesSkipped)
    }

    @Test
    fun version2IgnoresVersion3AssistantFields() {
        val plan = planMerge(
            BackupSnapshot(listOf(backupChat), emptyList(), formatVersion = 2),
            existingConversations = listOf(
                backupChat.toConversation().copy(
                    assistantId = "assistant-1",
                    assistantOverrides = "{\"temperature\":0.5}",
                    assistantModelOverride = true
                )
            ),
            existingMessages = emptyList()
        )

        assertTrue(plan.conversations.isEmpty())
        assertEquals(1, plan.conversationsUnchanged)
        assertEquals(0, plan.conversationsConflicted)
    }

    @Test
    fun emptyBackupIsANoOp() {
        val plan = planMerge(
            BackupSnapshot(emptyList(), emptyList()),
            existingConversations = listOf(backupChat.toConversation()),
            existingMessages = backupMessages.map { it.toMessage() }
        )

        assertTrue(plan.conversations.isEmpty())
        assertTrue(plan.messages.isEmpty())
        assertEquals(0, plan.conversationsUnchanged)
        assertEquals(0, plan.conversationsConflicted)
        assertEquals(0, plan.messagesSkippedInExistingChats)
        assertEquals(0, plan.messagesSkippedByIdConflict)
    }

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
        assistantModelOverride = assistantModelOverride
    )

    private fun BackupMessage.toMessage() = Message(
        id = id,
        conversationId = conversationId,
        position = position,
        role = role,
        text = text,
        status = status,
        error = error,
        createdAt = createdAt,
        variantOrdinal = variantOrdinal,
        replyMetadata = replyMetadata,
        bookmarkedAt = bookmarkedAt
    )
}
