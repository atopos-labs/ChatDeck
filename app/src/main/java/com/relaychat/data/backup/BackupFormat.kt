package com.relaychat.data.backup

import com.relaychat.data.ChatFolder
import com.relaychat.data.ChatFolderState
import com.relaychat.data.MessageStatus
import com.relaychat.data.Provider
import com.relaychat.data.Role
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

internal const val BACKUP_FORMAT = "chatdeck.backup"
internal const val BACKUP_FORMAT_VERSION = 2
internal const val BACKUP_JSON_ENTRY = "backup.json"
internal const val BACKUP_ATTACHMENT_ENTRY_PREFIX = "attachments/"

internal const val MAX_BACKUP_BYTES = 64L * 1024 * 1024
internal const val MAX_BACKUP_JSON_BYTES = 32L * 1024 * 1024
internal const val MAX_BACKUP_UNCOMPRESSED_BYTES = 256L * 1024 * 1024
internal const val MAX_ATTACHMENT_BYTES = 12L * 1024 * 1024
internal const val MAX_ATTACHMENTS = 50_000
internal const val MAX_BACKUP_ENTRIES = MAX_ATTACHMENTS + 1
internal const val MAX_ATTACHMENTS_PER_MESSAGE = 4
internal const val MAX_CONVERSATIONS = 10_000
internal const val MAX_MESSAGES = 200_000
internal const val MAX_FOLDERS = 10_000
internal const val MAX_FOLDER_NAME_CHARS = 4_000
internal const val MAX_ID_CHARS = 128
internal const val MAX_TITLE_CHARS = 200
internal const val MAX_MODEL_ID_CHARS = 512
internal const val MAX_MODEL_LABEL_CHARS = 512
internal const val MAX_MESSAGE_CHARS = 2_000_000
internal const val MAX_ERROR_CHARS = 8_000
internal const val MAX_ATTACHMENT_NAME_CHARS = 160
internal const val MAX_MEDIA_TYPE_CHARS = 128
internal const val MAX_POSITION = 1_000_000
internal const val MAX_TIMESTAMP = 253_402_300_799_000L
internal const val MAX_JSON_DEPTH = 24

private val backupIdPattern = Regex("[A-Za-z0-9._:-]{1,$MAX_ID_CHARS}")
private val attachmentIdPattern =
    Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

internal fun isAttachmentId(value: String): Boolean =
    value.length == 36 && value.matches(attachmentIdPattern) && runCatching {
        UUID.fromString(value).toString() == value
    }.getOrDefault(false)

internal fun attachmentEntryName(id: String): String = BACKUP_ATTACHMENT_ENTRY_PREFIX + id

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
    val pinned: Boolean,
    val createdAt: Long? = null,
    val customProviderId: String? = null
)

internal data class BackupMessage(
    val id: String,
    val conversationId: String,
    val position: Int,
    val role: Role,
    val text: String,
    val status: MessageStatus,
    val error: String?,
    val createdAt: Long? = null
)

internal data class BackupAttachment(
    val id: String,
    val messageId: String,
    val conversationId: String,
    val name: String,
    val mediaType: String,
    val size: Long
)

internal data class BackupSnapshot(
    val conversations: List<BackupConversation>,
    val messages: List<BackupMessage>,
    val attachments: List<BackupAttachment> = emptyList(),
    val folders: ChatFolderState = ChatFolderState(),
    /** Version of the document this snapshot came from. New snapshots are version 2. */
    val formatVersion: Int = BACKUP_FORMAT_VERSION
)

/**
 * Logical, versioned backup document. The document deliberately stores chat rows rather than the
 * Room database so a backup stays usable when the database schema changes.
 *
 * Version 1 stored chats and messages only. Version 2 adds timestamps, custom-provider references,
 * chat folders, and attachment descriptors. Attachment bytes live in sibling ZIP entries and are
 * bounded by [BackupArchive]. Unknown root, `data`, conversation, message, attachment, and folder
 * fields are ignored. A newer `formatVersion` is rejected instead of being imported partially.
 * See BACKUP-FORMAT.md.
 */
