package com.relaychat.data.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.withTransaction
import com.relaychat.data.AssistantProfile
import com.relaychat.data.AttachmentStore
import com.relaychat.data.ChatFolderMergeResult
import com.relaychat.data.ProjectSummary
import com.relaychat.data.projectSummary
import com.relaychat.data.ChatFolders
import com.relaychat.data.ChatCompaction
import com.relaychat.data.ChatDatabase
import com.relaychat.data.Conversation
import com.relaychat.data.Message
import com.relaychat.data.ReplyAlternative
import com.relaychat.data.compactionFingerprint
import com.relaychat.data.decodeAttachments
import com.relaychat.data.mergeFolderState
import com.relaychat.data.retainAssignmentsFor
import com.relaychat.data.validCompaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID

data class BackupExport(
    val conversations: Int,
    val messages: Int,
    val attachments: Int = 0,
    val folders: Int = 0,
    val projects: ProjectSummary,
    val assistants: Int = 0,
    val replyAlternatives: Int = 0,
    val savedPrompts: Int = 0
)

internal class PreparedBackup(val file: File, val result: BackupExport) : Closeable {
    override fun close() { file.delete() }
}

internal class BackupExportStaging {
    private val initializedDirectories = mutableSetOf<File>()

    @Synchronized
    fun create(cacheDirectory: File): File {
        val directory = File(cacheDirectory, "backup-export")
        // The first export in this process can only find archives left by a previous process.
        if (directory !in initializedDirectories && !directory.deleteRecursively()) {
            throw IOException("Could not clear old backup archives.")
        }
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("Could not prepare backup storage.")
        }
        initializedDirectories += directory
        return File.createTempFile("pending-backup-", ".zip", directory)
    }
}

data class RestoreResult(
    val conversationsAdded: Int,
    val conversationsUnchanged: Int,
    val conversationsConflicted: Int,
    val messagesAdded: Int,
    val messagesSkippedInExistingChats: Int,
    val messagesSkippedByIdConflict: Int,
    val attachmentsAdded: Int = 0,
    val attachmentsReused: Int = 0,
    val foldersAdded: Int = 0,
    val projectConflicts: Int = 0,
    val folderAssignmentsAdded: Int = 0,
    val assistantsAdded: Int = 0,
    val assistantsSkipped: Int = 0,
    val replyAlternativesAdded: Int = 0,
    val replyAlternativesSkipped: Int = 0,
    val savedPromptsAdded: Int = 0,
    val savedPromptsUnchanged: Int = 0,
    val savedPromptsConflicted: Int = 0
) {
    val messagesSkipped: Int
        get() = messagesSkippedInExistingChats + messagesSkippedByIdConflict
}

internal data class RestorePreview(
    val newChats: Int,
    val unchangedChats: Int,
    val conflictingChats: Int,
    val newMessages: Int,
    val attachments: Int,
    val newAssistants: Int,
    val newFolders: Int,
    val projectConflicts: Int,
    val projects: ProjectSummary,
    val newFolderAssignments: Int,
    val newSavedPrompts: Int,
    val unchangedSavedPrompts: Int,
    val conflictingSavedPrompts: Int
)

internal class PreparedRestore(
    val snapshot: BackupSnapshot,
    val attachments: Map<String, File>,
    val preview: RestorePreview,
    val staging: File
) {
    fun close() { staging.deleteRecursively() }
}

internal class RestorePreviewChanged(val preview: RestorePreview) : Exception()

/**
 * Exports and restores logical chat data through Android’s Storage Access Framework.
 *
 * Backups never contain API keys, provider profiles, request headers, preferences, or any other
 * app-private files. Attachment bytes and descriptors are included, but custom-provider
 * credentials are not. Export reads one consistent Room transaction. Restore validates the entire
 * document, stages attachment bytes in app-private storage, and then merges it in a single Room
 * transaction, so a failure leaves the database untouched.
 */
class ChatBackupService(context: Context) {
    private val applicationContext = context.applicationContext
    private val database = ChatDatabase.get(applicationContext)
    private val dao = database.chatDao()
    private val attachmentStore = AttachmentStore(applicationContext)
    private val folders = ChatFolders(applicationContext)

    suspend fun export(uri: Uri): BackupExport = prepareExport().use { saveExport(it, uri) }

