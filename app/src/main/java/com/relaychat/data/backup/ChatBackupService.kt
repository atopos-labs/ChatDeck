package com.relaychat.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.relaychat.data.ChatDatabase
import com.relaychat.data.Conversation
import com.relaychat.data.Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class BackupExport(val conversations: Int, val messages: Int)

data class RestoreResult(
    val conversationsAdded: Int,
    val conversationsUnchanged: Int,
    val conversationsConflicted: Int,
    val messagesAdded: Int,
    val messagesSkippedInExistingChats: Int,
    val messagesSkippedByIdConflict: Int
) {
    val messagesSkipped: Int
        get() = messagesSkippedInExistingChats + messagesSkippedByIdConflict
}

/**
 * Exports and restores logical chat data through Android’s Storage Access Framework.
 *
 * Backups never contain API keys, provider profiles, preferences, or any other app-private files.
 * Export reads one consistent Room transaction. Restore validates the entire document and then
 * merges it in a single Room transaction, so a failure leaves the database untouched.
 */
class ChatBackupService(context: Context) {
    private val applicationContext = context.applicationContext
    private val database = ChatDatabase.get(applicationContext)
    private val dao = database.chatDao()

    suspend fun export(uri: Uri): BackupExport = withContext(Dispatchers.IO) {
        try {
            val snapshot = database.withTransaction {
                val conversations = dao.allConversations().map { it.toBackup() }
                val messages = dao.allMessages().map { it.toBackup() }
                BackupSnapshot(conversations, messages)
            }
            val json = BackupJson.encode(snapshot, System.currentTimeMillis())
            val output = applicationContext.contentResolver.openOutputStream(uri, "wt")
                ?: throw BackupException("ChatDeck couldn’t open that location for writing.")
            output.use { stream -> BackupArchive.write(stream, json) }
            BackupExport(snapshot.conversations.size, snapshot.messages.size)
        } catch (failure: BackupException) {
            throw failure
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw BackupException("ChatDeck couldn’t create this backup. Nothing was changed on this device.")
        }
    }

    suspend fun restore(uri: Uri): RestoreResult = withContext(Dispatchers.IO) {
        try {
            val json = applicationContext.contentResolver.openInputStream(uri)?.use { stream ->
                BackupArchive.read(stream)
            } ?: throw BackupException("ChatDeck couldn’t open that file.")
            val snapshot = BackupJson.decode(json)
            database.withTransaction {
                val plan = planMerge(snapshot, dao.allConversations(), dao.allMessages())
                plan.conversations.forEach { dao.insert(it) }
                plan.messages.chunked(MAX_INSERT_BATCH).forEach { dao.insert(it) }
                RestoreResult(
                    conversationsAdded = plan.conversations.size,
                    conversationsUnchanged = plan.conversationsUnchanged,
                    conversationsConflicted = plan.conversationsConflicted,
                    messagesAdded = plan.messages.size,
                    messagesSkippedInExistingChats = plan.messagesSkippedInExistingChats,
                    messagesSkippedByIdConflict = plan.messagesSkippedByIdConflict
                )
            }
        } catch (failure: BackupException) {
            throw failure
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw BackupException("ChatDeck couldn’t restore this backup. Nothing was changed on this device.")
        }
    }

    private fun Conversation.toBackup() = BackupConversation(
        id = id,
        title = title,
        provider = provider,
        modelId = modelId,
        modelLabel = modelLabel,
        updatedAt = updatedAt,
        pinned = pinned
    )

    private fun Message.toBackup() = BackupMessage(
        id = id,
        conversationId = conversationId,
        position = position,
        role = role,
        text = text,
        status = status.normalized(),
        error = error
    )

    private companion object {
        const val MAX_INSERT_BATCH = 500
    }
}
