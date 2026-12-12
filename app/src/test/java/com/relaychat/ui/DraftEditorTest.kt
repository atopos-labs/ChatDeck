package com.relaychat.ui

import androidx.compose.foundation.text.input.toTextFieldBuffer
import androidx.compose.ui.text.TextRange
import com.relaychat.ChatViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftEditorTest {
    @Test fun typingInTheMiddleKeepsCursorAndPublishesOnlyOnce() {
        val editor = DraftEditor("ac")
        val changes = mutableListOf<String>()
        editor.field.edit {
            replace(1, 1, "b")
            selection = TextRange(2)
        }
        editor.publishEdit { changes += it }
        editor.applyDraft("abc")
        editor.publishEdit { changes += it }
        assertEquals(listOf("abc"), changes)
        assertEquals(TextRange(2), editor.field.selection)
    }

    @Test fun programmaticInsertAndSendDoNotEchoBackOrAffectOtherEditors() {
        val first = DraftEditor("first")
        val second = DraftEditor("second")
        first.applyDraft("first with prompt")
        assertEquals(TextRange("first with prompt".length), first.field.selection)
        first.publishEdit { error("Unexpected write") }
        first.applyDraft("")
        first.publishEdit { error("Unexpected write") }
        assertEquals("", first.field.text.toString())
        assertEquals("second", second.field.text.toString())
    }

    @Test fun pasteAtLimitIsAcceptedAndLargerPasteIsOfferedIntact() {
        val editor = DraftEditor("a")
        val limit = ChatViewModel.MAX_PROMPT_CHARS
        fun paste(count: Int): String {
            val buffer = editor.field.toTextFieldBuffer()
            buffer.append("b".repeat(count))
            with(editor.limit) { buffer.transformInput() }
            return buffer.asCharSequence().toString()
        }
        assertEquals(limit, paste(limit - 1).length)
        assertTrue(editor.oversized.tryReceive().isFailure)
        assertEquals("a", paste(limit))
        assertEquals("a" + "b".repeat(limit), editor.oversized.tryReceive().getOrThrow())
    }
}
