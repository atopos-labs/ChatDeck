package com.relaychat.data

import androidx.sqlite.db.SupportSQLiteProgram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.DriverManager

class MessageSearchTest {
    @Test fun snippetStartsNearAnAccentInsensitiveHitAfterMultibyteText() {
        val context = "Please send your résumé tomorrow."
        val body = "🤖 Opening sentence. ".repeat(20) + context
        val hit = search(body, "resume")
        assertTrue(hit.snippet.endsWith(context))
        assertTrue(hit.clippedBefore)
        assertFalse(hit.clippedAfter)
    }

    @Test fun literalMatchTakesPriorityOverAnEarlierAccentInsensitiveHit() {
        val body = "Your résumé. " + "Other text. ".repeat(20) + "Use resume here."
        val hit = search(body, "resume")
        assertTrue(hit.snippet.endsWith("Use resume here."))
        assertTrue(hit.clippedBefore)
    }

    @Test fun punctuationStillMatchesLiterally() {
        assertEquals("Closing sentence!", search("Closing sentence!", "!").snippet)
    }

    @Test fun findsGreekSigmaInAllFormsWithinWords() {
        val context = "An example is ΑΣΑ world."
        val body = "Opening sentence. ".repeat(20) + context
        for (term in listOf("Σ", "σ", "ς")) {
            val hit = search(body, term)
            assertTrue(hit.snippet.endsWith(context))
            assertTrue(hit.clippedBefore)
        }
    }

    private fun search(body: String, term: String): MessageSearchHit =
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.createStatement().use { statement ->
                statement.execute("""
                    CREATE TABLE Conversation (
                        id TEXT PRIMARY KEY, title TEXT, createdAt INTEGER,
                        updatedAt INTEGER, assistantId TEXT, archived INTEGER
                    )
                """.trimIndent())
                statement.execute("""
                    CREATE TABLE Message (
                        id TEXT PRIMARY KEY, conversationId TEXT, role TEXT,
                        text TEXT, position INTEGER, createdAt INTEGER
                    )
                """.trimIndent())
                statement.execute("CREATE VIRTUAL TABLE MessageSearchIndex USING FTS4(text, tokenize=unicode61)")
                statement.execute("INSERT INTO Conversation VALUES ('chat', 'Chat', 1, 1, NULL, 0)")
            }
            db.prepareStatement("INSERT INTO Message VALUES ('message', 'chat', 'USER', ?, 0, 1)").use {
                it.setString(1, body)
                it.executeUpdate()
            }
            db.createStatement().use {
                it.executeUpdate("INSERT INTO MessageSearchIndex(rowid, text) SELECT rowid, text FROM Message")
            }
            val query = messageSearchQuery(term, limit = 10, MessageSearchSort.RELEVANCE)
            db.prepareStatement(query.sql).use { statement ->
                query.bindTo(object : SupportSQLiteProgram {
                    override fun bindNull(index: Int) = statement.setObject(index, null)
                    override fun bindLong(index: Int, value: Long) = statement.setLong(index, value)
                    override fun bindDouble(index: Int, value: Double) = statement.setDouble(index, value)
                    override fun bindString(index: Int, value: String) = statement.setString(index, value)
                    override fun bindBlob(index: Int, value: ByteArray) = statement.setBytes(index, value)
                    override fun clearBindings() = statement.clearParameters()
                    override fun close() = statement.close()
                })
                statement.executeQuery().use { result ->
                    assertTrue(result.next())
                    val hit = MessageSearchHit(
                        messageId = result.getString("messageId"),
                        conversationId = result.getString("conversationId"),
                        title = result.getString("title"),
                        role = Role.valueOf(result.getString("role")),
                        snippet = result.getString("snippet"),
                        clippedBefore = result.getBoolean("clippedBefore"),
                        clippedAfter = result.getBoolean("clippedAfter")
                    )
                    assertFalse(result.next())
                    hit
                }
            }
        }
}
