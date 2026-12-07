package com.relaychat.data.backup

import com.relaychat.data.MessageStatus
import com.relaychat.data.Provider
import com.relaychat.data.Role
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal const val BACKUP_FORMAT = "chatdeck.backup"
internal const val BACKUP_FORMAT_VERSION = 1
internal const val BACKUP_JSON_ENTRY = "backup.json"

internal const val MAX_BACKUP_BYTES = 64L * 1024 * 1024
internal const val MAX_BACKUP_JSON_BYTES = 32L * 1024 * 1024
internal const val MAX_CONVERSATIONS = 10_000
internal const val MAX_MESSAGES = 200_000
internal const val MAX_ID_CHARS = 128
internal const val MAX_TITLE_CHARS = 200
internal const val MAX_MODEL_ID_CHARS = 512
internal const val MAX_MODEL_LABEL_CHARS = 512
internal const val MAX_MESSAGE_CHARS = 2_000_000
internal const val MAX_ERROR_CHARS = 8_000
internal const val MAX_POSITION = 1_000_000
internal const val MAX_TIMESTAMP = 253_402_300_799_000L
internal const val MAX_JSON_DEPTH = 24

private val backupIdPattern = Regex("[A-Za-z0-9._:-]{1,$MAX_ID_CHARS}")

/**
 * A user-facing backup failure. Messages are safe to show in the UI and never contain chat text,
 * API keys, or other credentials.
 */
class BackupException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal data class BackupConversation(
    val id: String,
    val title: String,
    val provider: Provider,
    val modelId: String,
    val modelLabel: String,
    val updatedAt: Long,
    val pinned: Boolean
)

internal data class BackupMessage(
    val id: String,
    val conversationId: String,
    val position: Int,
    val role: Role,
    val text: String,
    val status: MessageStatus,
    val error: String?
)

internal data class BackupSnapshot(
    val conversations: List<BackupConversation>,
    val messages: List<BackupMessage>
)

/**
 * Logical, versioned backup document. The document deliberately stores chat rows rather than the
 * Room database so a backup stays usable when the database schema changes.
 *
 * Unknown root, `data`, conversation, and message fields are ignored. A newer `formatVersion` is
 * rejected instead of being imported partially: a future writer that adds attachments, custom
 * provider IDs, or credentials must bump [BACKUP_FORMAT_VERSION] and teach this reader the new
 * fields. See BACKUP-FORMAT.md.
 */
internal object BackupJson {
    fun encode(snapshot: BackupSnapshot, exportedAt: Long): String {
        validate(snapshot, exportedAt)
        val conversations = JSONArray()
        snapshot.conversations.forEach { conversations.put(it.toJson()) }
        val messages = JSONArray()
        snapshot.messages.forEach { messages.put(it.toJson()) }
        val data = JSONObject()
            .put("conversations", conversations)
            .put("messages", messages)
        val json = JSONObject()
            .put("format", BACKUP_FORMAT)
            .put("formatVersion", BACKUP_FORMAT_VERSION)
            .put("exportedAt", exportedAt)
            .put("counts", JSONObject()
                .put("conversations", snapshot.conversations.size)
                .put("messages", snapshot.messages.size))
            .put("data", data)
            .toString()
        if (json.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_JSON_BYTES) {
            throw BackupException("Your chat history is too large for one backup file.")
        }
        return json
    }

