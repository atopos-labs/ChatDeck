package com.relaychat

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.SpannableString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class SelectedTextInputTest {
    @Test fun textSelectionOpensTheExistingAppTaskAndDoesNotForwardSourceExtras() {
        val incoming = Intent(Intent.ACTION_PROCESS_TEXT, Uri.parse("content://example/private"))
            .putExtra(Intent.EXTRA_PROCESS_TEXT, "Selected text")
            .putExtra(Intent.EXTRA_TEXT, "Other text")
        val activity = Robolectric.buildActivity(AskChatDeckActivity::class.java, incoming).create().get()
        val forwarded = shadowOf(activity).nextStartedActivity
        assertEquals(MainActivity::class.java.name, forwarded.component?.className)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP, forwarded.flags)
        assertEquals(Intent.ACTION_PROCESS_TEXT, forwarded.action)
        assertEquals("Selected text", forwarded.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
        assertNull(forwarded.data)
        assertNull(forwarded.getStringExtra(Intent.EXTRA_TEXT))
        assertTrue(activity.isFinishing)

        val recreated = Robolectric.buildActivity(AskChatDeckActivity::class.java, incoming).create(Bundle()).get()
        assertNull(shadowOf(recreated).nextStartedActivity)
    }

    @Test fun processTextUsesTheSelectedTextAndLeavesTheSharePathSeparate() {
        val selection = Intent(Intent.ACTION_PROCESS_TEXT).apply {
            putExtra(Intent.EXTRA_PROCESS_TEXT, SpannableString("  Selected text\n"))
            putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
            putExtra(Intent.EXTRA_TEXT, "Other text")
        }
        assertEquals("  Selected text\n", parseSelectedText(selection))
        assertNull(parseSharedInput(selection))
        assertNull(parseSelectedText(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_PROCESS_TEXT, "Not a selection")))
        assertNull(parseSelectedText(Intent(Intent.ACTION_PROCESS_TEXT).putExtra(Intent.EXTRA_PROCESS_TEXT, "\n ")))
    }

    @Test fun clippedSelectionsKeepWholeUnicodeCharactersAndRejectOversizedActions() {
        val prefix = "x".repeat(ChatViewModel.MAX_PROMPT_CHARS - 1)
        val selected = Intent(Intent.ACTION_PROCESS_TEXT).putExtra(Intent.EXTRA_PROCESS_TEXT, prefix + "😀 end")
        val request = SelectedTextRequest(checkNotNull(parseSelectedText(selected)), null)
        assertTrue(request.clipped)
        assertEquals(prefix, request.reviewText)
        assertFalse(request.applyAction("Summarize."))
        assertEquals(prefix, request.reviewText)
    }

    @Test fun choosingAnotherActionKeepsEditedSelectionAndDoesNotStackActionPrefixes() {
        val request = SelectedTextRequest("Original", "private-id")
        assertTrue(request.applyAction("Summarize."))
        request.reviewText = "Summarize.\n\nEdited"
        assertTrue(request.applyAction("Extract the tasks."))
        assertTrue(request.applyAction("Extract the tasks."))
        assertEquals("Extract the tasks.\n\nEdited", request.reviewText)
        assertEquals("private-id", request.privateChatId)
    }

    @Test fun anotherSelectionCannotOverwriteTheActiveReview() {
        val request = SelectedTextRequest("Original", "private-id")
        request.reviewText = "Edited"
        request.noteLaterSelection("Original", "private-id")
        assertFalse(request.skippedLaterSelection)
        request.noteLaterSelection("New selection", "private-id")
        assertTrue(request.skippedLaterSelection)
        assertEquals("Edited", request.reviewText)
    }
}
