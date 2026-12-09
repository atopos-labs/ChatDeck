package com.relaychat.ui

import com.relaychat.data.ChatAttachment
import com.relaychat.data.Message
import com.relaychat.data.Role
import com.relaychat.data.encodeAttachments
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatExportTest {
    @Test fun includesFilenamesWithAndWithoutPromptText() {
        val files = listOf(
            ChatAttachment("a", "receipt.png", "image/png", 10),
            ChatAttachment("b", "notes.txt", "text/plain", 16)
        )
        val message = Message("m", "c", 0, Role.USER, "", attachmentData = encodeAttachments(files))
        val names = "Attached files (names only)\nreceipt.png\nnotes.txt"
        assertEquals(names, message.toExportMessage().text)
        assertEquals("Explain these\n\n" + names, message.copy(text = "Explain these").toExportMessage().text)
        assertEquals("Hello", message.copy(text = "Hello", attachmentData = "[]").toExportMessage().text)
    }
}
