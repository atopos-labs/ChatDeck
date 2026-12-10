package com.relaychat.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class BookmarkExcerptTest {
    @Test
    fun stripsMarkdownFormattingWhileKeepingReadableLabelsAndCode() {
        val message = """
            ## Field notes

            - **Blue** violet
            - [Garden guide](https://example.com/garden)
            - ~~Old~~ listing

            ```text
            numbered entry
            ```
        """.trimIndent()

        assertEquals("Field notes Blue violet Garden guide Old listing numbered entry", bookmarkExcerpt(message))
    }

    @Test
    fun boundsExcerptWithoutSplittingEmoji() {
        assertEquals("x".repeat(179) + "…", bookmarkExcerpt("x".repeat(179) + "🌱 garden"))
    }
}
