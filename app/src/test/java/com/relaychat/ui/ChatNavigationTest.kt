package com.relaychat.ui

import com.relaychat.data.Message
import com.relaychat.data.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatNavigationTest {
    @Test fun countsOccurrencesWithinAndAcrossMessagesInReadingOrder() {
        val first = Message("first", "chat", 0, Role.USER, "One two ONE")
        val second = Message("second", "chat", 1, Role.ASSISTANT, "Someone has one.")

        val occurrences = findChatOccurrences(listOf(first, second), "one")

        assertEquals(listOf("first", "first", "second", "second"), occurrences.map { it.message.id })
        assertEquals(listOf(0, 8, 4, 12), occurrences.map { it.start })
        assertTrue(findChatOccurrences(listOf(first, second), "").isEmpty())
    }
}
