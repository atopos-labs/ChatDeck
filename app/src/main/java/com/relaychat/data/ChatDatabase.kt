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
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.room.Update
import androidx.room.Upsert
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
    val customProviderId: String? = null,
    val assistantId: String? = null,
    val assistantOverrides: String? = null,
    @ColumnInfo(defaultValue = "0") val assistantModelOverride: Boolean = false,
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false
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
    indices = [Index(value = ["conversationId", "position"], unique = true), Index("bookmarkedAt")]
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
    val createdAt: Long? = null,
    @ColumnInfo(defaultValue = "0") val variantOrdinal: Int = 0,
    val replyMetadata: String? = null,
    val bookmarkedAt: Long? = null
)

data class BookmarkedMessage(
    val messageId: String,
    val conversationId: String,
    val title: String,
    val text: String,
    val bodyMatches: Boolean,
    val bodyBytes: Int,
    val attachmentData: String = ""
)

@Entity
data class SavedPrompt(@PrimaryKey val id: String, val title: String, val text: String)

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

internal const val BOOKMARK_SEARCH_SQL = """
    SELECT Message.id AS messageId, Message.conversationId, Conversation.title, substr(Message.text, 1, 1600) AS text,
           Message.attachmentData,
           CASE WHEN :term <> '' THEN instr(lower(Message.text), lower(:term)) > 0 ELSE 0 END AS bodyMatches,
           CASE WHEN :term = '' THEN 0
                WHEN length(CAST(Message.text AS BLOB)) != length(Message.text)
                  OR length(CAST(:term AS BLOB)) != length(:term)
                THEN length(CAST(Message.text AS BLOB)) ELSE 0 END AS bodyBytes
    FROM Message JOIN Conversation ON Message.conversationId = Conversation.id
    WHERE Message.bookmarkedAt IS NOT NULL
      AND (:term = '' OR bodyMatches OR bodyBytes > 0 OR instr(lower(Conversation.title), lower(:term)) > 0
                     OR length(CAST(Conversation.title AS BLOB)) != length(Conversation.title)
                     OR length(CAST(:term AS BLOB)) != length(:term))
    ORDER BY Message.bookmarkedAt DESC, Message.id
"""

@Dao
interface ChatDao {
    @Query("SELECT * FROM ImageCreation ORDER BY createdAt DESC, id")
    fun observeImageCreations(): Flow<List<ImageCreation>>

    @Insert
    suspend fun insertImageCreation(image: ImageCreation)

    @Query("DELETE FROM ImageCreation WHERE id IN (:ids)")
    suspend fun deleteImageCreations(ids: List<String>)

    @Query("SELECT * FROM ScheduledPrompt ORDER BY enabled DESC, nextAt IS NULL, nextAt, title COLLATE NOCASE, id")
    fun observeScheduledPrompts(): Flow<List<ScheduledPrompt>>

    @Query("SELECT * FROM ScheduledPrompt WHERE enabled OR queuedRun IS NOT NULL")
    suspend fun activeScheduledPrompts(): List<ScheduledPrompt>

    @Query("SELECT * FROM ScheduledPrompt WHERE id = :id")
    suspend fun scheduledPrompt(id: String): ScheduledPrompt?

    @Upsert
    suspend fun saveScheduledPrompt(prompt: ScheduledPrompt)

    @Query("""
        UPDATE ScheduledPrompt SET enabled = 0, runningToken = NULL, queuedRun = NULL
        WHERE enabled OR runningToken IS NOT NULL OR queuedRun IS NOT NULL
    """)
    suspend fun pauseRestoredSchedules()

    @Query("DELETE FROM ScheduledPrompt WHERE id = :id AND runningToken IS NULL")
    suspend fun deleteScheduledPrompt(id: String): Int

    @Query("SELECT * FROM Conversation ORDER BY pinned DESC, updatedAt DESC, id")
    fun observeConversations(): Flow<List<Conversation>>

