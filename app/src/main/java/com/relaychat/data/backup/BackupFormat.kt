package com.relaychat.data.backup

import com.relaychat.data.AssistantBackground
import com.relaychat.data.ChatCompaction
import com.relaychat.data.ChatFolder
import com.relaychat.data.ChatFolderState
import com.relaychat.data.GenerationPreferences
import com.relaychat.data.MessageStatus
import com.relaychat.data.Provider
import com.relaychat.data.SavedPrompt
import com.relaychat.data.Role
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

internal const val BACKUP_FORMAT = "chatdeck.backup"
internal const val BACKUP_FORMAT_VERSION = 8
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
internal const val MAX_REPLY_ALTERNATIVES = 500_000
internal const val MAX_ASSISTANTS = 10_000
private const val MAX_SAVED_PROMPTS = 10_000
private const val MAX_SAVED_PROMPT_TITLE = 80
private const val MAX_SAVED_PROMPT_TEXT = 32_000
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
internal const val MAX_ASSISTANT_NAME_CHARS = 80
internal const val MAX_AVATAR_CHARS = 16
internal const val MAX_GENERATION_DATA_CHARS = 256_000
internal const val MAX_REPLY_METADATA_CHARS = 2_000_000
internal const val MAX_POSITION = 1_000_000
internal const val MAX_REPLY_ORDINAL = 1_000_000
internal const val MAX_TIMESTAMP = 253_402_300_799_000L
private const val MAX_COMPACTION_SUMMARY_CHARS = 4_096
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
    val customProviderId: String? = null,
    val assistantId: String? = null,
    val assistantOverrides: String? = null,
    val assistantModelOverride: Boolean = false,
    val archived: Boolean = false,
    val compaction: ChatCompaction? = null
)

internal data class BackupMessage(
    val id: String,
    val conversationId: String,
    val position: Int,
    val role: Role,
    val text: String,
    val status: MessageStatus,
    val error: String?,
    val createdAt: Long? = null,
    val variantOrdinal: Int = 0,
    val replyMetadata: String? = null,
    val bookmarkedAt: Long? = null
)

internal data class BackupReplyAlternative(
    val messageId: String,
    val ordinal: Int,
    val text: String,
    val status: MessageStatus,
    val error: String?,
    val createdAt: Long?,
    val replyMetadata: String? = null
)

internal data class BackupAssistant(
    val id: String,
    val name: String,
    val providerId: String,
    val modelId: String,
    val modelLabel: String,
    val avatar: String,
    val background: AssistantBackground,
    val generationData: String?,
    val archived: Boolean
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
    val replyAlternatives: List<BackupReplyAlternative> = emptyList(),
    val assistants: List<BackupAssistant> = emptyList(),
    /** Version of the document this snapshot came from. */
    val formatVersion: Int = BACKUP_FORMAT_VERSION,
    val savedPrompts: List<SavedPrompt> = emptyList()
)