internal object BackupJson {
    fun encode(snapshot: BackupSnapshot, exportedAt: Long): String {
        validate(snapshot, exportedAt)
        val conversations = JSONArray()
        snapshot.conversations.forEach { conversations.put(it.toJson()) }
        val messages = JSONArray()
        snapshot.messages.forEach { messages.put(it.toJson()) }
        val attachments = JSONArray()
        snapshot.attachments.forEach { attachments.put(it.toJson()) }
        val folders = JSONArray()
        snapshot.folders.folders.forEach { folder ->
            folders.put(JSONObject().put("id", folder.id).put("name", folder.name))
        }
        val assignments = JSONObject()
        snapshot.folders.assignments.toSortedMap().forEach { (chatId, folderId) ->
            assignments.put(chatId, folderId)
        }
        val folderData = JSONObject()
            .put("folders", folders)
            .put("assignments", assignments)
        val data = JSONObject()
            .put("conversations", conversations)
            .put("messages", messages)
            .put("attachments", attachments)
            .put("folders", folderData)
        val json = JSONObject()
            .put("format", BACKUP_FORMAT)
            .put("formatVersion", BACKUP_FORMAT_VERSION)
            .put("exportedAt", exportedAt)
            .put("counts", JSONObject()
                .put("conversations", snapshot.conversations.size)
                .put("messages", snapshot.messages.size)
                .put("attachments", snapshot.attachments.size)
                .put("folders", snapshot.folders.folders.size)
                .put("folderAssignments", snapshot.folders.assignments.size))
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
        if (versionNumber !in 1..BACKUP_FORMAT_VERSION.toLong()) throw damaged()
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
            val conversation = conversationArray.objectValue(index).toConversation(versionNumber >= 2)
            if (!conversationIds.add(conversation.id)) throw damaged()
            conversations += conversation
        }

        val messages = ArrayList<BackupMessage>(messageArray.length())
        val messagesById = HashMap<String, BackupMessage>(messageArray.length())
        val messageIds = HashSet<String>(messageArray.length())
        val positions = HashSet<String>(messageArray.length())
        for (index in 0 until messageArray.length()) {
            val message = messageArray.objectValue(index).toMessage(versionNumber >= 2)
            if (!conversationIds.contains(message.conversationId)) throw damaged()
            if (!messageIds.add(message.id)) throw damaged()
            if (!positions.add("${message.conversationId}:${message.position}")) throw damaged()
            messages += message
            messagesById[message.id] = message
        }

        val attachments = if (versionNumber >= 2) {
            decodeAttachments(data, messagesById)
        } else {
            emptyList()
        }
        val folders = if (versionNumber >= 2) decodeFolders(data) else ChatFolderState()

