package com.relaychat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareInputTest {
    @Test fun joinsTextItemsInOrderPreservingTheirContents() {
        assertEquals("First note\n\n Second\nline", joinSharedText(sequenceOf("First note", null, "  ", StringBuilder(" Second\nline"))))
        assertNull(joinSharedText(sequenceOf(null, " ")))
    }

    @Test fun stopsAfterTheComposerCanDetectTruncation() {
        val full = "x".repeat(ChatViewModel.MAX_PROMPT_CHARS)
        assertEquals(full, joinSharedText(sequenceOf(full)))
        assertEquals(full + "\n", joinSharedText(sequenceOf(full, "one more note")))
    }
}
