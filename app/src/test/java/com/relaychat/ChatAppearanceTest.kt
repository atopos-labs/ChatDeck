package com.relaychat

import com.relaychat.ui.ChatAppearance
import com.relaychat.ui.legacyChatTextSize
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatAppearanceTest {
    @Test
    fun mapsAnExistingPercentageToTheNearestWholeReplySize() {
        assertEquals(14, legacyChatTextSize(0.6f))
        assertEquals(14, legacyChatTextSize(0.8f))
        assertEquals(17, legacyChatTextSize(1f))
        assertEquals(21, legacyChatTextSize(1.25f))
        assertEquals(26, legacyChatTextSize(1.5f))
    }

    @Test
    fun boundsExistingValuesAndUsesTheDefaultForInvalidNumbers() {
        assertEquals(14, legacyChatTextSize(-1f))
        assertEquals(26, legacyChatTextSize(2f))
        assertEquals(ChatAppearance().textSizeSp, legacyChatTextSize(Float.NaN))
    }
}