        val counts = root.objectValue("counts")
        if (counts.int("conversations") != conversations.size || counts.int("messages") != messages.size) {
            throw damaged()
        }
        if (versionNumber >= 2) {
            if (counts.int("attachments") != attachments.size ||
                counts.int("folders") != folders.folders.size ||
                counts.int("folderAssignments") != folders.assignments.size
            ) {
                throw damaged()
            }
        }
        return BackupSnapshot(
            conversations = conversations,
            messages = messages,
            attachments = attachments,
            folders = folders,
            formatVersion = versionNumber.toInt()
        )
    }

    private fun decodeAttachments(
        data: JSONObject,
        messagesById: Map<String, BackupMessage>
    ): List<BackupAttachment> {
        val array = data.arrayValue("attachments")
        if (array.length() > MAX_ATTACHMENTS) {
            throw BackupException("This backup has more attachments than ChatDeck can restore.")
        }
        val attachments = ArrayList<BackupAttachment>(array.length())
        val attachmentIds = HashSet<String>(array.length())
        val perMessage = HashMap<String, Int>()
        for (index in 0 until array.length()) {
            val attachment = array.objectValue(index).toAttachment()
            val message = messagesById[attachment.messageId] ?: throw damaged()
            if (message.conversationId != attachment.conversationId) throw damaged()
            if (!attachmentIds.add(attachment.id)) throw damaged()
            val count = (perMessage[attachment.messageId] ?: 0) + 1
            if (count > MAX_ATTACHMENTS_PER_MESSAGE) throw damaged()
            perMessage[attachment.messageId] = count
            attachments += attachment
        }
        return attachments
    }

    private fun decodeFolders(data: JSONObject): ChatFolderState {
        val folderData = data.objectValue("folders")
        val array = folderData.arrayValue("folders")
        if (array.length() > MAX_FOLDERS) {
            throw BackupException("This backup has more folders than ChatDeck can restore.")
        }
        val folders = ArrayList<ChatFolder>(array.length())
        val folderIds = HashSet<String>(array.length())
        for (index in 0 until array.length()) {
            val item = array.objectValue(index)
            val id = item.string("id", MAX_ID_CHARS, allowEmpty = false)
            if (!id.matches(backupIdPattern) || !folderIds.add(id)) throw damaged()
            val name = item.string("name", MAX_FOLDER_NAME_CHARS, allowEmpty = false)
            if (name.isBlank()) throw damaged()
            folders += ChatFolder(id, name)
        }
        val assignmentJson = folderData.objectValue("assignments")
        if (assignmentJson.length() > MAX_CONVERSATIONS) throw damaged()
        val assignments = LinkedHashMap<String, String>()
        val keys = assignmentJson.keys()
        while (keys.hasNext()) {
            val chatId = keys.next()
            val folderId = assignmentJson.opt(chatId)
            if (!chatId.matches(backupIdPattern) || folderId !is String || folderId !in folderIds) {
                throw damaged()
            }
            assignments[chatId] = folderId
        }
        return ChatFolderState(folders, assignments)
    }

    private fun JSONObject.toConversation(readNewFields: Boolean): BackupConversation {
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
            pinned = boolean("pinned"),
            createdAt = if (readNewFields) optionalLong("createdAt") else null,
            customProviderId = if (readNewFields) optionalString("customProviderId", MAX_ID_CHARS) else null
        ).also { conversation ->
            if (conversation.createdAt != null && conversation.createdAt !in 0..MAX_TIMESTAMP) throw damaged()
            if (conversation.customProviderId != null && !conversation.customProviderId.matches(backupIdPattern)) {
                throw damaged()
            }
        }
    }

    private fun JSONObject.toMessage(readNewFields: Boolean): BackupMessage {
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
        val createdAt = if (readNewFields) optionalLong("createdAt") else null
        if (createdAt != null && createdAt !in 0..MAX_TIMESTAMP) throw damaged()
        return BackupMessage(
            id = id,
            conversationId = conversationId,
            position = position,
            role = role,
            text = text,
            status = status,
            error = optionalString("error", MAX_ERROR_CHARS),
            createdAt = createdAt
        )
    }

    private fun JSONObject.toAttachment(): BackupAttachment {
        val id = string("id", MAX_ID_CHARS, allowEmpty = false)
        if (!isAttachmentId(id)) throw damaged()
        val messageId = string("messageId", MAX_ID_CHARS, allowEmpty = false)
        if (!messageId.matches(backupIdPattern)) throw damaged()
        val conversationId = string("conversationId", MAX_ID_CHARS, allowEmpty = false)
        if (!conversationId.matches(backupIdPattern)) throw damaged()
        val name = string("name", MAX_ATTACHMENT_NAME_CHARS, allowEmpty = false)
        if (name.isBlank()) throw damaged()
        val mediaType = string("mediaType", MAX_MEDIA_TYPE_CHARS, allowEmpty = false)
        if (mediaType.isBlank()) throw damaged()
        val size = long("size")
        if (size !in 1..MAX_ATTACHMENT_BYTES) throw damaged()
        return BackupAttachment(id, messageId, conversationId, name, mediaType, size)
    }

    private fun BackupConversation.toJson() = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("provider", provider.name)
        .put("modelId", modelId)
        .put("modelLabel", modelLabel)
        .put("updatedAt", updatedAt)
        .put("pinned", pinned)
        .apply {
            createdAt?.let { put("createdAt", it) }
            customProviderId?.let { put("customProviderId", it) }
        }

    private fun BackupMessage.toJson() = JSONObject()
        .put("id", id)
        .put("conversationId", conversationId)
        .put("position", position)
        .put("role", role.name)
        .put("text", text)
        .put("status", status.name)
        .apply {
            error?.let { put("error", it) }
            createdAt?.let { put("createdAt", it) }
        }

    private fun BackupAttachment.toJson() = JSONObject()
        .put("id", id)
        .put("messageId", messageId)
        .put("conversationId", conversationId)
        .put("name", name)
        .put("mediaType", mediaType)
        .put("size", size)

    private fun validate(snapshot: BackupSnapshot, exportedAt: Long) {
        if (exportedAt !in 0..MAX_TIMESTAMP) {
            throw BackupException("ChatDeck couldn’t create a backup because the device date is invalid.")
        }
        if (snapshot.conversations.size > MAX_CONVERSATIONS || snapshot.messages.size > MAX_MESSAGES ||
            snapshot.attachments.size > MAX_ATTACHMENTS
        ) {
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
                (conversation.createdAt != null && conversation.createdAt !in 0..MAX_TIMESTAMP) ||
                (conversation.customProviderId != null &&
                    !conversation.customProviderId.matches(backupIdPattern)) ||
                !conversationIds.add(conversation.id)
            ) {
                throw BackupException("Some local chat data can’t be backed up because it is outside ChatDeck’s limits.")
            }
        }
        val messageIds = HashSet<String>(snapshot.messages.size)
        val messagesById = HashMap<String, BackupMessage>(snapshot.messages.size)
        val positions = HashSet<String>(snapshot.messages.size)
        snapshot.messages.forEach { message ->
            if (!message.id.matches(backupIdPattern) ||
                !conversationIds.contains(message.conversationId) ||
                message.position !in 0..MAX_POSITION ||
                message.text.length > MAX_MESSAGE_CHARS ||
                (message.error?.length ?: 0) > MAX_ERROR_CHARS ||
                (message.createdAt != null && message.createdAt !in 0..MAX_TIMESTAMP) ||
                !messageIds.add(message.id) ||
                !positions.add("${message.conversationId}:${message.position}")
            ) {
                throw BackupException("Some local chat data can’t be backed up because it is outside ChatDeck’s limits.")
            }
            messagesById[message.id] = message
        }
        val attachmentIds = HashSet<String>(snapshot.attachments.size)
        val perMessage = HashMap<String, Int>()
        snapshot.attachments.forEach { attachment ->
            val message = messagesById[attachment.messageId]
            if (!isAttachmentId(attachment.id) ||
                message == null ||
                message.conversationId != attachment.conversationId ||
                attachment.name.isBlank() ||
                attachment.name.length > MAX_ATTACHMENT_NAME_CHARS ||
                attachment.mediaType.isBlank() ||
                attachment.mediaType.length > MAX_MEDIA_TYPE_CHARS ||
                attachment.size !in 1..MAX_ATTACHMENT_BYTES ||
                !attachmentIds.add(attachment.id)
            ) {
                throw BackupException("Some local attachments can’t be backed up because they are outside ChatDeck’s limits.")
            }
            val count = (perMessage[attachment.messageId] ?: 0) + 1
            if (count > MAX_ATTACHMENTS_PER_MESSAGE) {
                throw BackupException("Some local attachments can’t be backed up because they are outside ChatDeck’s limits.")
            }
            perMessage[attachment.messageId] = count
        }
        if (snapshot.folders.folders.size > MAX_FOLDERS) {
            throw BackupException("Your chat folders are too large for one backup file.")
        }
        val folderIds = HashSet<String>(snapshot.folders.folders.size)
        snapshot.folders.folders.forEach { folder ->
            if (!folder.id.matches(backupIdPattern) ||
                folder.name.isBlank() ||
                folder.name.length > MAX_FOLDER_NAME_CHARS ||
                !folderIds.add(folder.id)
            ) {
                throw BackupException("Some local chat folders can’t be backed up because they are outside ChatDeck’s limits.")
            }
        }
        if (snapshot.folders.assignments.size > MAX_CONVERSATIONS) {
            throw BackupException("Your chat folders are too large for one backup file.")
        }
        snapshot.folders.assignments.forEach { (chatId, folderId) ->
            if (!chatId.matches(backupIdPattern) || folderId !in folderIds) {
                throw BackupException("Some local chat folders can’t be backed up because they are outside ChatDeck’s limits.")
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

    private fun JSONObject.optionalLong(name: String): Long? = when (val value = opt(name)) {
        null, JSONObject.NULL -> null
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
