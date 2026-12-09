package com.relaychat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class AttachmentCleanupTest {
    @get:Rule val storage = TemporaryFolder()

    private fun savedFile(): ChatAttachment {
        val id = UUID.randomUUID().toString()
        storage.newFile(id).writeText("notes")
        return ChatAttachment(id, "notes.txt", "text/plain", 5)
    }

    @Test fun deletingChatsKeepsSharedAndDraftFilesUntilTheLastReferenceGoesAway() {
        val shared = savedFile()
        val draft = savedFile()
        val dropped = savedFile()
        val unrelated = savedFile()
        val candidates = setOf(shared.id, draft.id, dropped.id)
        removeUnusedAttachmentFiles(storage.root, candidates, setOf(draft.id), listOf(encodeAttachments(listOf(shared))))

        assertEquals("notes", File(storage.root, shared.id).readText())
        assertEquals("notes", File(storage.root, draft.id).readText())
        assertFalse(File(storage.root, dropped.id).exists())
        assertTrue(File(storage.root, unrelated.id).isFile)

        removeUnusedAttachmentFiles(storage.root, candidates, emptySet(), emptyList())
        assertFalse(File(storage.root, shared.id).exists())
        assertFalse(File(storage.root, draft.id).exists())
        assertTrue(File(storage.root, unrelated.id).isFile)
    }

    @Test fun startupSweepPreservesOtherFilesAndLiveReferences() {
        val kept = savedFile()
        val orphan = savedFile()
        val other = storage.newFile("metadata")
        removeUnusedAttachmentFiles(storage.root, storage.root.list()!!.toSet(), setOf(kept.id), emptyList())
        assertTrue(File(storage.root, kept.id).exists())
        assertFalse(File(storage.root, orphan.id).exists())
        assertTrue(other.isFile)
    }
}
