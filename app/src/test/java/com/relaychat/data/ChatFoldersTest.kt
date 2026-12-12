package com.relaychat.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatFoldersTest {
    @Test fun backupSummaryCountsExtractedTextInUtf8AndExcludesPlainFolders() {
        val project = ChatProject("é", files = listOf(ProjectFile("id", "file.txt", "界🚀")))
        val state = ChatFolderState(listOf(ChatFolder("1", "plain"), ChatFolder("2", "A", project),
            ChatFolder("3", "B", ChatProject())))
        assertEquals(ProjectSummary(2, 1, 1, 9L), state.projectSummary())
        assertEquals(ProjectSummary(0, 0, 0, 0L), ChatFolderState().projectSummary())
    }

    @Test fun conflictingProjectKeepsBothContextsAndReusesRestoredCopy() {
        val device = ChatFolder("id", "Plan", ChatProject("local"))
        val backup = device.copy(project = ChatProject("backup"))
        val existing = ChatFolderState(listOf(device), mapOf("old" to "id"))
        val incoming = ChatFolderState(listOf(backup), mapOf("old" to "id", "restored" to "id"))
        val result = mergeFolderState(existing, incoming)
        assertEquals(1, result.projectConflicts)
        assertEquals(1, result.foldersAdded)
        val copy = result.state.folders.last()
        assertEquals("Plan (restored)", copy.name)
        assertEquals(backup.project, copy.project)
        assertEquals(device, result.state.folders.first())
        assertEquals(mapOf("old" to "id", "restored" to copy.id), result.state.assignments)
        assertEquals(result.state, mergeFolderState(result.state, incoming).state)
        val edited = result.state.copy(folders = listOf(device, copy.copy(project = ChatProject("edited"))))
        assertEquals(3, mergeFolderState(edited, incoming).state.folders.size)
    }

    @Test fun restoringOrdinaryFolderCannotInheritLocalProjectDocuments() {
        val local = ChatFolder("id", "Plan", ChatProject("sensitive"))
        val incoming = ChatFolderState(listOf(local.copy(project = null)), mapOf("restored" to "id"))
        val merged = mergeFolderState(ChatFolderState(listOf(local)), incoming)
        val folder = merged.state.folders.single { it.id == merged.state.assignments["restored"] }
        assertEquals(null, folder.project)
        assertEquals(1, merged.projectConflicts)
    }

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
