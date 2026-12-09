package com.relaychat.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.mapLatest
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

private const val BOOKMARK_SEARCH_CHUNK_BYTES = 16 * 1024

@OptIn(ExperimentalCoroutinesApi::class)
internal fun ChatDao.searchBookmarks(term: String) = observeBookmarkCandidates(term).mapLatest { candidates ->
    if (term.isEmpty()) candidates else candidates.filter { bookmark ->
        bookmark.bodyMatches || bookmark.title.contains(term, ignoreCase = true) ||
            bookmark.text.contains(term, ignoreCase = true) ||
            bookmarkBodyMatches(term, bookmark.bodyBytes) { start, size ->
                bookmarkSearchChunk(bookmark.messageId, start, size)
            }
    }
}

internal suspend fun bookmarkBodyMatches(
    term: String,
    bodyBytes: Int,
    readChunk: suspend (start: Int, size: Int) -> ByteArray?
): Boolean {
    // SQLite lower() only folds ASCII. Read Unicode candidates in overlapping UTF-8 chunks.
    // Four bytes per UTF-16 unit is an upper bound on the UTF-8 size of a case-insensitive match.
    val overlap = term.length * 4
    val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.IGNORE)
    for (start in 1..bodyBytes step BOOKMARK_SEARCH_CHUNK_BYTES) {
        val bytes = readChunk(start, BOOKMARK_SEARCH_CHUNK_BYTES + overlap) ?: return false
        if (decoder.decode(ByteBuffer.wrap(bytes)).contains(term, ignoreCase = true)) return true
    }
    return false
}
