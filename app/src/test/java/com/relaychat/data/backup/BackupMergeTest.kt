package com.relaychat.data.backup

import com.relaychat.data.ChatAttachment
import com.relaychat.data.Conversation
import com.relaychat.data.Message
import com.relaychat.data.MessageStatus
import com.relaychat.data.Provider
import com.relaychat.data.Role
import com.relaychat.data.decodeAttachments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupMergeTest {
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
        customProviderId = customProviderId
    )

    private fun BackupMessage.toMessage() = Message(
        id = id,
        conversationId = conversationId,
        position = position,
        role = role,
        text = text,
        status = status,
        error = error,
        createdAt = createdAt
    )
}
