package com.relaychat.data

import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class ChatArchiveTest {
    @Test
    fun bulkArchiveAndRestorePreserveChatMetadataAndMessagesAcrossBatches() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val dao = db.chatDao()
            val pinned = Conversation("0", "Pinned", Provider.OPENAI, "model", "Model", 123, pinned = true)
            val ids = (0..1000).mapTo(mutableSetOf()) { it.toString() }
            val message = Message("message", pinned.id, 0, Role.USER, "Keep me")
            val outside = pinned.copy(id = "outside")
            db.withTransaction {
                ids.forEach { dao.insert(pinned.copy(id = it)) }
                dao.insert(outside)
                dao.insert(listOf(message))
            }
            assertEquals(ids.size, db.setArchived(ids + "missing", true))
            assertEquals(0, db.setArchived(ids, true))
            assertEquals(pinned.copy(archived = true), dao.conversation(pinned.id))
            assertEquals(outside, dao.conversation(outside.id))
            assertEquals(ids.size, db.setArchived(ids, false))
            assertEquals(pinned, dao.conversation(pinned.id))
            assertEquals(listOf(message), dao.messages(pinned.id))
        } finally {
            db.close()
        }
    }
}
