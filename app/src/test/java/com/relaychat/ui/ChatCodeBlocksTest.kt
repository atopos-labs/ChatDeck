package com.relaychat.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatCodeBlocksTest {
    @Test fun separatesFencesAndPreservesProse() {
        assertEquals(listOf(MarkdownPart.Prose("Before\n"), MarkdownPart.Code("kotlin", "val x = 1"), MarkdownPart.Prose("After")), splitCodeFences("Before\n```kotlin\nval x = 1\n```\nAfter"))
    }

    @Test fun supportsStreamingAndLongerFences() {
        assertEquals(listOf(MarkdownPart.Code("", "```\ninside")), splitCodeFences("````\n```\ninside"))
    }

    @Test fun stripsMatchingQuotePrefixes() {
        assertEquals(listOf(MarkdownPart.Code("py", "print(1)")), splitCodeFences("> ```py\n> print(1)\n> ```\n"))
    }
    @Test fun quoteEndingClosesItsFenceAndReprocessesTheLineOutside() {
        assertEquals(
            listOf(MarkdownPart.Code("text", "example"), MarkdownPart.Prose("\nOutside the quote.")),
            splitCodeFences("> ~~~text\n> example\n\nOutside the quote.")
        )
        assertEquals(
            listOf(MarkdownPart.Code("inner", "one"), MarkdownPart.Code("outer", "two")),
            splitCodeFences("> > ~~~inner\n> > one\n> ~~~outer\n> two\n> ~~~")
        )
    }
}