    @Query("""
        SELECT EXISTS (
            SELECT 1 FROM Message JOIN Conversation ON Conversation.id = Message.conversationId
            WHERE Message.role = 'ASSISTANT' AND Message.status = 'COMPLETE' AND trim(Message.text) != ''
                AND Conversation.provider != 'DEMO'
        )
    """)
    suspend fun hasCompletedSavedReply(): Boolean

    @Query("SELECT * FROM Message WHERE conversationId = :chatId ORDER BY position")
    fun observeMessages(chatId: String): Flow<List<Message>>

    @Query("SELECT * FROM ChatCompaction WHERE conversationId = :chatId")
    fun observeCompaction(chatId: String): Flow<ChatCompaction?>

    @Query("SELECT * FROM ChatCompaction WHERE conversationId = :chatId")
    suspend fun compaction(chatId: String): ChatCompaction?

    @Query("SELECT * FROM ChatCompaction")
    suspend fun allCompactions(): List<ChatCompaction>

    @Upsert
    suspend fun saveCompaction(compaction: ChatCompaction)

    @Query("DELETE FROM ChatCompaction WHERE conversationId = :chatId")
    suspend fun clearCompaction(chatId: String)

    @Query(BOOKMARK_SEARCH_SQL)
    fun observeBookmarkCandidates(term: String): Flow<List<BookmarkedMessage>>

    @Query("SELECT substr(CAST(text AS BLOB), :start, :size) FROM Message WHERE id = :messageId")
    suspend fun bookmarkSearchChunk(messageId: String, start: Int, size: Int): ByteArray?

    @Query("UPDATE Message SET bookmarkedAt = :bookmarkedAt WHERE conversationId = :chatId AND id = :messageId AND status != 'STREAMING'")
    suspend fun setBookmark(chatId: String, messageId: String, bookmarkedAt: Long?)

    @Query("SELECT * FROM SavedPrompt ORDER BY title COLLATE NOCASE, id")
    fun observeSavedPrompts(): Flow<List<SavedPrompt>>

    @Upsert
    suspend fun savePrompt(prompt: SavedPrompt)

    @Query("SELECT * FROM SavedPrompt ORDER BY id")
    suspend fun allSavedPrompts(): List<SavedPrompt>

    @Insert
    suspend fun insertSavedPrompts(prompts: List<SavedPrompt>)

    @Query("DELETE FROM SavedPrompt WHERE id = :id")
    suspend fun deletePrompt(id: String)

    @Query("SELECT ReplyAlternative.messageId, COUNT(*) AS total FROM ReplyAlternative JOIN Message ON ReplyAlternative.messageId = Message.id WHERE Message.conversationId = :chatId GROUP BY ReplyAlternative.messageId")
    fun observeReplyAlternatives(chatId: String): Flow<List<ReplyAlternativeCount>>

    @Query("SELECT * FROM Message WHERE conversationId = :chatId AND id = :messageId")
    suspend fun message(chatId: String, messageId: String): Message?

    @Query("SELECT * FROM ReplyAlternative WHERE messageId = :messageId AND ordinal = :ordinal")
    suspend fun replyAlternative(messageId: String, ordinal: Int): ReplyAlternative?