    fun decode(json: String): BackupSnapshot {
        if (json.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_JSON_BYTES) {
            throw BackupException("This backup is too large to open.")
        }
        if (!hasBoundedNesting(json)) throw damaged()
        val root = try {
            JSONObject(json)
        } catch (_: JSONException) {
            throw damaged()
        }
        if (root.opt("format") != BACKUP_FORMAT) throw damaged()
        val version = root.opt("formatVersion")
        if (version !is Int && version !is Long) throw damaged()
        val versionNumber = (version as Number).toLong()
        if (versionNumber > BACKUP_FORMAT_VERSION) {
            throw BackupException("This backup was made by a newer version of ChatDeck. Update the app to restore it.")
        }
        if (versionNumber != BACKUP_FORMAT_VERSION.toLong()) throw damaged()
        val exportedAt = root.long("exportedAt")
        if (exportedAt !in 0..MAX_TIMESTAMP) throw damaged()

        val data = root.objectValue("data")
        val conversationArray = data.arrayValue("conversations")
        val messageArray = data.arrayValue("messages")
        if (conversationArray.length() > MAX_CONVERSATIONS || messageArray.length() > MAX_MESSAGES) {
            throw BackupException("This backup has more chats or messages than ChatDeck can restore.")
        }

        val conversations = ArrayList<BackupConversation>(conversationArray.length())
        val conversationIds = HashSet<String>(conversationArray.length())
        for (index in 0 until conversationArray.length()) {
            val conversation = conversationArray.objectValue(index).toConversation()
            if (!conversationIds.add(conversation.id)) throw damaged()
            conversations += conversation
        }

        val messages = ArrayList<BackupMessage>(messageArray.length())
        val messageIds = HashSet<String>(messageArray.length())
        val positions = HashSet<String>(messageArray.length())
        for (index in 0 until messageArray.length()) {
            val message = messageArray.objectValue(index).toMessage()
            if (!conversationIds.contains(message.conversationId)) throw damaged()
            if (!messageIds.add(message.id)) throw damaged()
            if (!positions.add("${message.conversationId}:${message.position}")) throw damaged()
            messages += message
        }

        val counts = root.objectValue("counts")
        if (counts.int("conversations") != conversations.size || counts.int("messages") != messages.size) {
            throw damaged()
        }
        return BackupSnapshot(conversations, messages)
    }

    private fun JSONObject.toConversation(): BackupConversation {
        val id = string("id", MAX_ID_CHARS, allowEmpty = false)
        if (!id.matches(backupIdPattern)) throw damaged()
        val title = string("title", MAX_TITLE_CHARS, allowEmpty = false)
        if (title.isBlank()) throw damaged()
        val providerName = string("provider", MAX_ID_CHARS, allowEmpty = false)
        val provider = Provider.entries.firstOrNull { it.name == providerName } ?: throw damaged()
        val updatedAt = long("updatedAt")
        if (updatedAt !in 0..MAX_TIMESTAMP) throw damaged()
        return BackupConversation(
            id = id,
            title = title,
            provider = provider,
            modelId = string("modelId", MAX_MODEL_ID_CHARS),
            modelLabel = string("modelLabel", MAX_MODEL_LABEL_CHARS),
            updatedAt = updatedAt,
            pinned = boolean("pinned")
        )
    }

    private fun JSONObject.toMessage(): BackupMessage {
        val id = string("id", MAX_ID_CHARS, allowEmpty = false)
        if (!id.matches(backupIdPattern)) throw damaged()
        val conversationId = string("conversationId", MAX_ID_CHARS, allowEmpty = false)
        val position = int("position")
        if (position < 0 || position > MAX_POSITION) throw damaged()
        val role = when (string("role", 16, allowEmpty = false)) {
            Role.USER.name -> Role.USER
            Role.ASSISTANT.name -> Role.ASSISTANT
            else -> throw damaged()
        }
        val text = string("text", MAX_MESSAGE_CHARS)
        val status = when (string("status", 16, allowEmpty = false)) {
            MessageStatus.COMPLETE.name -> MessageStatus.COMPLETE
            MessageStatus.STREAMING.name -> MessageStatus.STREAMING
            MessageStatus.STOPPED.name -> MessageStatus.STOPPED
            MessageStatus.FAILED.name -> MessageStatus.FAILED
            else -> throw damaged()
        }
        return BackupMessage(
            id = id,
            conversationId = conversationId,
            position = position,
            role = role,
            text = text,
            status = status,
            error = optionalString("error", MAX_ERROR_CHARS)
        )
    }

    private fun BackupConversation.toJson() = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("provider", provider.name)
        .put("modelId", modelId)
        .put("modelLabel", modelLabel)
        .put("updatedAt", updatedAt)
        .put("pinned", pinned)

