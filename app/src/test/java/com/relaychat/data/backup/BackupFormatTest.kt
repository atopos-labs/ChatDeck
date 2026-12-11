package com.relaychat.data.backup

import com.relaychat.data.AssistantBackground
import com.relaychat.data.ChatCompaction
import com.relaychat.data.ChatFolder
import com.relaychat.data.ChatFolderState
import com.relaychat.data.ChatProject
import com.relaychat.data.ProjectFile
import com.relaychat.data.ProjectModel
import com.relaychat.data.MessageStatus
import com.relaychat.data.Provider
import com.relaychat.data.SavedPrompt
import com.relaychat.data.Role
import com.relaychat.data.compactionFingerprint
import com.relaychat.data.decodeAttachments
import com.relaychat.data.validCompaction
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupFormatTest {
    @Test fun projectSettingsAndFilesRoundTripWithTheirFolder() {
        val project = ChatProject("Use the glossary", ProjectModel("OPENAI", "fixture-model", "Fixture"),
            listOf(ProjectFile("33333333-3333-4333-8333-333333333333", "Glossary.txt", "Use US spelling.")))
        val projects = snapshot.copy(folders = ChatFolderState(
            listOf(ChatFolder("project-1", "Writing", project)), mapOf("chat-1" to "project-1")
        ))
        val restored = BackupJson.decode(BackupJson.encode(projects, 1_700_000_000_200))
        assertEquals(projects.folders, restored.folders)
        assertEquals(Role.USER, restored.folders.folders.single().project?.referenceTurn()?.role)
    }

    private val attachmentOne = BackupAttachment(
        id = "11111111-1111-4111-8111-111111111111",
        messageId = "msg-1",
        conversationId = "chat-1",
        name = "photo.png",
        mediaType = "image/png",
        size = 1_024
    )
    private val attachmentTwo = BackupAttachment(
        id = "22222222-2222-4222-8222-222222222222",
        messageId = "msg-3",
        conversationId = "chat-2",
        name = "notes.txt",
        mediaType = "text/plain",
        size = 512
    )
    private val snapshot = BackupSnapshot(
        conversations = listOf(
            BackupConversation(
                id = "chat-1",
                title = "First chat",
                provider = Provider.OPENAI,
                modelId = "gpt-4.1-mini",
                modelLabel = "GPT-4.1 mini",
                updatedAt = 1_700_000_000_000,
                pinned = true,
                createdAt = 1_600_000_000_000,
                customProviderId = "custom_11111111-1111-4111-8111-111111111111",
                assistantId = "assistant-1",
                assistantOverrides = "{\"temperature\":0.5}",
                assistantModelOverride = true,
                archived = true
            ),
            BackupConversation(
                id = "chat-2",
                title = "Second chat",
                provider = Provider.ANTHROPIC,
                modelId = "claude-sonnet",
                modelLabel = "Claude",
                updatedAt = 1_700_000_000_100,
                pinned = false,
                createdAt = 1_650_000_000_000
            )
        ),
        messages = listOf(
            BackupMessage(
                "msg-1", "chat-1", 0, Role.USER, "Hello\nworld", MessageStatus.COMPLETE, null,
                createdAt = 1_600_000_000_100,
                bookmarkedAt = 1_600_000_000_500
            ),
            BackupMessage(
                "msg-2", "chat-1", 1, Role.ASSISTANT, "Hi", MessageStatus.FAILED, "Network error",
                createdAt = 1_600_000_000_200,
                variantOrdinal = 1,
                replyMetadata = "{\"reasoning\":\"second\",\"usage\":{\"input\":3}}"
            ),
            BackupMessage(
                "msg-3", "chat-2", 0, Role.USER, "Question", MessageStatus.STOPPED, null,
                createdAt = 1_650_000_000_100
            )
        ),
        attachments = listOf(attachmentOne, attachmentTwo),
        folders = ChatFolderState(
            folders = listOf(ChatFolder("folder-1", "Trip planning")),
            assignments = mapOf("chat-1" to "folder-1")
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
        assistants = listOf(
            BackupAssistant(
                id = "assistant-1",
                name = "Trip planner",
                providerId = "OPENAI",
                modelId = "gpt-4.1-mini",
                modelLabel = "GPT-4.1 mini",
                avatar = "🧭",
                background = AssistantBackground.ACCENT,
                generationData = "{\"systemPrompt\":\"Plan compact trips.\"}",
                archived = false
            )
        )
    )

    @Test
    fun roundTripPreservesLogicalChatData() {
        val json = BackupJson.encode(snapshot, 1_700_000_000_200)
        val root = JSONObject(json)
        assertEquals(BACKUP_FORMAT, root.getString("format"))
        assertEquals(BACKUP_FORMAT_VERSION, root.getInt("formatVersion"))
        assertEquals(2, root.getJSONObject("counts").getInt("attachments"))
        assertEquals(snapshot, BackupJson.decode(json))
    }

    @Test
    fun decodeIgnoresUnknownFieldsForForwardCompatibility() {
        val root = JSONObject(BackupJson.encode(snapshot, 1_700_000_000_200))
        root.put("futureRootField", "ignored")
        val data = root.getJSONObject("data")
        data.put("futureDataField", JSONArray())
        data.getJSONArray("conversations").getJSONObject(0).put("futureConversationField", "ignored")
        data.getJSONArray("messages").getJSONObject(0).put("futureMessageField", "ignored")
        data.getJSONArray("attachments").getJSONObject(0).put("futureAttachmentField", "ignored")
        assertEquals(snapshot, BackupJson.decode(root.toString()))
    }

    @Test
    fun decodeReadsVersion1AndDefaultsNewFields() {
        val v1 = JSONObject()
            .put("format", BACKUP_FORMAT)
            .put("formatVersion", 1)
            .put("exportedAt", 1_700_000_000_200)
            .put("counts", JSONObject().put("conversations", 1).put("messages", 1))
            .put(
                "data",
                JSONObject()
                    .put(
                        "conversations",
                        JSONArray().put(
                            JSONObject()
                                .put("id", "chat-1")
                                .put("title", "Old chat")
                                .put("provider", Provider.OPENAI.name)
                                .put("modelId", "gpt-4.1-mini")
                                .put("modelLabel", "GPT-4.1 mini")
                                .put("updatedAt", 1_700_000_000_000)
                                .put("pinned", false)
                        )
                    )
                    .put(
                        "messages",
                        JSONArray().put(
                            JSONObject()
                                .put("id", "msg-1")
                                .put("conversationId", "chat-1")
                                .put("position", 0)
                                .put("role", Role.USER.name)
                                .put("text", "Hello")
                                .put("status", MessageStatus.COMPLETE.name)
                        )
                    )
            )

        val decoded = BackupJson.decode(v1.toString())

        assertEquals(1, decoded.formatVersion)
        assertEquals(1, decoded.conversations.size)
        assertNull(decoded.conversations.single().createdAt)
        assertNull(decoded.conversations.single().customProviderId)
        assertNull(decoded.conversations.single().assistantId)
        assertNull(decoded.conversations.single().assistantOverrides)
        assertEquals(false, decoded.conversations.single().assistantModelOverride)
        assertEquals(0, decoded.messages.single().variantOrdinal)
        assertNull(decoded.messages.single().replyMetadata)
        assertTrue(decoded.attachments.isEmpty())
        assertTrue(decoded.folders.folders.isEmpty())
        assertTrue(decoded.folders.assignments.isEmpty())
        assertTrue(decoded.replyAlternatives.isEmpty())
        assertTrue(decoded.assistants.isEmpty())
    }

    @Test
    fun decodeReadsVersion3WithoutBookmarks() {
        val root = encodedRoot().put("formatVersion", 3)
        root.getJSONObject("data").getJSONArray("messages").getJSONObject(0).remove("bookmarkedAt")

        val decoded = BackupJson.decode(root.toString())

        assertEquals(3, decoded.formatVersion)
        assertNull(decoded.messages.first().bookmarkedAt)
        assertEquals(snapshot.replyAlternatives, decoded.replyAlternatives)
    }

    @Test
    fun decodeReadsVersion4WithoutArchivedChats() {
        val root = encodedRoot().put("formatVersion", 4)
        root.getJSONObject("data").getJSONArray("conversations").getJSONObject(0).remove("archived")

        val decoded = BackupJson.decode(root.toString())

        assertTrue(decoded.conversations.none { it.archived })
        assertEquals(snapshot.messages.first().bookmarkedAt, decoded.messages.first().bookmarkedAt)
    }

    @Test
    fun decodeReadsVersion2AndDefaultsVersion3Fields() {
        val root = encodedRoot()
        root.put("formatVersion", 2)
        root.getJSONObject("counts").remove("replyAlternatives")
        root.getJSONObject("counts").remove("assistants")
        val data = root.getJSONObject("data")
        data.remove("replyAlternatives")
        data.remove("assistants")
        val conversation = data.getJSONArray("conversations").getJSONObject(0)
        conversation.remove("assistantId")
        conversation.remove("assistantOverrides")
        conversation.remove("assistantModelOverride")
        val message = data.getJSONArray("messages").getJSONObject(1)
        message.remove("variantOrdinal")
        message.remove("replyMetadata")

        val decoded = BackupJson.decode(root.toString())

        assertEquals(2, decoded.formatVersion)
        assertNull(decoded.conversations.first().assistantId)
        assertNull(decoded.conversations.first().assistantOverrides)
        assertEquals(false, decoded.conversations.first().assistantModelOverride)
        assertEquals(0, decoded.messages[1].variantOrdinal)
        assertNull(decoded.messages[1].replyMetadata)
        assertTrue(decoded.replyAlternatives.isEmpty())
        assertTrue(decoded.assistants.isEmpty())
    }

    @Test
    fun decodeRejectsNewerFormatVersion() {
        val root = JSONObject(BackupJson.encode(snapshot, 1_700_000_000_200))
        root.put("formatVersion", BACKUP_FORMAT_VERSION + 1L)
        assertRejected(root.toString())
    }

    @Test
    fun decodeRejectsWrongFormatAndVersion() {
        val root = JSONObject(BackupJson.encode(snapshot, 1_700_000_000_200))
        root.put("format", "something-else")
        assertRejected(root.toString())

        val wrongVersion = JSONObject(BackupJson.encode(snapshot, 1_700_000_000_200))
        wrongVersion.put("formatVersion", 0)
        assertRejected(wrongVersion.toString())

        val overflowingVersion = JSONObject(BackupJson.encode(snapshot, 1_700_000_000_200))
        overflowingVersion.put("formatVersion", 4_294_967_297L)
        assertRejected(overflowingVersion.toString())
    }

    @Test
    fun decodeRejectsDuplicateChatIds() {
        val root = encodedRoot()
        val conversations = root.getJSONObject("data").getJSONArray("conversations")
        conversations.getJSONObject(1).put("id", conversations.getJSONObject(0).getString("id"))
        assertRejected(root.toString())
    }

    @Test
    fun decodeRejectsDuplicateMessageIds() {
        val root = encodedRoot()
        val messages = root.getJSONObject("data").getJSONArray("messages")
        messages.getJSONObject(1).put("id", messages.getJSONObject(0).getString("id"))
        assertRejected(root.toString())
    }

    @Test
    fun decodeRejectsDuplicatePositionsWithinChat() {
        val root = encodedRoot()
        val messages = root.getJSONObject("data").getJSONArray("messages")
        messages.getJSONObject(1).put("position", messages.getJSONObject(0).getInt("position"))
        assertRejected(root.toString())
    }

    @Test
    fun decodeRejectsMessagesWithoutTheirChat() {
        val root = encodedRoot()
        root.getJSONObject("data").getJSONArray("messages").getJSONObject(0).put("conversationId", "missing-chat")
        assertRejected(root.toString())
    }

    @Test
    fun decodeRejectsAttachmentsWithoutTheirMessage() {
        val root = encodedRoot()
        root.getJSONObject("data").getJSONArray("attachments").getJSONObject(0).put("messageId", "missing-message")
        assertRejected(root.toString())
    }

    @Test
    fun versionSevenRestoresAValidatedCompactionOnlyWithItsPrefix() {
        val chat = snapshot.conversations.first()
        val message = snapshot.messages.first { it.conversationId == chat.id && it.role == Role.USER }
        val prefix = snapshot.messages.filter { it.conversationId == chat.id && it.position <= message.position }
            .map { row -> row.toMessage(snapshot.attachments.filter { it.messageId == row.id }) }
        val compaction = ChatCompaction(chat.id, message.position, prefix.compactionFingerprint(), "Earlier context")
        val compacted = snapshot.copy(conversations = listOf(chat.copy(compaction = compaction)) + snapshot.conversations.drop(1))
        val root = JSONObject(BackupJson.encode(compacted, 1_700_000_000_200))
        val decoded = BackupJson.decode(root.toString())
        assertEquals(compacted, decoded)

        val plan = planMerge(decoded, emptyList(), emptyList())
        val restoredMessages = plan.messages.filter { it.conversationId == chat.id }
        assertEquals(compaction, restoredMessages.validCompaction(plan.compactions.single()))
        assertTrue(planMerge(decoded, emptyList(), listOf(prefix.first())).compactions.isEmpty())
        val matches = planMerge(
            decoded, plan.conversations, plan.messages, plan.assistants, plan.replyAlternatives, plan.compactions
        )
        assertEquals(snapshot.conversations.size, matches.conversationsUnchanged)
        val conflict = planMerge(decoded, plan.conversations, plan.messages, plan.assistants, plan.replyAlternatives)
        assertEquals(1, conflict.conversationsConflicted)
        assertTrue(conflict.compactions.isEmpty())

        val tampered = JSONObject(root.toString())
        tampered.getJSONObject("data").getJSONArray("conversations").getJSONObject(0)
            .getJSONObject("compaction").put("fingerprint", "0".repeat(64))
        assertRejected(tampered.toString())
        assertNull(BackupJson.decode(root.put("formatVersion", 6).toString()).conversations.first().compaction)
    }

    @Test
    fun versionSixRoundTripRestoresSharedAttachmentReferencesInBothMessages() {
        val branchAttachment = attachmentOne.copy(
            messageId = attachmentTwo.messageId,
            conversationId = attachmentTwo.conversationId
        )
        val branched = snapshot.copy(attachments = snapshot.attachments + branchAttachment)
        val root = JSONObject(BackupJson.encode(branched, 1_700_000_000_200)).put("formatVersion", 6)
        val decoded = BackupJson.decode(root.toString())
        assertEquals(6, decoded.formatVersion)
        assertEquals(branched.copy(formatVersion = 6), decoded)

        val messages = planMerge(decoded, emptyList(), emptyList()).messages.associateBy { it.id }
        assertEquals(
            listOf(attachmentOne.id),
            decodeAttachments(messages.getValue(attachmentOne.messageId).attachmentData).map { it.id }
        )
        assertEquals(
            listOf(attachmentTwo.id, attachmentOne.id),
            decodeAttachments(messages.getValue(attachmentTwo.messageId).attachmentData).map { it.id }
        )
    }

    @Test
    fun versionFiveReadsUniqueAttachmentsAndRejectsSharedIds() {
        val root = encodedRoot().put("formatVersion", 5)
        assertEquals(snapshot.attachments, BackupJson.decode(root.toString()).attachments)
        val attachments = root.getJSONObject("data").getJSONArray("attachments")
        attachments.getJSONObject(1).put("id", attachmentOne.id).put("size", attachmentOne.size)
        assertRejected(root.toString())
    }

    @Test
    fun decodeRejectsSharedAttachmentIdsWithDifferentSizes() {
        val root = encodedRoot()
        val attachments = root.getJSONObject("data").getJSONArray("attachments")
        attachments.getJSONObject(1).put("id", attachments.getJSONObject(0).getString("id"))
        assertRejected(root.toString())
    }

    @Test
    fun encodeAndDecodeRejectDuplicateAttachmentReferencesInOneMessage() {
        val duplicate = snapshot.copy(attachments = listOf(attachmentOne, attachmentOne))
        assertThrows(BackupException::class.java) {
            BackupJson.encode(duplicate, 1_700_000_000_200)
        }

        val root = encodedRoot()
        val attachments = root.getJSONObject("data").getJSONArray("attachments")
        attachments.put(1, attachments.getJSONObject(0))
        assertRejected(root.toString())
    }

    @Test
    fun decodeRejectsUnsafeAttachmentIdsAndSizes() {
        val id = encodedRoot()
        id.getJSONObject("data").getJSONArray("attachments").getJSONObject(0).put("id", "../photo.png")
        assertRejected(id.toString())

        val size = encodedRoot()
        size.getJSONObject("data").getJSONArray("attachments").getJSONObject(0)
            .put("size", MAX_ATTACHMENT_BYTES + 1)
        assertRejected(size.toString())
    }

    @Test
    fun decodeRejectsFolderAssignmentsWithoutTheirFolder() {
        val root = encodedRoot()
        root.getJSONObject("data").getJSONObject("folders").getJSONObject("assignments")
            .put("chat-1", "missing-folder")
        assertRejected(root.toString())
    }

    @Test
    fun decodeRejectsUnknownEnumsAndWrongTypes() {
        val provider = encodedRoot()
        provider.getJSONObject("data").getJSONArray("conversations").getJSONObject(0).put("provider", "NOT_A_PROVIDER")
        assertRejected(provider.toString())

        val role = encodedRoot()
        role.getJSONObject("data").getJSONArray("messages").getJSONObject(0).put("role", "SYSTEM")
        assertRejected(role.toString())

        val pinned = encodedRoot()
        pinned.getJSONObject("data").getJSONArray("conversations").getJSONObject(0).put("pinned", "yes")
        assertRejected(pinned.toString())

        val position = encodedRoot()
        position.getJSONObject("data").getJSONArray("messages").getJSONObject(0).put("position", -1)
        assertRejected(position.toString())
    }

    @Test
    fun decodeRejectsOverlongTextAndMismatchedCounts() {
        val title = encodedRoot()
        title.getJSONObject("data").getJSONArray("conversations").getJSONObject(0)
            .put("title", "x".repeat(MAX_TITLE_CHARS + 1))
        assertRejected(title.toString())

        val text = encodedRoot()
        text.getJSONObject("data").getJSONArray("messages").getJSONObject(0)
            .put("text", "x".repeat(MAX_MESSAGE_CHARS + 1))
        assertRejected(text.toString())

        val counts = encodedRoot()
        counts.getJSONObject("counts").put("messages", 99)
        assertRejected(counts.toString())

        val attachmentCounts = encodedRoot()
        attachmentCounts.getJSONObject("counts").put("attachments", 99)
        assertRejected(attachmentCounts.toString())
    }

    @Test
    fun decodeRejectsPathologicalNestingBeforeParsing() {
        val valid = BackupJson.encode(snapshot, 1_700_000_000_200)
        val depth = MAX_JSON_DEPTH + 2
        val nested = "[".repeat(depth) + "]".repeat(depth)
        assertRejected("{\"future\":$nested,${valid.removePrefix("{")}")
    }

    @Test
    fun decodeRejectsTooManyChats() {
        val root = encodedRoot()
        val conversations = JSONArray()
        repeat(MAX_CONVERSATIONS + 1) { conversations.put(JSONObject()) }
        root.getJSONObject("data").put("conversations", conversations)
        assertRejected(root.toString())
    }

    @Test
    fun encodeRejectsDataOutsideTheSupportedBounds() {
        val tooMany = BackupSnapshot(
            conversations = listOf(
                snapshot.conversations.first().copy(title = "x".repeat(MAX_TITLE_CHARS + 1))
            ),
            messages = emptyList()
        )
        assertThrows(BackupException::class.java) {
            BackupJson.encode(tooMany, 1_700_000_000_200)
        }
    }

    @Test
    fun encodeRejectsAttachmentOutsideTheSupportedBounds() {
        val tooLarge = snapshot.copy(
            attachments = listOf(attachmentOne.copy(size = MAX_ATTACHMENT_BYTES + 1))
        )
        assertThrows(BackupException::class.java) {
            BackupJson.encode(tooLarge, 1_700_000_000_200)
        }
    }

    @Test
    fun decodeRejectsDuplicateReplyOrdinals() {
        val root = encodedRoot()
        val alternatives = root.getJSONObject("data").getJSONArray("replyAlternatives")
        alternatives.put(alternatives.getJSONObject(0).put("text", "duplicate"))
        assertRejected(root.toString())
    }

    @Test
    fun decodeRejectsReplyAlternativeWithoutItsMessage() {
        val root = encodedRoot()
        root.getJSONObject("data").getJSONArray("replyAlternatives").getJSONObject(0)
            .put("messageId", "missing-message")
        assertRejected(root.toString())
    }

    @Test
    fun decodeRejectsReplyAlternativeForAUserMessage() {
        val root = encodedRoot()
        root.getJSONObject("data").getJSONArray("replyAlternatives").getJSONObject(0)
            .put("messageId", "msg-1")
        assertRejected(root.toString())
    }

    @Test
    fun decodeRejectsOrdinalsPastTheStoredAlternatives() {
        val root = encodedRoot()
        root.getJSONObject("data").getJSONArray("messages").getJSONObject(1)
            .put("variantOrdinal", 5)
        assertRejected(root.toString())
    }

    @Test
    fun decodeRejectsMissingAssistantAssignments() {
        val root = encodedRoot()
        root.getJSONObject("data").getJSONArray("conversations").getJSONObject(0)
            .put("assistantId", "missing-assistant")
        assertRejected(root.toString())

        val removed = encodedRoot()
        removed.getJSONObject("data").put("assistants", JSONArray())
        assertRejected(removed.toString())
    }

    @Test
    fun decodeRejectsUnknownAssistantBackgroundAndDuplicateProfileIds() {
        val background = encodedRoot()
        background.getJSONObject("data").getJSONArray("assistants").getJSONObject(0)
            .put("background", "RAINBOW")
        assertRejected(background.toString())

        val duplicate = encodedRoot()
        val assistants = duplicate.getJSONObject("data").getJSONArray("assistants")
        assistants.put(JSONObject(assistants.getJSONObject(0).toString()))
        duplicate.getJSONObject("counts").put("assistants", 2)
        assertRejected(duplicate.toString())
    }

    @Test
    fun decodeRejectsCorruptedMetadataAndGenerationData() {
        val metadata = encodedRoot()
        metadata.getJSONObject("data").getJSONArray("messages").getJSONObject(1)
            .put("replyMetadata", "{not json")
        assertRejected(metadata.toString())

        val generation = encodedRoot()
        generation.getJSONObject("data").getJSONArray("assistants").getJSONObject(0)
            .put("generationData", "{\"temperature\":9}")
        assertRejected(generation.toString())

        val overrides = encodedRoot()
        overrides.getJSONObject("data").getJSONArray("conversations").getJSONObject(0)
            .put("assistantOverrides", "[]")
        assertRejected(overrides.toString())
    }

    @Test
    fun decodeRejectsVersion3CountMismatches() {
        val assistants = encodedRoot()
        assistants.getJSONObject("counts").put("assistants", 9)
        assertRejected(assistants.toString())

        val alternatives = encodedRoot()
        alternatives.getJSONObject("counts").put("replyAlternatives", 9)
        assertRejected(alternatives.toString())
    }

    @Test
    fun versionEightRoundTripsPromptOnlyBackupVerbatim() {
        val prompt = SavedPrompt("template-1", "Plan a trip", "  Where in {{city}}?\n{{city}} 🗺️  ")
        val onlyPrompt = BackupSnapshot(emptyList(), emptyList(), savedPrompts = listOf(prompt))
        assertEquals(onlyPrompt, BackupJson.decode(BackupJson.encode(onlyPrompt, 0)))
    }

    @Test
    fun versionSevenHasNoSavedPrompts() {
        val old = encodedRoot().put("formatVersion", 7)
        old.getJSONObject("data").remove("savedPrompts")
        old.getJSONObject("counts").remove("savedPrompts")
        assertEquals(emptyList<SavedPrompt>(), BackupJson.decode(old.toString()).savedPrompts)
    }

    @Test
    fun rejectsInvalidSavedPromptsAndIncorrectCounts() {
        fun row() = JSONObject().put("id", "p1").put("title", "Title").put("text", "Text")
        fun document(prompts: JSONArray, count: Int = prompts.length()) = encodedRoot().apply {
            getJSONObject("data").put("savedPrompts", prompts)
            getJSONObject("counts").put("savedPrompts", count)
        }

        assertRejected(document(JSONArray().put(row()).put(row())).toString())
        assertRejected(document(JSONArray().put(row()), count = 0).toString())
        for (invalid in listOf(
            row().put("id", "../prompt"), row().put("title", " "),
            row().put("title", "t".repeat(81)), row().put("text", " "),
            row().put("text", "x".repeat(32_001)), row().put("text", 15)
        )) {
            assertRejected(document(JSONArray().put(invalid)).toString())
        }
        val missing = encodedRoot()
        missing.getJSONObject("data").remove("savedPrompts")
        assertRejected(missing.toString())
    }

    private fun encodedRoot() =
        JSONObject(BackupJson.encode(snapshot, 1_700_000_000_200))

    private fun assertRejected(json: String) {
        assertThrows(BackupException::class.java) { BackupJson.decode(json) }
    }
}
