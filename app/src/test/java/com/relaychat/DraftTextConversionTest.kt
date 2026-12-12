package com.relaychat

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.relaychat.data.ChatAttachment
import com.relaychat.data.decodeAttachments
import com.relaychat.data.encodeAttachments
import org.junit.Assert.*
import org.junit.Test

class DraftTextConversionTest {
    @Test fun migratesLegacyProjectTextFilesAndSettingsTogetherOnlyOnce() {
        val text = stringPreferencesKey("chat_draft:new")
        val files = stringPreferencesKey("attachment_draft:new")
        val settings = stringPreferencesKey("new_draft_settings")
        val encoded = """{"project":"a","assistant":"writer","model":["provider","id","name"]}"""
        val prefs = mutablePreferencesOf(text to "private", files to "files", settings to encoded)
        prefs.migrateProjectDraft("b")
        assertEquals("a", prefs[activeDraftProject])
        assertNull(prefs[text])
        assertNull(prefs[files])
        assertNull(prefs[settings])
        prefs[text] = "ordinary"
        prefs.migrateProjectDraft("b")
        assertEquals("ordinary", prefs[text])
        assertEquals("private", prefs[stringPreferencesKey("chat_draft:" + draftSlot(null, "a"))])
        assertEquals("files", prefs[stringPreferencesKey("attachment_draft:" + draftSlot(null, "a"))])
        assertEquals(encoded, prefs[stringPreferencesKey("project_draft_settings:a")])
        assertNull(prefs[stringPreferencesKey("chat_draft:" + draftSlot(null, "b"))])
        assertEquals("chat", draftSlot("chat", "a"))
    }

    @Test fun ordinaryDraftRemainsOrdinaryEvenWithStaleSavedState() {
        val text = stringPreferencesKey("chat_draft:new")
        val prefs = mutablePreferencesOf(text to "keep", stringPreferencesKey("new_draft_settings") to """{"project":""}""")
        prefs.migrateProjectDraft("a")
        assertEquals("keep", prefs[text])
        assertEquals("", prefs[activeDraftProject])
    }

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
