package com.relaychat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.relaychat.data.BookmarkedMessage
import kotlinx.coroutines.flow.Flow

@Composable
internal fun BookmarksScreen(
    observeBookmarks: (String) -> Flow<List<BookmarkedMessage>>,
    canRemove: Boolean,
    onOpen: (BookmarkedMessage) -> Unit,
    onRemove: (BookmarkedMessage) -> Unit,
    onBack: () -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    val term = query.trim()
    val bookmarks by remember(observeBookmarks, term) { observeBookmarks(term) }
        .collectAsStateWithLifecycle(initialValue = null)
    Column(Modifier.fillMaxSize()) {
        PageHeader("Bookmarks", onBack)
        if (!bookmarks.isNullOrEmpty() || query.isNotEmpty()) {
            LibrarySearch(query, "Search bookmarks", { query = it }, Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
        }
        LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
            if (bookmarks?.isEmpty() == true && term.isEmpty()) item {
                Text("Bookmark a message from its actions menu to find it here.", Modifier.padding(18.dp))
            }
            if (bookmarks?.isEmpty() == true && term.isNotEmpty()) item {
                Column(Modifier.padding(horizontal = 18.dp)) {
                    Text("No matching bookmarks.", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { query = "" }) { Text("Clear search") }
                }
            }
            items(bookmarks.orEmpty(), key = { it.messageId }) { bookmark ->
                ListItem(
                    headlineContent = { Text(bookmark.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Text(bookmark.text.ifBlank { "Attachment" }, style = MaterialTheme.typography.bodySmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    },
                    trailingContent = {
                        GlyphButton(GlyphShape.BOOKMARK, "Remove bookmark", { onRemove(bookmark) }, enabled = canRemove)
                    },
                    modifier = Modifier.animateItem().clickable(role = Role.Button, onClickLabel = "Open bookmarked message") { onOpen(bookmark) }
                )
            }
        }
    }
}
