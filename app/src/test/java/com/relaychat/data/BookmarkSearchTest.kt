package com.relaychat.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.DriverManager

class BookmarkSearchTest {
    @Test
    fun unicodeCaseInsensitiveMatchCanCrossSqliteChunkBoundary() = runBlocking {
        val body = ("x".repeat(16 * 1024 - 3) + "CAFÉ").encodeToByteArray()
        assertTrue(bookmarkBodyMatches("café", body.size) { start, size ->
            body.copyOfRange(start - 1, (start - 1 + size).coerceAtMost(body.size))
        })
    }

    @Test
    fun splitUtf8CharacterDoesNotLookLikeAReplacementCharacter() = runBlocking {
        val body = ("x".repeat(16 * 1024 - 1) + "👋").encodeToByteArray()
        assertFalse(bookmarkBodyMatches("�", body.size) { start, size ->
            body.copyOfRange(start - 1, (start - 1 + size).coerceAtMost(body.size))
        })
    }

    @Test
    fun searchFindsFullBodyAndReturnsOnlyBoundedBookmarkedPreviews() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.createStatement().use { statement ->
                statement.execute("CREATE TABLE Conversation (id TEXT PRIMARY KEY, title TEXT)")
                statement.execute("CREATE TABLE Message (id TEXT PRIMARY KEY, conversationId TEXT, text TEXT, bookmarkedAt INTEGER, attachmentData TEXT)")
                statement.execute("INSERT INTO Conversation VALUES ('chat', 'Garden plans')")
            }
            db.prepareStatement("INSERT INTO Message VALUES ('bookmarked', 'chat', ?, 1, ?), ('unbookmarked', 'chat', ?, NULL, '[]')").use {
                val body = "Opening paragraph. ".repeat(100) + "Rare violet"
                it.setString(1, body)
                it.setString(2, """[{"name":"garden.png"}]""")
                it.setString(3, body)
                it.executeUpdate()
            }
            db.prepareStatement(BOOKMARK_SEARCH_SQL).use { query ->
                for (term in listOf("", "rare violet", "garden")) {
                    query.setString(1, term)
                    query.executeQuery().use { results ->
                        assertTrue(results.next())
                        assertEquals("bookmarked", results.getString("messageId"))
                        assertEquals(1600, results.getString("text").length)
                        assertEquals("""[{"name":"garden.png"}]""", results.getString("attachmentData"))
                        assertFalse(results.next())
                    }
                }
                query.setString(1, "missing")
                query.executeQuery().use { results -> assertFalse(results.next()) }
            }
        }
    }
}
