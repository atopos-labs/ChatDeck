package com.relaychat.ui

import androidx.compose.runtime.saveable.SaverScope
import com.relaychat.ChatViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptEditorLimitTest {
    @Test
    fun aPasteBeyondTheSaveLimitStaysAvailableToShorten() {
        val prompt = "a".repeat(ChatViewModel.MAX_PROMPT_CHARS + 1)
        val title = "a".repeat(121)
        assertFalse(rejectPromptLengthEdit("", prompt, MAX_PROMPT_DRAFT_CHARS))
        assertFalse(rejectPromptLengthEdit("", title, MAX_TITLE_DRAFT_CHARS))
        assertEquals(prompt, with(promptDraftSaver) { SaverScope { true }.save(prompt) })
        assertEquals(title, with(titleDraftSaver) { SaverScope { true }.save(title) })
        assertFalse(promptFitsLimits(title, "Valid prompt", titleLimit = 120))
        assertFalse(promptFitsLimits("Valid title", prompt, titleLimit = 120))
        assertTrue(promptFitsLimits(title.dropLast(1), prompt.dropLast(1), titleLimit = 120))
    }

    @Test
    fun countExplainsTheLimitAndClearsTheErrorAfterShortening() {
        assertEquals("12K / 32K characters", promptLengthHintText(12_000, 32_000, 64_000, rejected = false))
        assertEquals("31000 / 32000 characters", promptLengthHintText(31_000, 32_000, 64_000, rejected = false))
        assertEquals(
            "32001 / 32000 characters. Shorten this field to continue.",
            promptLengthHintText(32_001, 32_000, 64_000, rejected = false)
        )
        assertEquals("32000 / 32000 characters", promptLengthHintText(32_000, 32_000, 64_000, rejected = false))
        assertTrue(promptLengthHintText(32_000, 32_000, 64_000, rejected = true).contains("was not applied"))
    }

    @Test
    fun oversizedLegacyValuesCanBeShortenedWithoutStoringThemInABundle() {
        val legacy = "a".repeat(MAX_PROMPT_DRAFT_CHARS + 10)
        assertTrue(rejectPromptLengthEdit("", legacy, MAX_PROMPT_DRAFT_CHARS))
        assertFalse(rejectPromptLengthEdit(legacy, legacy.dropLast(1), MAX_PROMPT_DRAFT_CHARS))
        assertNull(with(promptDraftSaver) { SaverScope { true }.save(legacy) })
    }
}
