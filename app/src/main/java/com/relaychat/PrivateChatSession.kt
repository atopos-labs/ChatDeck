package com.relaychat

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.relaychat.data.AttachmentStore
import com.relaychat.data.ChatAttachment
import com.relaychat.data.ChatDatabase
import com.relaychat.data.ChatModel
import com.relaychat.data.GenerationPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

internal class PrivateChatSession(context: Context, initialModel: ChatModel?) {
    val id = UUID.randomUUID().toString()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val database = Room.inMemoryDatabaseBuilder(context.applicationContext, ChatDatabase::class.java)
        .addCallback(object : RoomDatabase.Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                db.execSQL("PRAGMA temp_store = MEMORY")
            }
        })
        .build()
    private val attachmentDirectory = File(context.cacheDir, "private-attachments/$id")
    val cameraDirectory = File(context.cacheDir, "camera/private/$id")
    val attachmentStore = AttachmentStore(context.applicationContext, attachmentDirectory)

    private val dao = database.chatDao()
    val transcript = combine(dao.observeMessages(id), dao.observeReplyAlternatives(id)) { messages, alternatives ->
        Transcript(id, messages, alternatives.associate { it.messageId to it.total })
    }.stateIn(scope, SharingStarted.Lazily, Transcript(id, emptyList()))

    var draft by mutableStateOf("")
    var draftAttachments by mutableStateOf(emptyList<ChatAttachment>())
    var modelChoice by mutableStateOf(initialModel)
    var assistantId by mutableStateOf<String?>(null)
    var modelOverride by mutableStateOf(false)
    var overrides by mutableStateOf(GenerationPreferences())

    fun discard() {
        draft = ""
        draftAttachments = emptyList()
        scope.cancel()
        cleanup.launch {
            scope.coroutineContext.job.join()
            try {
                database.close()
            } finally {
                attachmentDirectory.deleteRecursively()
                cameraDirectory.deleteRecursively()
            }
        }
    }

    companion object {
        private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private var cleanedAtStartup = false

        @Synchronized
        fun removeAbandonedFiles(context: Context) {
            if (cleanedAtStartup) return
            File(context.cacheDir, "private-attachments").deleteRecursively()
            File(context.cacheDir, "camera/private").deleteRecursively()
            cleanedAtStartup = true
        }
    }
}