    internal suspend fun prepareExport(): PreparedBackup {
        var staging: File? = null
        try {
            return withContext(Dispatchers.IO) {
                val snapshot = database.withTransaction {
                    val conversations = dao.allConversations()
                    val messages = dao.allMessages()
                    val backupMessages = messages.map { it.toBackup() }
                    val attachments = ArrayList<BackupAttachment>()
                    messages.forEach { message ->
                        decodeAttachments(message.attachmentData).forEach { attachment ->
                            attachments += BackupAttachment(
                                id = attachment.id,
                                messageId = message.id,
                                conversationId = message.conversationId,
                                name = attachment.name,
                                mediaType = attachment.mediaType,
                                size = attachment.size
                            )
                        }
                    }
                    val compactions = dao.allCompactions().associateBy { it.conversationId }
                    val messagesByChat = messages.groupBy { it.conversationId }
                    val attachmentsByMessage = attachments.groupBy { it.messageId }
                    BackupSnapshot(
                        conversations = conversations.map { chat ->
                            val active = messagesByChat[chat.id].orEmpty().validCompaction(compactions[chat.id])
                            // Align the fingerprint with normalized statuses and encoded attachments in this archive.
                            val compaction = active?.let {
                                val prefix = messagesByChat[chat.id].orEmpty()
                                    .takeWhile { message -> message.position <= it.throughPosition }
                                    .map { message -> message.toBackup().toMessage(attachmentsByMessage[message.id].orEmpty()) }
                                it.copy(fingerprint = prefix.compactionFingerprint())
                            }
                            chat.toBackup(compaction)
                        },
                        messages = backupMessages,
                        attachments = attachments,
                        folders = folders.load().retainAssignmentsFor(conversations.mapTo(HashSet()) { it.id }),
                        replyAlternatives = dao.allReplyAlternatives().map { it.toBackup() },
                        savedPrompts = dao.allSavedPrompts(),
                        assistants = dao.allAssistants().map { it.toBackup() }
                    )
                }
                val json = BackupJson.encode(snapshot, System.currentTimeMillis())
                val attachmentFiles = snapshot.attachments.distinctBy { it.id }.map { attachment ->
                    BackupArchiveFile(attachment.id, attachmentStore.file(attachment.id), attachment.size)
                }
                val file = exportStaging.create(applicationContext.cacheDir).also { staging = it }
                file.outputStream().use { BackupArchive.write(it, json, attachmentFiles) }
                PreparedBackup(
                    file,
                    BackupExport(
                        conversations = snapshot.conversations.size,
                        messages = snapshot.messages.size,
                        attachments = attachmentFiles.size,
                        folders = snapshot.folders.folders.size,
                        projects = snapshot.folders.projectSummary(),
                        savedPrompts = snapshot.savedPrompts.size,
                        assistants = snapshot.assistants.size,
                        replyAlternatives = snapshot.replyAlternatives.size
                    )
                )
            }
        } catch (failure: Exception) {
            withContext(NonCancellable + Dispatchers.IO) { staging?.delete() }
            when (failure) {
                is CancellationException, is BackupException -> throw failure
                else -> throw BackupException("ChatDeck couldn’t create this backup. Nothing was changed on this device.", failure)
            }
        }
    }

