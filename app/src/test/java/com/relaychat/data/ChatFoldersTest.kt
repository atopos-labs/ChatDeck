package com.relaychat.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatFoldersTest {
    @Test
    fun mergeAddsMissingFoldersAndAssignmentsWithoutChangingExistingOnes() {
        val existing = ChatFolderState(
            folders = listOf(ChatFolder("folder-1", "Device name")),
            assignments = mapOf("chat-1" to "folder-1")
        )
        val incoming = ChatFolderState(
            folders = listOf(
                ChatFolder("folder-1", "Backup name"),
                ChatFolder("folder-2", "Trip planning")
            ),
            assignments = mapOf(
                "chat-1" to "folder-2",
                "chat-2" to "folder-2"
            )
        )

        val merged = mergeFolderState(existing, incoming)

        assertEquals(
            listOf(ChatFolder("folder-1", "Device name"), ChatFolder("folder-2", "Trip planning")),
            merged.state.folders
        )
        assertEquals(mapOf("chat-1" to "folder-1", "chat-2" to "folder-2"), merged.state.assignments)
        assertEquals(1, merged.foldersAdded)
        assertEquals(1, merged.assignmentsAdded)
    }

    @Test
    fun staleAssignmentsCannotBlockRestoringAChatToItsBackupFolder() {
        val folderA = ChatFolder("folder-a", "A")
        val folderB = ChatFolder("folder-b", "B")
        val emptyFolder = ChatFolder("empty-folder", "Empty")
        val folders = listOf(folderA, folderB, emptyFolder)
        val afterDeletion = ChatFolderState(folders, mapOf("restored-chat" to folderB.id))
        val original = ChatFolderState(folders, mapOf("restored-chat" to folderA.id))

        val filtered = afterDeletion.retainAssignmentsFor(emptySet())
        val deletedBackup = mergeFolderState(ChatFolderState(), filtered)
        val restored = mergeFolderState(deletedBackup.state, original.retainAssignmentsFor(setOf("restored-chat")))

        assertEquals(folders, filtered.folders)
        assertEquals(0, deletedBackup.assignmentsAdded)
        assertEquals(1, restored.assignmentsAdded)
        assertEquals(mapOf("restored-chat" to folderA.id), restored.state.assignments)
    }

    @Test
    fun mergeSkipsAssignmentsToMissingFolders() {
        val merged = mergeFolderState(
            ChatFolderState(),
            ChatFolderState(assignments = mapOf("chat-1" to "missing-folder"))
        )

        assertEquals(ChatFolderState(), merged.state)
        assertEquals(0, merged.assignmentsAdded)
    }
}
