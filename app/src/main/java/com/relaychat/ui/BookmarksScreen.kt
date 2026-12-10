package com.relaychat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import com.relaychat.data.ChatAttachment
import com.relaychat.data.decodeAttachments
import kotlinx.coroutines.flow.Flow
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.Block
import org.commonmark.node.Code
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Node
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.Text as MarkdownText
import org.commonmark.parser.Parser

@Composable
internal fun BookmarksScreen(
    observeBookmarks: (String) -> Flow<List<BookmarkedMessage>>,
    canRemove: Boolean,
    onOpen: (BookmarkedMessage) -> Unit,
    onRemove: (BookmarkedMessage) -> Unit,
    onBack: () -> Unit,
    inLibrary: Boolean = false
) {
    var query by rememberSaveable { mutableStateOf("") }
    val term = query.trim()
    val bookmarks by remember(observeBookmarks, term) { observeBookmarks(term) }
        .collectAsStateWithLifecycle(initialValue = null)
    Column(Modifier.fillMaxSize()) {
        if (!inLibrary) PageHeader("Bookmarks", onBack)
        if (inLibrary || !bookmarks.isNullOrEmpty() || query.isNotEmpty()) {
            LibrarySearch(
                query, "Search bookmarks", { query = it },
                Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
            )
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
                val attachments = remember(bookmark.attachmentData) {
                    runCatching { decodeAttachments(bookmark.attachmentData) }.getOrDefault(emptyList())
                }
                val photo = attachments.firstOrNull(ChatAttachment::isImage)
                val excerpt = remember(bookmark.text) { bookmarkExcerpt(bookmark.text) }
                val attachmentNames = remember(attachments) {
                    attachments.map(ChatAttachment::name).filter(String::isNotBlank).joinToString()
                }
                ListItem(
                    headlineContent = { Text(bookmark.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Column {
                            Text(excerpt.ifBlank { attachmentNames.ifBlank { "Message" } },
                                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (excerpt.isNotBlank() && photo == null && attachmentNames.isNotBlank()) {
                                Text(attachmentNames, style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    },
                    leadingContent = photo?.let { attachment ->
                        {
                            Surface(Modifier.size(48.dp), shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                AttachmentThumbnail(attachment, size = 48.dp)
                            }
                        }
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

private val bookmarkParser = Parser.builder()
    .extensions(listOf(StrikethroughExtension.create(), TablesExtension.create())).build()
private val excerptWhitespace = Regex("\\s+")

internal fun bookmarkExcerpt(markdown: String): String {
    val plain = buildString { appendBookmarkNode(bookmarkParser.parse(markdown)) }
        .replace(excerptWhitespace, " ").trim()
    if (plain.length <= 180) return plain
    val end = if (plain[179].isHighSurrogate()) 179 else 180
    return plain.take(end).trimEnd() + "…"
}

private fun StringBuilder.appendBookmarkNode(node: Node) {
    val separated = node is Block || node is TableCell
    if (separated) append(' ')
    when (node) {
        is MarkdownText -> append(node.literal)
        is Code -> append(node.literal)
        is FencedCodeBlock -> append(node.literal)
        is IndentedCodeBlock -> append(node.literal)
        is HardLineBreak, is SoftLineBreak -> append(' ')
        else -> {
            var child = node.firstChild
            while (child != null) {
                appendBookmarkNode(child)
                child = child.next
            }
        }
    }
    if (separated) append(' ')
}
