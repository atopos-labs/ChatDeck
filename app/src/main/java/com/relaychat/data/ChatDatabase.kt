package com.relaychat.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.RawQuery
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

@Entity
data class Conversation(
    @PrimaryKey val id: String,
    val title: String,
    val provider: Provider,
    val modelId: String,
    val modelLabel: String,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "0") val pinned: Boolean = false,
    val createdAt: Long? = null,
    val customProviderId: String? = null
)

val Conversation.model: ChatModel?
    get() = if (provider.baseUrl == null) null else ChatModel(provider, modelId, modelLabel)

@Entity(
    foreignKeys = [ForeignKey(
        entity = Conversation::class,
        parentColumns = ["id"],
        childColumns = ["conversationId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["conversationId", "position"], unique = true)]
)
data class Message(
    @PrimaryKey val id: String,
    val conversationId: String,
    val position: Int,
    val role: Role,
    val text: String,
    val status: MessageStatus = MessageStatus.COMPLETE,
    val error: String? = null,
    @ColumnInfo(defaultValue = "'[]'") val attachmentData: String = "[]",
    val createdAt: Long? = null
)

@Fts4(tokenizer = "unicode61")
@Entity(tableName = "MessageSearchIndex")
data class MessageSearchIndex(val text: String)

data class MessageSearchHit(
    val messageId: String,
    val conversationId: String,
    val title: String,
    val role: Role,
    val snippet: String,
    val clippedBefore: Boolean,
    val clippedAfter: Boolean
)

@Dao
interface ChatDao {
    @Query("SELECT * FROM Conversation ORDER BY pinned DESC, updatedAt DESC, id")
    fun observeConversations(): Flow<List<Conversation>>

    @Query("SELECT * FROM Message WHERE conversationId = :chatId ORDER BY position")
    fun observeMessages(chatId: String): Flow<List<Message>>

    @RawQuery(observedEntities = [Message::class, Conversation::class, MessageSearchIndex::class])
    fun observeIndexedMessageSearch(query: SupportSQLiteQuery): Flow<List<MessageSearchHit>>

    @Query("SELECT * FROM Message WHERE conversationId = :chatId ORDER BY position")
    suspend fun messages(chatId: String): List<Message>

    @Query("SELECT * FROM Conversation ORDER BY updatedAt DESC, id")
    suspend fun allConversations(): List<Conversation>

    @Query("SELECT * FROM Message ORDER BY conversationId, position")
    suspend fun allMessages(): List<Message>

    @Query("SELECT * FROM Conversation WHERE id = :id")
    suspend fun conversation(id: String): Conversation?

    @Insert
    suspend fun insert(conversation: Conversation)

    @Insert
    suspend fun insert(messages: List<Message>)

    @Update
    suspend fun update(message: Message)

    @Query("DELETE FROM Message WHERE conversationId = :chatId AND id = :messageId")
    suspend fun deleteMessage(chatId: String, messageId: String): Int

    @Query("DELETE FROM Message WHERE conversationId = :chatId AND position > :position")
    suspend fun deleteMessagesAfter(chatId: String, position: Int)

    @Update
    suspend fun update(conversation: Conversation)

    @Query("UPDATE Conversation SET title = :title WHERE id = :id")
    suspend fun rename(id: String, title: String)

    @Query("UPDATE Conversation SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean)

    @Query("UPDATE Conversation SET updatedAt = :now WHERE id = :id")
    suspend fun touch(id: String, now: Long)

    @Query("DELETE FROM Conversation WHERE id IN (:ids)")
    suspend fun deleteConversations(ids: List<String>)

    @Query("UPDATE Message SET status = 'STOPPED' WHERE status = 'STREAMING'")
    suspend fun recoverInterruptedReplies()
}

@Database(entities = [Conversation::class, Message::class, MessageSearchIndex::class], version = 6, exportSchema = false)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao

    companion object {
        @Volatile private var instance: ChatDatabase? = null
        private val migration1To2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Conversation ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
            }
        }
        private val migration2To3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Message ADD COLUMN attachmentData TEXT NOT NULL DEFAULT '[]'")
            }
        }
        private val migration3To4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Conversation ADD COLUMN createdAt INTEGER")
                db.execSQL("ALTER TABLE Message ADD COLUMN createdAt INTEGER")
            }
        }
        private val migration4To5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Conversation ADD COLUMN customProviderId TEXT")
            }
        }

        private val migration5To6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS `MessageSearchIndex` USING FTS4(`text` TEXT NOT NULL, tokenize=unicode61)")
                installMessageSearchIndex(db)
            }
        }

        fun get(context: Context): ChatDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                ChatDatabase::class.java,
                "relay-chat.db"
            ).addMigrations(migration1To2, migration2To3, migration3To4, migration4To5, migration5To6)
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) { installMessageSearchIndex(db) }
                }).build().also { instance = it }
        }
    }
}
