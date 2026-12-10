package com.relaychat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.relaychat.ChatViewModel
import com.relaychat.data.BookmarkedMessage
import com.relaychat.data.SavedPrompt

private enum class LibraryTab(val title: String) {
    BOOKMARKS("Bookmarks"), PROMPTS("Prompts"), IMAGES("Images")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryScreen(
    viewModel: ChatViewModel,
    savedPrompts: List<SavedPrompt>,
    onOpenBookmark: (BookmarkedMessage) -> Unit,
    onProviders: () -> Unit,
    onBack: () -> Unit
) {
    var tab by rememberSaveable { mutableStateOf(LibraryTab.BOOKMARKS) }
    val tabState = rememberSaveableStateHolder()
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        PageHeader("Library", onBack)
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LibraryTab.entries.forEach { section ->
                val selected = tab == section
                Box(
                    modifier = Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                        .selectable(selected, role = Role.Tab, onClick = { tab = section })
                        .drawBehind {
                            if (selected) {
                                val underline = size.height - 1.dp.toPx()
                                drawLine(colors.primary, Offset(0f, underline), Offset(size.width, underline), 2.dp.toPx())
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        section.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) colors.primary else colors.onSurfaceVariant
                    )
                }
            }
        }
        tabState.SaveableStateProvider(tab.name) {
            when (tab) {
                LibraryTab.BOOKMARKS -> BookmarksScreen(
                    observeBookmarks = viewModel::bookmarks,
                    canRemove = viewModel.ready && !viewModel.busy,
                    onOpen = onOpenBookmark,
                    onRemove = { viewModel.setBookmark(it.conversationId, it.messageId, false) },
                    onBack = onBack,
                    inLibrary = true
                )
                LibraryTab.PROMPTS -> SavedPromptsScreen(savedPrompts, viewModel, onBack, inLibrary = true)
                LibraryTab.IMAGES -> ImagesScreen(viewModel, onProviders, onBack, inLibrary = true)
            }
        }
    }
}
