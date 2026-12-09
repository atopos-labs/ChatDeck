package com.relaychat.data

import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Search order uses message creation time, falling back to the conversation timestamp for older imports. */
enum class MessageSearchSort { RELEVANCE, NEWEST, OLDEST }

/** Use an absent filter for all chats, or a null assistant ID for unassigned chats. */
data class AssistantFilter(val id: String?)

/** Keep the FTS table synchronized even for bulk deletes and foreign-key cascades. */
internal fun installMessageSearchIndex(db: SupportSQLiteDatabase) {
    db.execSQL("CREATE TRIGGER IF NOT EXISTS message_search_insert AFTER INSERT ON Message BEGIN INSERT INTO MessageSearchIndex(rowid, text) VALUES (new.rowid, new.text); END")
    db.execSQL("CREATE TRIGGER IF NOT EXISTS message_search_update AFTER UPDATE OF text ON Message BEGIN DELETE FROM MessageSearchIndex WHERE rowid = old.rowid; INSERT INTO MessageSearchIndex(rowid, text) VALUES (new.rowid, new.text); END")
    db.execSQL("CREATE TRIGGER IF NOT EXISTS message_search_delete AFTER DELETE ON Message BEGIN DELETE FROM MessageSearchIndex WHERE rowid = old.rowid; END")
    db.execSQL("INSERT INTO MessageSearchIndex(rowid, text) SELECT rowid, text FROM Message")
}

/** Quote every token and bind the complete MATCH expression; user input is never FTS syntax. */
internal fun messageSearchQuery(
    term: String,
    limit: Int,
    sort: MessageSearchSort,
    assistantFilter: AssistantFilter? = null,
    conversationIds: Set<String>? = null,
    archived: Boolean? = null
): SupportSQLiteQuery {
    val tokens = Regex("[\\p{L}\\p{N}]+", RegexOption.IGNORE_CASE).findAll(term).map { it.value }.toList()
    val match = tokens.joinToString(" AND ") { "\"$it*\"" }
    val foldSigma = term.any { it == 'Σ' || it == 'σ' || it == 'ς' }
    fun folded(value: String): String = if (foldSigma) "replace(replace(lower($value), 'Σ', 'σ'), 'ς', 'σ')" else "lower($value)"
    val needle = folded("?")
    val candidates = if (tokens.isEmpty()) {
        "SELECT rowid FROM Message WHERE instr(${folded("text")}, $needle) > 0"
    } else {
        "SELECT rowid FROM MessageSearchIndex WHERE MessageSearchIndex MATCH ? UNION SELECT rowid FROM Message WHERE instr(${folded("text")}, $needle) > 0"
    }
    val order = when (sort) {
        MessageSearchSort.RELEVANCE -> "(hit > 0) DESC, occurrences DESC, timestamp DESC, conversationId, position DESC, messageId"
        MessageSearchSort.NEWEST -> "timestamp DESC, conversationId, position DESC, messageId"
        MessageSearchSort.OLDEST -> "timestamp ASC, conversationId, position ASC, messageId"
    }
    // A single bound value supports folders larger than SQLite's bind-parameter limit.
    val scopedIds = conversationIds?.joinToString("|", prefix = "|", postfix = "|") { id ->
        id.encodeToByteArray().joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
    val scope = if (scopedIds == null) "" else "AND instr(?, '|' || lower(hex(c.id)) || '|') > 0"
    val archiveScope = if (archived == null) "" else "AND c.archived = ?"
    val tokenOffsets = if (tokens.isEmpty()) "NULL" else """
        CASE WHEN hit = 0 THEN (
            SELECT offsets(MessageSearchIndex)
            FROM MessageSearchIndex
            WHERE MessageSearchIndex MATCH ? AND rowid = sourceRowId
        ) END
    """.trimIndent()
    // FTS4 offsets are groups of four integers: column, term, UTF-8 byte start, byte length.
    // Skip the single column number and the first term number. CAST reads the first remaining integer.
    // Convert bytes preceding the hit back to characters for the snippet's text-based substr().
    val sql = """
        WITH candidates AS ($candidates), matches AS (
            SELECT m.id AS messageId, m.conversationId, c.title, m.role, m.text AS body,
                   m.rowid AS sourceRowId,
                   m.position, coalesce(m.createdAt, c.createdAt, c.updatedAt) AS timestamp,
                   instr(${folded("m.text")}, $needle) AS hit,
                   CASE WHEN length(?) > 0 THEN
                     (length(${folded("m.text")}) - length(replace(${folded("m.text")}, $needle, ''))) / length(?)
                     ELSE 0 END AS occurrences
            FROM candidates x JOIN Message m ON m.rowid = x.rowid
            JOIN Conversation c ON c.id = m.conversationId
            WHERE (? OR c.assistantId IS ?) $scope $archiveScope
        ), selected AS (
            SELECT * FROM matches WHERE ? <> '' ORDER BY $order LIMIT ?
        ), withOffsets AS (
            SELECT *, $tokenOffsets AS tokenOffsets FROM selected
        ), located AS (
            SELECT *, CASE WHEN hit > 0 THEN hit
                           ELSE coalesce(length(CAST(substr(CAST(body AS BLOB), 1,
                               CAST(substr(tokenOffsets, instr(substr(tokenOffsets, 3), ' ') + 3) AS INTEGER)
                           ) AS TEXT)), 0) + 1 END AS start,
                   CASE WHEN hit > 0 THEN length(?) ELSE length(?) END AS matchLength
            FROM withOffsets
        )
        SELECT messageId, conversationId, title, role,
               substr(body, max(1, start - 32), min(32, start - 1) + matchLength + 48) AS snippet,
               start > 33 AS clippedBefore,
               start + matchLength + 48 <= length(body) AS clippedAfter
        FROM located ORDER BY $order
    """.trimIndent()
    val args = mutableListOf<Any?>()
    if (tokens.isNotEmpty()) args.add(match)
    args.add(term)
    repeat(4) { args.add(term) }
    args.add(if (assistantFilter == null) 1 else 0)
    args.add(assistantFilter?.id)
    if (scopedIds != null) args.add(scopedIds)
    if (archived != null) args.add(if (archived) 1 else 0)
    args.add(term)
    args.add(limit.coerceAtLeast(0))
    if (tokens.isNotEmpty()) args.add(match)
    args.add(term)
    args.add(tokens.firstOrNull() ?: term)
    return SimpleSQLiteQuery(sql, args.toTypedArray())
}

fun ChatDao.searchMessages(
    term: String,
    limit: Int,
    sort: MessageSearchSort = MessageSearchSort.RELEVANCE,
    assistantFilter: AssistantFilter? = null,
    conversationIds: Set<String>? = null,
    archived: Boolean? = null
): Flow<List<MessageSearchHit>> = if (conversationIds?.isEmpty() == true) flowOf(emptyList()) else {
    observeIndexedMessageSearch(messageSearchQuery(term.trim(), limit, sort, assistantFilter, conversationIds, archived))
}
