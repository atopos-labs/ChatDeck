package com.relaychat

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.relaychat.data.ChatAttachment
import com.relaychat.data.decodeAttachments
import com.relaychat.data.encodeAttachments
import org.junit.Assert.*
import org.junit.Test

class DraftTextConversionTest {
    private val text = stringPreferencesKey("text")
    private val files = stringPreferencesKey("files")
    private val existing = ChatAttachment("1", "First.txt", "text/plain", 8)
    private val newFile = ChatAttachment("2", "Draft.txt", "text/plain", 30)

    @Test fun replacesOnlyTheMatchingDraftAndKeepsExistingFiles() {
        val prefs = mutablePreferencesOf(text to "original", files to encodeAttachments(listOf(existing)))
        assertTrue(prefs.moveTextToDraftAttachment(text.name, files.name, "original", listOf(existing), newFile))
        assertNull(prefs[text])
        assertEquals(listOf(existing, newFile), decodeAttachments(prefs[files]!!))
    }

    @Test fun oversizePasteIntoAnEmptyComposerCanPublishWithoutASavedTextKey() {
        val prefs = mutablePreferencesOf()
        val fullPaste = newFile.copy(size = 100_000)
        assertTrue(prefs.moveTextToDraftAttachment(text.name, files.name, "", emptyList(), fullPaste))
        assertNull(prefs[text])
        assertEquals(listOf(fullPaste), decodeAttachments(prefs[files]!!))
    }

    @Test fun staleTextOrAttachmentListPreservesBothDraftFields() {
        val oldFiles = encodeAttachments(listOf(existing))
        val prefs = mutablePreferencesOf(text to "new edit", files to oldFiles)
        assertFalse(prefs.moveTextToDraftAttachment(text.name, files.name, "original", listOf(existing), newFile))
        assertFalse(prefs.moveTextToDraftAttachment(text.name, files.name, "new edit", emptyList(), newFile))
        assertEquals("new edit", prefs[text])
        assertEquals(oldFiles, prefs[files])
    }
}