    private fun BackupMessage.toJson() = JSONObject()
        .put("id", id)
        .put("conversationId", conversationId)
        .put("position", position)
        .put("role", role.name)
        .put("text", text)
        .put("status", status.name)
        .apply { error?.let { put("error", it) } }

    private fun validate(snapshot: BackupSnapshot, exportedAt: Long) {
        if (exportedAt !in 0..MAX_TIMESTAMP) {
            throw BackupException("ChatDeck couldn’t create a backup because the device date is invalid.")
        }
        if (snapshot.conversations.size > MAX_CONVERSATIONS || snapshot.messages.size > MAX_MESSAGES) {
            throw BackupException("Your chat history is too large for one backup file.")
        }
        val conversationIds = HashSet<String>(snapshot.conversations.size)
        snapshot.conversations.forEach { conversation ->
            if (!conversation.id.matches(backupIdPattern) ||
                conversation.title.isBlank() ||
                conversation.title.length > MAX_TITLE_CHARS ||
                conversation.modelId.length > MAX_MODEL_ID_CHARS ||
                conversation.modelLabel.length > MAX_MODEL_LABEL_CHARS ||
                conversation.updatedAt !in 0..MAX_TIMESTAMP ||
                !conversationIds.add(conversation.id)
            ) {
                throw BackupException("Some local chat data can’t be backed up because it is outside ChatDeck’s limits.")
            }
        }
        val messageIds = HashSet<String>(snapshot.messages.size)
        val positions = HashSet<String>(snapshot.messages.size)
        snapshot.messages.forEach { message ->
            if (!message.id.matches(backupIdPattern) ||
                !conversationIds.contains(message.conversationId) ||
                message.position !in 0..MAX_POSITION ||
                message.text.length > MAX_MESSAGE_CHARS ||
                (message.error?.length ?: 0) > MAX_ERROR_CHARS ||
                !messageIds.add(message.id) ||
                !positions.add("${message.conversationId}:${message.position}")
            ) {
                throw BackupException("Some local chat data can’t be backed up because it is outside ChatDeck’s limits.")
            }
        }
    }

    private fun JSONObject.string(name: String, maxChars: Int, allowEmpty: Boolean = true): String {
        val value = opt(name)
        if (value !is String || value.length > maxChars || (!allowEmpty && value.isEmpty())) throw damaged()
        return value
    }

    private fun JSONObject.optionalString(name: String, maxChars: Int): String? = when (val value = opt(name)) {
        null, JSONObject.NULL -> null
        is String -> if (value.length <= maxChars) value else throw damaged()
        else -> throw damaged()
    }

    private fun JSONObject.long(name: String): Long = when (val value = opt(name)) {
        is Int -> value.toLong()
        is Long -> value
        else -> throw damaged()
    }

    private fun JSONObject.int(name: String): Int = when (val value = opt(name)) {
        is Int -> value
        is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else throw damaged()
        else -> throw damaged()
    }

    private fun JSONObject.boolean(name: String): Boolean = when (val value = opt(name)) {
        is Boolean -> value
        else -> throw damaged()
    }

    private fun JSONObject.objectValue(name: String): JSONObject =
        opt(name) as? JSONObject ?: throw damaged()

    private fun JSONObject.arrayValue(name: String): JSONArray =
        opt(name) as? JSONArray ?: throw damaged()

    private fun JSONArray.objectValue(index: Int): JSONObject =
        opt(index) as? JSONObject ?: throw damaged()

    private fun damaged() = BackupException("This file isn’t a valid ChatDeck backup. Choose a backup created by ChatDeck.")

    /**
     * Rejects pathological nesting before org.json’s recursive parser can overflow the stack.
     * ChatDeck’s own document is four levels deep; unknown extension fields may go deeper but
     * never need to.
     */
    private fun hasBoundedNesting(json: String): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (character in json) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    character == '\\' -> escaped = true
                    character == '"' -> inString = false
                }
            } else {
                when (character) {
                    '"' -> inString = true
                    '{', '[' -> if (++depth > MAX_JSON_DEPTH) return false
                    '}', ']' -> if (--depth < 0) return false
                }
            }
        }
        return depth == 0
    }
}