    @Query("SELECT COALESCE(MAX(ordinal), -1) FROM ReplyAlternative WHERE messageId = :messageId")
    suspend fun lastReplyOrdinal(messageId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveAlternative(reply: ReplyAlternative)

    @Query("INSERT OR IGNORE INTO ReplyAlternative(messageId, ordinal, text, status, error, createdAt, replyMetadata) SELECT id, variantOrdinal, text, status, error, createdAt, replyMetadata FROM Message WHERE variantOrdinal > 0 AND role = 'ASSISTANT'")
    suspend fun recoverReplyAlternatives()

    @RawQuery(observedEntities = [Message::class, Conversation::class, MessageSearchIndex::class])
    fun observeIndexedMessageSearch(query: SupportSQLiteQuery): Flow<List<MessageSearchHit>>

    @Query("SELECT * FROM AssistantProfile ORDER BY archived, name COLLATE NOCASE, id")
    fun observeAssistants(): Flow<List<AssistantProfile>>

    @Query("SELECT * FROM AssistantProfile WHERE id = :id")
    suspend fun assistant(id: String): AssistantProfile?

    @Upsert
    suspend fun saveAssistant(profile: AssistantProfile)

    @Query("UPDATE Conversation SET assistantOverrides = :overrides WHERE id = :id")
    suspend fun setAssistantOverrides(id: String, overrides: String?)

    @Query("UPDATE Conversation SET assistantModelOverride = 0 WHERE id = :id AND assistantId IS NOT NULL")
    suspend fun resetAssistantModel(id: String)

    @Query("SELECT * FROM Message WHERE conversationId = :chatId ORDER BY position")
    suspend fun messages(chatId: String): List<Message>

    @Query("SELECT attachmentData FROM Message WHERE attachmentData != '[]' AND conversationId IN (:ids) AND position > :after")
    suspend fun attachmentsInChats(ids: List<String>, after: Int = -1): List<String>

    @Query("SELECT attachmentData FROM Message WHERE attachmentData != '[]'")
    suspend fun storedAttachments(): List<String>

    @Query("SELECT * FROM Conversation ORDER BY updatedAt DESC, id")
    suspend fun allConversations(): List<Conversation>

    @Query("SELECT id FROM Conversation")
    suspend fun allConversationIds(): List<String>

    @Query("SELECT id FROM Conversation WHERE id IN (:ids)")
    suspend fun existingConversationIds(ids: List<String>): List<String>

    @Query("SELECT * FROM Message ORDER BY conversationId, position")
    suspend fun allMessages(): List<Message>

    @Query("SELECT * FROM AssistantProfile")
    suspend fun allAssistants(): List<AssistantProfile>

    @Query("SELECT * FROM ReplyAlternative ORDER BY messageId, ordinal")
    suspend fun allReplyAlternatives(): List<ReplyAlternative>

    @Query("SELECT * FROM Conversation WHERE id = :id")
    suspend fun conversation(id: String): Conversation?

    @Insert
    suspend fun insert(conversation: Conversation)

    @Insert
    suspend fun insert(messages: List<Message>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAssistants(assistants: List<AssistantProfile>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReplyAlternatives(alternatives: List<ReplyAlternative>)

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

    @Query("UPDATE Conversation SET title = :title WHERE id = :id AND title = :previousTitle")
    suspend fun renameIfCurrent(id: String, previousTitle: String, title: String): Int

    @Query("UPDATE Conversation SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean)

    @Query("UPDATE Conversation SET archived = :archived WHERE id IN (:ids) AND archived != :archived")
    suspend fun setArchived(ids: List<String>, archived: Boolean): Int

    @Query("UPDATE Conversation SET updatedAt = :now WHERE id = :id")
    suspend fun touch(id: String, now: Long)

    @Query("DELETE FROM Conversation WHERE id IN (:ids)")
    suspend fun deleteConversations(ids: List<String>)

    @Query("UPDATE Message SET status = 'STOPPED' WHERE status = 'STREAMING'")
    suspend fun recoverInterruptedReplies()
}

@Database(
    entities = [Conversation::class, Message::class, MessageSearchIndex::class, ReplyAlternative::class, AssistantProfile::class,
        SavedPrompt::class, ScheduledPrompt::class, ImageCreation::class, ChatCompaction::class],
    version = 15,
    exportSchema = false
)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao

    suspend fun setArchived(ids: Set<String>, archived: Boolean): Int = withTransaction {
        ids.chunked(200).sumOf { chatDao().setArchived(it, archived) }
    }

    companion object {
        internal const val FILE_NAME = "relay-chat.db"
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
        private val migration6To7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Message ADD COLUMN variantOrdinal INTEGER NOT NULL DEFAULT 0")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `ReplyAlternative` (
                    `messageId` TEXT NOT NULL, `ordinal` INTEGER NOT NULL, `text` TEXT NOT NULL,
                    `status` TEXT NOT NULL, `error` TEXT, `createdAt` INTEGER, PRIMARY KEY(`messageId`, `ordinal`),
                    FOREIGN KEY(`messageId`) REFERENCES `Message`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )""".trimIndent())
            }
        }

        private val migration7To8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Conversation ADD COLUMN assistantId TEXT")
                db.execSQL("ALTER TABLE Conversation ADD COLUMN assistantOverrides TEXT")
                db.execSQL("ALTER TABLE Conversation ADD COLUMN assistantModelOverride INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS AssistantProfile (
                        id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, providerId TEXT NOT NULL,
                        modelId TEXT NOT NULL, modelLabel TEXT NOT NULL, avatar TEXT NOT NULL,
                        background TEXT NOT NULL, generationData TEXT, archived INTEGER NOT NULL DEFAULT 0
                    )""".trimIndent()
                )
            }
        }
        private val migration8To9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Message ADD COLUMN replyMetadata TEXT")
                db.execSQL("ALTER TABLE ReplyAlternative ADD COLUMN replyMetadata TEXT")
            }
        }
        private val migration9To10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Message ADD COLUMN bookmarkedAt INTEGER")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_Message_bookmarkedAt ON Message (bookmarkedAt)")
                db.execSQL("CREATE TABLE IF NOT EXISTS SavedPrompt (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, text TEXT NOT NULL)")
            }
        }
        private val migration10To11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Conversation ADD COLUMN archived INTEGER NOT NULL DEFAULT 0")
            }
        }
        private val migration11To12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS ScheduledPrompt (
                    id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, prompt TEXT NOT NULL,
                    providerId TEXT NOT NULL, modelId TEXT NOT NULL, modelLabel TEXT NOT NULL,
                    firstAt INTEGER NOT NULL, zone TEXT NOT NULL, cadence TEXT NOT NULL,
                    nextAt INTEGER, enabled INTEGER NOT NULL, runningToken TEXT, lastRunAt INTEGER,
                    lastChatId TEXT, lastError TEXT, queuedRun TEXT
                )""".trimIndent())
            }
        }
        private val migration12To13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS ImageCreation (
                    id TEXT NOT NULL PRIMARY KEY, prompt TEXT NOT NULL, providerId TEXT NOT NULL,
                    providerLabel TEXT NOT NULL, modelId TEXT NOT NULL, modelLabel TEXT NOT NULL,
                    aspect TEXT NOT NULL, quality TEXT NOT NULL, mimeType TEXT NOT NULL,
                    width INTEGER NOT NULL, height INTEGER NOT NULL, createdAt INTEGER NOT NULL
                )""".trimIndent())
            }
        }
        private val migration13To14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS ChatCompaction (
                    conversationId TEXT NOT NULL PRIMARY KEY, throughPosition INTEGER NOT NULL,
                    fingerprint TEXT NOT NULL, summary TEXT NOT NULL,
                    FOREIGN KEY(conversationId) REFERENCES Conversation(id) ON UPDATE NO ACTION ON DELETE CASCADE
                )""".trimIndent())
            }
        }
        private val migration14To15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE ScheduledPrompt ADD COLUMN firstLocalDateTime TEXT")
            }
        }

        fun get(context: Context): ChatDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                ChatDatabase::class.java,
                FILE_NAME
            ).addMigrations(migration1To2, migration2To3, migration3To4, migration4To5, migration5To6, migration6To7,
                migration7To8, migration8To9, migration9To10, migration10To11, migration11To12, migration12To13,
                migration13To14, migration14To15)
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) { installMessageSearchIndex(db) }
                }).build().also { instance = it }
        }
    }
}
