package com.relaychat.ui

import com.relaychat.data.ChatModel
import com.relaychat.data.Provider
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream

class SchedulePromptPrefillTest {
    @Test
    fun pendingScheduleRestoresOnlyThePromptAndModelReference() {
        val prompt = "\n  Status update  \n\nKeep this formatting.  "
        val model = ChatModel(Provider.OPENAI, "example-model", "Example Model")
        val serialized = ByteArrayOutputStream().also { buffer ->
            ObjectOutputStream(buffer).use { it.writeObject(SchedulePromptPrefill(prompt, model)) }
        }.toByteArray()
        val restored = ObjectInputStream(ByteArrayInputStream(serialized)).use {
            it.readObject() as SchedulePromptPrefill
        }

        assertEquals(prompt, restored.prompt)
        assertEquals("Status update", restored.title)
        assertEquals(listOf("OPENAI", "example-model", "Example Model"), restored.modelReference)
    }

    @Test
    fun suggestedTitleStopsBeforeASurrogatePairAtTheTitleLimit() {
        val prefix = "a".repeat(118)
        val prefill = SchedulePromptPrefill("$prefix😀continue", null)

        assertEquals("$prefix…", prefill.title)
        assertEquals("$prefix😀continue", prefill.prompt)
    }
}
