package com.relaychat.data.backup

import com.relaychat.data.MessageStatus
import com.relaychat.data.Provider
import com.relaychat.data.Role
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupFormatTest {
    private val snapshot = BackupSnapshot(
        conversations = listOf(
            BackupConversation(
                id = "chat-1",
                title = "First chat",
                provider = Provider.OPENAI,
                modelId = "gpt-4.1-mini",
                modelLabel = "GPT-4.1 mini",
                updatedAt = 1_700_000_000_000,
                pinned = true
            ),
            BackupConversation(
                id = "chat-2",
                title = "Second chat",
                provider = Provider.ANTHROPIC,
                modelId = "claude-sonnet",
                modelLabel = "Claude",
                updatedAt = 1_700_000_000_100,
                pinned = false
            )
        ),
        messages = listOf(
            BackupMessage("msg-1", "chat-1", 0, Role.USER, "Hello\nworld", MessageStatus.COMPLETE, null),
            BackupMessage("msg-2", "chat-1", 1, Role.ASSISTANT, "Hi", MessageStatus.FAILED, "Network error"),
            BackupMessage("msg-3", "chat-2", 0, Role.USER, "Question", MessageStatus.STOPPED, null)
        )
    )

    @Test
    fun roundTripPreservesLogicalChatData() {
        val json = BackupJson.encode(snapshot, 1_700_000_000_200)
        val root = JSONObject(json)
        assertEquals(BACKUP_FORMAT, root.getString("format"))
        assertEquals(BACKUP_FORMAT_VERSION, root.getInt("formatVersion"))
        assertEquals(snapshot, BackupJson.decode(json))
    }

    @Test
    fun decodeIgnoresUnknownFieldsForForwardCompatibility() {
        val root = JSONObject(BackupJson.encode(snapshot, 1_700_000_000_200))
        root.put("futureRootField", "ignored")
        val data = root.getJSONObject("data")
        data.put("attachments", JSONArray())
        data.getJSONArray("conversations").getJSONObject(0).put("customProviderId", "custom_future")
        data.getJSONArray("messages").getJSONObject(0).put("attachments", JSONArray())
        assertEquals(snapshot, BackupJson.decode(root.toString()))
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

    private fun encodedRoot() =
        JSONObject(BackupJson.encode(snapshot, 1_700_000_000_200))

    private fun assertRejected(json: String) {
        assertThrows(BackupException::class.java) { BackupJson.decode(json) }
    }
}
