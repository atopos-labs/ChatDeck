package com.relaychat.data

import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class DraftTextAttachmentTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun generatedTextUsesTheSelectedStoreAndPreservesEveryByte() {
        val privateRoot = folder.newFolder("private")
        val privateStore = AttachmentStore(RuntimeEnvironment.getApplication(), privateRoot)
        val text = "\n  原文 café 🎨\r\n".repeat(200) + "\t"
        val file = privateStore.createDraftText(text)
        assertEquals("Draft.txt", file.name)
        assertTrue(file.isText)
        assertEquals(text.toByteArray().size.toLong(), file.size)
        assertArrayEquals(text.toByteArray(), privateStore.file(file.id).readBytes())
        assertEquals(text, privateStore.previewText(file, AttachmentStore.TEXT_LIMIT))
        assertEquals(listOf("private"), folder.root.list()!!.toList())
        privateStore.remove(file)
        assertTrue(privateRoot.list()!!.isEmpty())
    }

    @Test fun pasteBeyondTheMessageLimitIncludesTheEntireProposedEdit() {
        val store = AttachmentStore(RuntimeEnvironment.getApplication(), folder.root)
        for (length in listOf(32_001, AttachmentStore.TEXT_LIMIT)) {
            val original = "Please review this:"
            val end = "最後"
            val proposed = original + "x".repeat(length - original.length - end.length) + end
            val file = store.createDraftText(proposed)
            assertEquals(proposed, store.previewText(file, AttachmentStore.TEXT_LIMIT))
            assertEquals(proposed.toByteArray().size.toLong(), file.size)
        }
    }

    @Test fun invalidOrOversizedInputLeavesNoFileBehind() {
        val store = AttachmentStore(RuntimeEnvironment.getApplication(), folder.root)
        for (text in listOf(" ", "broken\u0000text", "broken\uD800", "x".repeat(AttachmentStore.TEXT_LIMIT + 1))) {
            assertThrows(IOException::class.java) { store.createDraftText(text) }
        }
        assertTrue(folder.root.list()!!.isEmpty())
    }
}