/**
 * Logical, versioned backup document. The document deliberately stores chat rows rather than the
 * Room database so a backup stays usable when the database schema changes.
 *
 * Version 1 stored chats and messages only. Version 2 adds timestamps, custom-provider references,
 * chat folders, and attachment descriptors. Version 3 adds reply metadata, all stored reply
 * alternatives with their active ordinal, assistant profiles, and the assistant settings assigned
 * to a conversation. Version 6 allows messages to share an attachment file. Version 7 adds
 * chat compaction summaries. Version 8 includes saved prompts and templates. Attachment bytes
 * live in sibling ZIP entries and are bounded by
 * [BackupArchive]. Unknown root, `data`, conversation, message, attachment, and folder fields are
 * ignored. A newer `formatVersion` is rejected instead of being imported partially. See
 * BACKUP-FORMAT.md.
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
        val alternatives = JSONArray()
        snapshot.replyAlternatives.forEach { alternatives.put(it.toJson()) }
        val assistants = JSONArray()
        snapshot.assistants.forEach { assistants.put(it.toJson()) }
        val prompts = JSONArray()
        snapshot.savedPrompts.forEach {
            prompts.put(JSONObject().put("id", it.id).put("title", it.title).put("text", it.text))
        }
        val folders = JSONArray()
        snapshot.folders.folders.forEach { folder ->
            folders.put(folder.toJson())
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
            .put("replyAlternatives", alternatives)
            .put("assistants", assistants)
            .put("savedPrompts", prompts)
            .put("folders", folderData)
        val json = JSONObject()
            .put("format", BACKUP_FORMAT)
            .put("formatVersion", BACKUP_FORMAT_VERSION)
            .put("exportedAt", exportedAt)
            .put("counts", JSONObject()
                .put("conversations", snapshot.conversations.size)
                .put("messages", snapshot.messages.size)
                .put("attachments", snapshot.attachments.size)
                .put("replyAlternatives", snapshot.replyAlternatives.size)
                .put("assistants", snapshot.assistants.size)
                .put("savedPrompts", snapshot.savedPrompts.size)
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

        val assistants = if (versionNumber >= 3) decodeAssistants(data) else emptyList()
        val assistantIds = assistants.mapTo(HashSet(assistants.size)) { it.id }

        val conversations = ArrayList<BackupConversation>(conversationArray.length())
        val conversationIds = HashSet<String>(conversationArray.length())
        for (index in 0 until conversationArray.length()) {
            val conversation = conversationArray.objectValue(index).toConversation(versionNumber.toInt())
            if (!conversationIds.add(conversation.id)) throw damaged()
            if (conversation.assistantId != null && conversation.assistantId !in assistantIds) throw damaged()
            conversations += conversation
        }

        val messages = ArrayList<BackupMessage>(messageArray.length())
        val messagesById = HashMap<String, BackupMessage>(messageArray.length())
        val messageIds = HashSet<String>(messageArray.length())
        val positions = HashSet<String>(messageArray.length())
        for (index in 0 until messageArray.length()) {
            val message = messageArray.objectValue(index).toMessage(versionNumber.toInt())
            if (!conversationIds.contains(message.conversationId)) throw damaged()
            if (!messageIds.add(message.id)) throw damaged()
            if (!positions.add("${message.conversationId}:${message.position}")) throw damaged()
            messages += message
            messagesById[message.id] = message
        }

        val attachments = if (versionNumber >= 2) {
            decodeAttachments(data, messagesById, versionNumber.toInt())
        } else {
            emptyList()
        }
        validateCompactions(conversations, messages, attachments) { throw damaged() }
        val replyAlternatives = if (versionNumber >= 3) {
            decodeReplyAlternatives(data, messagesById)
        } else {
            emptyList()
        }
        val folders = if (versionNumber >= 2) decodeFolders(data) else ChatFolderState()

        val savedPrompts = if (versionNumber >= 8) decodeSavedPrompts(data) else emptyList()
        val counts = root.objectValue("counts")
        if (versionNumber >= 8 && counts.int("savedPrompts") != savedPrompts.size) throw damaged()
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
        if (versionNumber >= 3) {
            if (counts.optionalInt("replyAlternatives")?.let { it != replyAlternatives.size } == true ||
                counts.optionalInt("assistants")?.let { it != assistants.size } == true
            ) {
                throw damaged()
            }
        }
        return BackupSnapshot(
            conversations = conversations,
            messages = messages,
            attachments = attachments,
            folders = folders,
            replyAlternatives = replyAlternatives,
            assistants = assistants,
            savedPrompts = savedPrompts,
            formatVersion = versionNumber.toInt()
        )
    }

    private fun decodeAttachments(
        data: JSONObject,
        messagesById: Map<String, BackupMessage>,
        version: Int
    ): List<BackupAttachment> {
        val array = data.arrayValue("attachments")
        if (array.length() > MAX_ATTACHMENTS) {
            throw BackupException("This backup has more attachments than ChatDeck can restore.")
        }
        val attachments = List(array.length()) { index -> array.objectValue(index).toAttachment() }
        validateAttachmentReferences(attachments, messagesById, allowSharing = version >= 6) { throw damaged() }
        return attachments
    }

    private fun validateAttachmentReferences(
        attachments: List<BackupAttachment>,
        messagesById: Map<String, BackupMessage>,
        allowSharing: Boolean,
        reject: () -> Nothing
    ) {
        val sizesById = HashMap<String, Long>()
        val idsByMessage = HashMap<String, MutableSet<String>>()
        attachments.forEach { attachment ->
            val message = messagesById[attachment.messageId] ?: reject()
            if (message.conversationId != attachment.conversationId) reject()
            val existingSize = sizesById.putIfAbsent(attachment.id, attachment.size)
            if (existingSize != null && (!allowSharing || existingSize != attachment.size)) reject()
            val messageAttachments = idsByMessage.getOrPut(attachment.messageId) {
                HashSet(MAX_ATTACHMENTS_PER_MESSAGE)
            }
            if (!messageAttachments.add(attachment.id) || messageAttachments.size > MAX_ATTACHMENTS_PER_MESSAGE) {
                reject()
            }
        }
    }

    private fun decodeSavedPrompts(data: JSONObject): List<SavedPrompt> {
        val array = data.arrayValue("savedPrompts")
        if (array.length() > MAX_SAVED_PROMPTS) throw damaged()
        val prompts = List(array.length()) { index ->
            val item = array.objectValue(index)
            SavedPrompt(
                item.string("id", MAX_ID_CHARS),
                item.string("title", MAX_SAVED_PROMPT_TITLE),
                item.string("text", MAX_SAVED_PROMPT_TEXT)
            )
        }
        if (!validSavedPrompts(prompts)) throw damaged()
        return prompts
    }

    private fun validSavedPrompts(prompts: List<SavedPrompt>): Boolean {
        val ids = HashSet<String>()
        return prompts.size <= MAX_SAVED_PROMPTS && prompts.all {
            it.id.matches(backupIdPattern) && ids.add(it.id) &&
                it.title.isNotBlank() && it.title.length <= MAX_SAVED_PROMPT_TITLE &&
                it.text.isNotBlank() && it.text.length <= MAX_SAVED_PROMPT_TEXT
        }
    }

    private fun decodeAssistants(data: JSONObject): List<BackupAssistant> {
        val array = data.optionalArray("assistants")
        if (array.length() > MAX_ASSISTANTS) {
            throw BackupException("This backup has more assistants than ChatDeck can restore.")
        }
        val assistants = ArrayList<BackupAssistant>(array.length())
        val assistantIds = HashSet<String>(array.length())
        for (index in 0 until array.length()) {
            val assistant = array.objectValue(index).toAssistant()
            if (!assistantIds.add(assistant.id)) throw damaged()
            assistants += assistant
        }
        return assistants
    }

    private fun decodeReplyAlternatives(
        data: JSONObject,
        messagesById: Map<String, BackupMessage>
    ): List<BackupReplyAlternative> {
        val array = data.optionalArray("replyAlternatives")
        if (array.length() > MAX_REPLY_ALTERNATIVES) {
            throw BackupException("This backup has more reply versions than ChatDeck can restore.")
        }
        val alternatives = ArrayList<BackupReplyAlternative>(array.length())
        val ordinals = HashSet<String>(array.length())
        val highestOrdinal = HashMap<String, Int>()
        for (index in 0 until array.length()) {
            val alternative = array.objectValue(index).toReplyAlternative()
            val message = messagesById[alternative.messageId] ?: throw damaged()
            if (message.role != Role.ASSISTANT) throw damaged()
            if (!ordinals.add("${alternative.messageId}:${alternative.ordinal}")) throw damaged()
            val highest = maxOf(highestOrdinal[alternative.messageId] ?: -1, alternative.ordinal)
            highestOrdinal[alternative.messageId] = highest
            alternatives += alternative
        }
        messagesById.values.forEach { message ->
            if (message.role == Role.ASSISTANT && message.variantOrdinal > 0) {
                val highest = highestOrdinal[message.id] ?: throw damaged()
                if (message.variantOrdinal > highest + 1) throw damaged()
            }
        }
        return alternatives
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
            val project = if (item.isNull("project")) null else try {
                com.relaychat.data.ChatProject.fromJson(item.objectValue("project"))
            } catch (_: IllegalArgumentException) {
                throw damaged()
            } catch (_: org.json.JSONException) {
                throw damaged()
            }
            folders += ChatFolder(id, name, project)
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

    private fun JSONObject.toConversation(version: Int): BackupConversation {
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
            createdAt = if (version >= 2) optionalLong("createdAt") else null,
            customProviderId = if (version >= 2) optionalString("customProviderId", MAX_ID_CHARS) else null,
            assistantId = if (version >= 3) optionalString("assistantId", MAX_ID_CHARS) else null,
            assistantOverrides = if (version >= 3) embeddedGeneration("assistantOverrides") else null,
            assistantModelOverride = if (version >= 3) optionalBoolean("assistantModelOverride") ?: false else false,
            archived = if (version >= 5) optionalBoolean("archived") ?: false else false,
            compaction = if (version >= 7 && has("compaction")) {
                objectValue("compaction").let { compacted ->
                    ChatCompaction(
                        id,
                        compacted.int("throughPosition"),
                        compacted.string("fingerprint", 64, allowEmpty = false),
                        compacted.string("summary", MAX_COMPACTION_SUMMARY_CHARS, allowEmpty = false)
                    )
                }
            } else null
        ).also { conversation ->
            if (conversation.createdAt != null && conversation.createdAt !in 0..MAX_TIMESTAMP) throw damaged()
            if (conversation.customProviderId != null && !conversation.customProviderId.matches(backupIdPattern)) {
                throw damaged()
            }
            if (conversation.assistantId != null && !conversation.assistantId.matches(backupIdPattern)) {
                throw damaged()
            }
        }
    }

    private fun JSONObject.toMessage(version: Int): BackupMessage {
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
        val createdAt = if (version >= 2) optionalLong("createdAt") else null
        if (createdAt != null && createdAt !in 0..MAX_TIMESTAMP) throw damaged()
        val bookmarkedAt = if (version >= 4) optionalLong("bookmarkedAt") else null
        if (bookmarkedAt != null && bookmarkedAt !in 0..MAX_TIMESTAMP) throw damaged()
        val variantOrdinal = if (version >= 3) optionalInt("variantOrdinal") ?: 0 else 0
        if (variantOrdinal !in 0..MAX_REPLY_ORDINAL || (role == Role.USER && variantOrdinal != 0)) throw damaged()
        return BackupMessage(
            id = id,
            conversationId = conversationId,
            position = position,
            role = role,
            text = text,
            status = status,
            error = optionalString("error", MAX_ERROR_CHARS),
            createdAt = createdAt,
            variantOrdinal = variantOrdinal,
            replyMetadata = if (version >= 3) embeddedJson("replyMetadata", MAX_REPLY_METADATA_CHARS) else null,
            bookmarkedAt = bookmarkedAt
        )
    }

    private fun JSONObject.toReplyAlternative(): BackupReplyAlternative {
        val messageId = string("messageId", MAX_ID_CHARS, allowEmpty = false)
        if (!messageId.matches(backupIdPattern)) throw damaged()
        val ordinal = int("ordinal")
        if (ordinal !in 0..MAX_REPLY_ORDINAL) throw damaged()
        val status = when (string("status", 16, allowEmpty = false)) {
            MessageStatus.COMPLETE.name -> MessageStatus.COMPLETE
            MessageStatus.STREAMING.name -> MessageStatus.STREAMING
            MessageStatus.STOPPED.name -> MessageStatus.STOPPED
            MessageStatus.FAILED.name -> MessageStatus.FAILED
            else -> throw damaged()
        }
        val createdAt = optionalLong("createdAt")
        if (createdAt != null && createdAt !in 0..MAX_TIMESTAMP) throw damaged()
        return BackupReplyAlternative(
            messageId = messageId,
            ordinal = ordinal,
            text = string("text", MAX_MESSAGE_CHARS),
            status = status,
            error = optionalString("error", MAX_ERROR_CHARS),
            createdAt = createdAt,
            replyMetadata = embeddedJson("replyMetadata", MAX_REPLY_METADATA_CHARS)
        )
    }

    private fun JSONObject.toAssistant(): BackupAssistant {
        val id = string("id", MAX_ID_CHARS, allowEmpty = false)
        if (!id.matches(backupIdPattern)) throw damaged()
        val name = string("name", MAX_ASSISTANT_NAME_CHARS, allowEmpty = false)
        if (name.isBlank()) throw damaged()
        val providerId = string("providerId", MAX_ID_CHARS, allowEmpty = false)
        if (!providerId.matches(backupIdPattern)) throw damaged()
        val modelId = string("modelId", MAX_MODEL_ID_CHARS, allowEmpty = false)
        if (modelId.isBlank()) throw damaged()
        val background = when (string("background", 16, allowEmpty = false)) {
            AssistantBackground.DEFAULT.name -> AssistantBackground.DEFAULT
            AssistantBackground.ACCENT.name -> AssistantBackground.ACCENT
            AssistantBackground.SECONDARY.name -> AssistantBackground.SECONDARY
            AssistantBackground.TERTIARY.name -> AssistantBackground.TERTIARY
            else -> throw damaged()
        }
        return BackupAssistant(
            id = id,
            name = name,
            providerId = providerId,
            modelId = modelId,
            modelLabel = string("modelLabel", MAX_MODEL_LABEL_CHARS),
            avatar = string("avatar", MAX_AVATAR_CHARS),
            background = background,
            generationData = embeddedGeneration("generationData"),
            archived = optionalBoolean("archived") ?: false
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
        .put("archived", archived)
        .put("assistantModelOverride", assistantModelOverride)
        .apply {
            createdAt?.let { put("createdAt", it) }
            compaction?.let {
                put("compaction", JSONObject()
                    .put("throughPosition", it.throughPosition)
                    .put("fingerprint", it.fingerprint)
                    .put("summary", it.summary))
            }
            customProviderId?.let { put("customProviderId", it) }
            assistantId?.let { put("assistantId", it) }
            assistantOverrides?.let { put("assistantOverrides", it) }
        }

    private fun BackupMessage.toJson() = JSONObject()
        .put("id", id)
        .put("conversationId", conversationId)
        .put("position", position)
        .put("role", role.name)
        .put("text", text)
        .put("status", status.name)
        .put("variantOrdinal", variantOrdinal)
        .apply {
            error?.let { put("error", it) }
            createdAt?.let { put("createdAt", it) }
            replyMetadata?.let { put("replyMetadata", it) }
            bookmarkedAt?.let { put("bookmarkedAt", it) }
        }

    private fun BackupReplyAlternative.toJson() = JSONObject()
        .put("messageId", messageId)
        .put("ordinal", ordinal)
        .put("text", text)
        .put("status", status.name)
        .apply {
            error?.let { put("error", it) }
            createdAt?.let { put("createdAt", it) }
            replyMetadata?.let { put("replyMetadata", it) }
        }

    private fun BackupAssistant.toJson() = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("providerId", providerId)
        .put("modelId", modelId)
        .put("modelLabel", modelLabel)
        .put("avatar", avatar)
        .put("background", background.name)
        .put("archived", archived)
        .apply {
            generationData?.let { put("generationData", it) }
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
            snapshot.attachments.size > MAX_ATTACHMENTS ||
            snapshot.replyAlternatives.size > MAX_REPLY_ALTERNATIVES ||
            snapshot.assistants.size > MAX_ASSISTANTS
        ) {
            throw BackupException("Your chat history is too large for one backup file.")
        }
        if (!validSavedPrompts(snapshot.savedPrompts)) {
            throw BackupException("Some saved prompts exceed the backup limits.")
        }
        val assistantIds = HashSet<String>(snapshot.assistants.size)
        snapshot.assistants.forEach { assistant ->
            if (!assistant.id.matches(backupIdPattern) ||
                assistant.name.isBlank() ||
                assistant.name.length > MAX_ASSISTANT_NAME_CHARS ||
                !assistant.providerId.matches(backupIdPattern) ||
                assistant.modelId.isBlank() ||
                assistant.modelId.length > MAX_MODEL_ID_CHARS ||
                assistant.modelLabel.length > MAX_MODEL_LABEL_CHARS ||
                assistant.avatar.length > MAX_AVATAR_CHARS ||
                (assistant.generationData != null && !validGeneration(assistant.generationData)) ||
                !assistantIds.add(assistant.id)
            ) {
                throw BackupException("Some local assistant data can’t be backed up because it is outside ChatDeck’s limits.")
            }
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
                (conversation.assistantId != null &&
                    (!conversation.assistantId.matches(backupIdPattern) ||
                        conversation.assistantId !in assistantIds)) ||
                (conversation.assistantOverrides != null &&
                    !validGeneration(conversation.assistantOverrides)) ||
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
                (message.bookmarkedAt != null && message.bookmarkedAt !in 0..MAX_TIMESTAMP) ||
                message.variantOrdinal !in 0..MAX_REPLY_ORDINAL ||
                (message.role == Role.USER && message.variantOrdinal != 0) ||
                (message.replyMetadata != null &&
                    !validEmbeddedJson(message.replyMetadata, MAX_REPLY_METADATA_CHARS)) ||
                !messageIds.add(message.id) ||
                !positions.add("${message.conversationId}:${message.position}")
            ) {
                throw BackupException("Some local chat data can’t be backed up because it is outside ChatDeck’s limits.")
            }
            messagesById[message.id] = message
        }
        val alternativeKeys = HashSet<String>(snapshot.replyAlternatives.size)
        val highestOrdinal = HashMap<String, Int>()
        snapshot.replyAlternatives.forEach { alternative ->
            val message = messagesById[alternative.messageId]
            if (message == null ||
                message.role != Role.ASSISTANT ||
                alternative.ordinal !in 0..MAX_REPLY_ORDINAL ||
                alternative.text.length > MAX_MESSAGE_CHARS ||
                (alternative.error?.length ?: 0) > MAX_ERROR_CHARS ||
                (alternative.createdAt != null && alternative.createdAt !in 0..MAX_TIMESTAMP) ||
                (alternative.replyMetadata != null &&
                    !validEmbeddedJson(alternative.replyMetadata, MAX_REPLY_METADATA_CHARS)) ||
                !alternativeKeys.add("${alternative.messageId}:${alternative.ordinal}")
            ) {
                throw BackupException("Some local reply versions can’t be backed up because they are outside ChatDeck’s limits.")
            }
            highestOrdinal[alternative.messageId] =
                maxOf(highestOrdinal[alternative.messageId] ?: -1, alternative.ordinal)
        }
        messagesById.values.forEach { message ->
            if (message.role == Role.ASSISTANT && message.variantOrdinal > 0) {
                val highest = highestOrdinal[message.id] ?: throw BackupException(
                    "Some local reply versions can’t be backed up because they are outside ChatDeck’s limits."
                )
                if (message.variantOrdinal > highest + 1) {
                    throw BackupException("Some local reply versions can’t be backed up because they are outside ChatDeck’s limits.")
                }
            }
        }
        snapshot.attachments.forEach { attachment ->
            if (!isAttachmentId(attachment.id) ||
                attachment.name.isBlank() ||
                attachment.name.length > MAX_ATTACHMENT_NAME_CHARS ||
                attachment.mediaType.isBlank() ||
                attachment.mediaType.length > MAX_MEDIA_TYPE_CHARS ||
                attachment.size !in 1..MAX_ATTACHMENT_BYTES
            ) {
                throw BackupException("Some local attachments can’t be backed up because they are outside ChatDeck’s limits.")
            }
        }
        validateCompactions(snapshot.conversations, snapshot.messages, snapshot.attachments) {
            throw BackupException("Some local chat summaries can’t be backed up because they are outside ChatDeck’s limits.")
        }
        validateAttachmentReferences(snapshot.attachments, messagesById, allowSharing = true) {
            throw BackupException("Some local attachments can’t be backed up because they are outside ChatDeck’s limits.")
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

    private fun validateCompactions(
        conversations: List<BackupConversation>,
        messages: List<BackupMessage>,
        attachments: List<BackupAttachment>,
        invalid: () -> Nothing
    ) {
        val compacted = conversations.filter { it.compaction != null }
        if (compacted.isEmpty()) return
        val messagesByChat = messages.groupBy { it.conversationId }
        val attachmentsByMessage = attachments.groupBy { it.messageId }
        for (chat in compacted) {
            val compaction = requireNotNull(chat.compaction)
            if (compaction.conversationId != chat.id || compaction.throughPosition !in 0..MAX_POSITION ||
                compaction.summary.isBlank() || compaction.summary.length > MAX_COMPACTION_SUMMARY_CHARS
            ) invalid()
            val prefix = messagesByChat[chat.id].orEmpty()
                .filter { it.position <= compaction.throughPosition }
                .sortedBy { it.position }
                .map { it.toMessage(attachmentsByMessage[it.id].orEmpty()) }
            if (prefix.none { it.role == Role.USER } || !compaction.matches(prefix)) invalid()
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

    private fun JSONObject.optionalInt(name: String): Int? = when (val value = opt(name)) {
        null, JSONObject.NULL -> null
        is Int -> value
        is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else throw damaged()
        else -> throw damaged()
    }

    private fun JSONObject.boolean(name: String): Boolean = when (val value = opt(name)) {
        is Boolean -> value
        else -> throw damaged()
    }

    private fun JSONObject.optionalBoolean(name: String): Boolean? = when (val value = opt(name)) {
        null, JSONObject.NULL -> null
        is Boolean -> value
        else -> throw damaged()
    }

    private fun JSONObject.objectValue(name: String): JSONObject =
        opt(name) as? JSONObject ?: throw damaged()

    private fun JSONObject.arrayValue(name: String): JSONArray =
        opt(name) as? JSONArray ?: throw damaged()

    private fun JSONObject.optionalArray(name: String): JSONArray = when (val value = opt(name)) {
        null, JSONObject.NULL -> JSONArray()
        is JSONArray -> value
        else -> throw damaged()
    }

    private fun JSONArray.objectValue(index: Int): JSONObject =
        opt(index) as? JSONObject ?: throw damaged()

    private fun JSONObject.embeddedJson(name: String, maxChars: Int): String? {
        val value = optionalString(name, maxChars) ?: return null
        if (!validEmbeddedJson(value, maxChars)) throw damaged()
        return value
    }

    private fun JSONObject.embeddedGeneration(name: String): String? {
        val value = optionalString(name, MAX_GENERATION_DATA_CHARS) ?: return null
        if (!validGeneration(value)) throw damaged()
        return value
    }

    private fun validEmbeddedJson(value: String, maxChars: Int): Boolean =
        value.length <= maxChars && hasBoundedNesting(value) && runCatching { JSONObject(value) }.isSuccess

    private fun validGeneration(value: String): Boolean =
        value.length <= MAX_GENERATION_DATA_CHARS &&
            hasBoundedNesting(value) &&
            runCatching { GenerationPreferences.decode(value) }.isSuccess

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