    internal suspend fun saveExport(backup: PreparedBackup, uri: Uri): BackupExport = withContext(Dispatchers.IO) {
        val newFile = if (uri.scheme == "file") uri.path?.let(::File)?.takeUnless { it.exists() } else null
        try {
            val output = applicationContext.contentResolver.openOutputStream(uri, "wt")
                ?: throw BackupException("ChatDeck couldn’t open that location for writing.")
            output.use { destination ->
                backup.file.inputStream().use { source ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        ensureActive()
                        val size = source.read(buffer)
                        if (size < 0) break
                        destination.write(buffer, 0, size)
                    }
                }
            }
            backup.result
        } catch (failure: Exception) {
            val removed = when (uri.scheme) {
                "file" -> newFile?.let { !it.exists() || it.delete() } == true
                else -> discardExportDestination(uri)
            }
            if (failure is CancellationException) throw failure
            val message = if (removed) "ChatDeck couldn’t save this backup."
            else "ChatDeck couldn’t save this backup. The destination may contain an incomplete file."
            throw BackupException(message, failure)
        }
    }

    // The picker grants access to a new document. Some providers do not allow deleting it.
    internal fun discardExportDestination(uri: Uri): Boolean = runCatching {
        DocumentsContract.deleteDocument(applicationContext.contentResolver, uri)
    }.getOrDefault(false)

    internal suspend fun prepareRestore(uri: Uri): PreparedRestore {
        var directory: File? = null
        try {
            return withContext(Dispatchers.IO) {
                val staging = createStagingDirectory().also { directory = it }
                val contents = applicationContext.contentResolver.openInputStream(uri)?.use { stream ->
                    BackupArchive.read(stream, staging)
                } ?: throw BackupException("ChatDeck couldn’t open that file.")
                val snapshot = BackupJson.decode(contents.json)
                validateStagedAttachments(snapshot, contents.attachments)
                val incomingFolders = snapshot.foldersWithLiveAssignments()
                val preview = database.withTransaction {
                    val conversations = dao.allConversations()
                    val plan = mergePlan(snapshot, conversations)
                    val chatIds = conversations.mapTo(HashSet()) { it.id }
                    val folderPlan = mergeFolderState(folders.load().retainAssignmentsFor(chatIds), incomingFolders)
                    plan.preview(attachmentsFor(snapshot, plan).size, folderPlan, incomingFolders.projectSummary())
                }
                PreparedRestore(snapshot, contents.attachments, preview, staging)
            }
        } catch (failure: Exception) {
            withContext(NonCancellable + Dispatchers.IO) { runCatching { directory?.deleteRecursively() } }
            when (failure) {
                is BackupException, is CancellationException -> throw failure
                else -> throw BackupException("ChatDeck couldn’t review this backup. Choose the file again.")
            }
        }
    }

    internal suspend fun restore(prepared: PreparedRestore, approved: RestorePreview): RestoreResult = withContext(Dispatchers.IO) {
        val snapshot = prepared.snapshot
        var createdAttachments = emptyList<File>()
        var chatsCommitted = false
        try {
            validateStagedAttachments(snapshot, prepared.attachments)
            // Keep file ownership and the database commit together when cancellation races restore.
            withContext(NonCancellable) {
                val incomingFolders = snapshot.foldersWithLiveAssignments()
                val staleAssignments = mutableMapOf<String, String>()
                val result = database.withTransaction {
                    val conversations = dao.allConversations()
                    val plan = mergePlan(snapshot, conversations)
                    val chatIds = conversations.mapTo(HashSet()) { it.id }
                    val localFolders = folders.load()
                    val folderPlan = mergeFolderState(localFolders.retainAssignmentsFor(chatIds), incomingFolders)
                    plan.conversations.forEach { chat ->
                        localFolders.assignments[chat.id]?.let { staleAssignments[chat.id] = it }
                    }
                    val attachmentsToImport = attachmentsFor(snapshot, plan)
                    val current = plan.preview(attachmentsToImport.size, folderPlan, incomingFolders.projectSummary())
                    if (current != approved) throw RestorePreviewChanged(current)
                    createdAttachments = BackupAttachmentFiles.import(
                        attachments = attachmentsToImport,
                        staged = prepared.attachments,
                        destinationFor = attachmentStore::file
                    )
                    plan.savedPrompts.chunked(MAX_INSERT_BATCH).forEach { dao.insertSavedPrompts(it) }
                    dao.insertAssistants(plan.assistants)
                    plan.conversations.forEach { dao.insert(it) }
                    plan.messages.chunked(MAX_INSERT_BATCH).forEach { dao.insert(it) }
                    plan.replyAlternatives.chunked(MAX_INSERT_BATCH).forEach { dao.insertReplyAlternatives(it) }
                    plan.compactions.forEach { dao.saveCompaction(it) }
                    RestoreResult(
                        conversationsAdded = plan.conversations.size,
                        conversationsUnchanged = plan.conversationsUnchanged,
                        conversationsConflicted = plan.conversationsConflicted,
                        messagesAdded = plan.messages.size,
                        messagesSkippedInExistingChats = plan.messagesSkippedInExistingChats,
                        messagesSkippedByIdConflict = plan.messagesSkippedByIdConflict,
                        attachmentsAdded = createdAttachments.size,
                        attachmentsReused = attachmentsToImport.size - createdAttachments.size,
                        assistantsAdded = plan.assistants.size,
                        savedPromptsAdded = plan.savedPrompts.size,
                        savedPromptsUnchanged = plan.savedPromptsUnchanged,
                        savedPromptsConflicted = plan.savedPromptsConflicted,
                        assistantsSkipped = plan.assistantsSkipped,
                        replyAlternativesAdded = plan.replyAlternatives.size,
                        replyAlternativesSkipped = plan.replyAlternativesSkipped
                    )
                }.also {
                    createdAttachments = emptyList()
                    chatsCommitted = true
                }
                database.withTransaction {
                    val liveChatIds = dao.allConversationIds().toSet()
                    lateinit var mergedFolders: ChatFolderMergeResult
                    folders.update { latest ->
                        // Ignore any dangling assignment that already existed before we restored its chat.
                        val staleChatIds = staleAssignments.filter { (chatId, folderId) ->
                            latest.assignments[chatId] == folderId
                        }.keys
                        mergedFolders = mergeFolderState(
                            latest.retainAssignmentsFor(liveChatIds - staleChatIds),
                            incomingFolders.retainAssignmentsFor(liveChatIds)
                        )
                        mergedFolders.state
                    }
                    result.copy(
                        foldersAdded = mergedFolders.foldersAdded,
                        projectConflicts = mergedFolders.projectConflicts,
                        folderAssignmentsAdded = mergedFolders.assignmentsAdded
                    )
                }
            }
        } catch (failure: RestorePreviewChanged) {
            throw failure
        } catch (failure: BackupException) {
            createdAttachments.forEach { it.delete() }
            throw failure
        } catch (cancelled: CancellationException) {
            createdAttachments.forEach { it.delete() }
            throw cancelled
        } catch (_: Exception) {
            createdAttachments.forEach { it.delete() }
            val message = if (chatsCommitted) "Chats were restored. ChatDeck couldn’t finish updating folders."
            else "ChatDeck couldn’t restore this backup. The device copy was kept."
            throw BackupException(message)
        }
    }

    private fun BackupSnapshot.foldersWithLiveAssignments() =
        folders.retainAssignmentsFor(conversations.mapTo(HashSet()) { it.id })

    private suspend fun mergePlan(snapshot: BackupSnapshot, conversations: List<Conversation>) =
        planMerge(
            snapshot,
            conversations,
            dao.allMessages(),
            dao.allAssistants(),
            if (snapshot.formatVersion >= 3) dao.allReplyAlternatives() else emptyList(),
            if (snapshot.formatVersion >= 7) dao.allCompactions() else emptyList(),
            if (snapshot.savedPrompts.isNotEmpty()) dao.allSavedPrompts() else emptyList()
        )

    private fun attachmentsFor(snapshot: BackupSnapshot, plan: BackupMergePlan): List<BackupAttachment> {
        return plan.attachmentsForRestore(snapshot) { attachmentStore.file(it).exists() }
    }

    private fun BackupMergePlan.preview(attachments: Int, folders: ChatFolderMergeResult, projects: ProjectSummary) = RestorePreview(
        projects = projects,
        newChats = conversations.size,
        unchangedChats = conversationsUnchanged,
        conflictingChats = conversationsConflicted,
        newMessages = messages.size,
        attachments = attachments,
        newAssistants = assistants.size,
        newFolders = folders.foldersAdded,
        projectConflicts = folders.projectConflicts,
        newFolderAssignments = folders.assignmentsAdded,
        newSavedPrompts = savedPrompts.size,
        unchangedSavedPrompts = savedPromptsUnchanged,
        conflictingSavedPrompts = savedPromptsConflicted
    )

    private fun validateStagedAttachments(snapshot: BackupSnapshot, staged: Map<String, File>) {
        val filesById = snapshot.attachments.associateBy { it.id }
        if (filesById.keys != staged.keys) throw invalidAttachment()
        filesById.forEach { (id, attachment) ->
            if (staged[id]?.length() != attachment.size) throw invalidAttachment()
        }
    }

    private fun createStagingDirectory(): File {
        val root = File(applicationContext.cacheDir, "backup-staging")
        if (!root.isDirectory && !root.mkdirs()) {
            throw BackupException("ChatDeck couldn’t prepare storage for this restore.")
        }
        val directory = File(root, UUID.randomUUID().toString())
        if (!directory.mkdirs()) {
            throw BackupException("ChatDeck couldn’t prepare storage for this restore.")
        }
        return directory
    }

    private fun invalidAttachment() =
        BackupException("This file isn’t a valid ChatDeck backup. Choose a backup created by ChatDeck.")

    private fun Conversation.toBackup(compaction: ChatCompaction?) = BackupConversation(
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
        archived = archived,
        compaction = compaction
    )

    private fun Message.toBackup() = BackupMessage(
        id = id,
        conversationId = conversationId,
        position = position,
        role = role,
        text = text,
        status = status.normalized(),
        error = error,
        createdAt = createdAt,
        variantOrdinal = variantOrdinal,
        replyMetadata = replyMetadata,
        bookmarkedAt = bookmarkedAt
    )

    private fun ReplyAlternative.toBackup() = BackupReplyAlternative(
        messageId = messageId,
        ordinal = ordinal,
        text = text,
        status = status.normalized(),
        error = error,
        createdAt = createdAt,
        replyMetadata = replyMetadata
    )

    private fun AssistantProfile.toBackup() = BackupAssistant(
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

    private companion object {
        val exportStaging = BackupExportStaging()
        const val MAX_INSERT_BATCH = 500
    }
}
