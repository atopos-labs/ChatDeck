package com.relaychat.ui

import com.relaychat.data.ReplySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCodeBlocksTest {
    @Test fun mermaidStreamsAsSourceAndRendersOnlyAfterTheFenceCloses() {
        val diagram = "flowchart LR\nA --> B"
        assertEquals(listOf(MarkdownPart.Code("mermaid", diagram)), splitCodeFences("```mermaid\n$diagram", streaming = true))
        assertEquals(listOf(MarkdownPart.Diagram(diagram)), splitCodeFences("```mermaid\n$diagram\n```\n"))
        assertTrue(canRenderMermaid(diagram))
        assertFalse(canRenderMermaid("%%{init: {}}%%\n$diagram"))
        assertFalse(canRenderMermaid("---\nconfig: {}\n---\n$diagram"))
    }

    @Test fun normalizesMathDelimitersWithoutChangingCurrencyOrInlineCode() {
        val prose = "Cost: $12 or $24. Code: `\$x$`. Math: \$x^2$ and \\(y\\)."
        assertEquals("Cost: $12 or $24. Code: `\$x$`. Math: $\$x^2$$ and $\$y$$.", normalizeReplyMath(prose))
        assertEquals("\n$$\n\\frac{1}{2}\n$$\n", normalizeReplyMath("\\[\\frac{1}{2}\\]"))
        assertFalse(normalizeReplyMath("$$\\includegraphics{secret}$$").startsWith("$$"))
    }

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

    @Test fun stripsOnlyTheOpeningFenceIndentFromEachContentLine() {
        val input = "  ~~~python\r\n  if True:\r\n      print(42)\r\n x = 1\r\n\tpass\r\n~~~"
        assertEquals(
            listOf(MarkdownPart.Code("python", "if True:\n    print(42)\nx = 1\n\tpass")),
            splitCodeFences(input)
        )
    }

    @Test fun removesIndentAfterTheQuoteMarkerWhileStreaming() {
        assertEquals(
            listOf(MarkdownPart.Code("python", "print(42)")),
            splitCodeFences(">   ~~~python\n>   print(42)")
        )
    }

    @Test fun keepsChartDataHiddenUntilTheFenceCloses() {
        val prefix = "Totals fell.\n```chatdeck-chart\n"
        val data = """{"type":"line","title":"Totals","rows":[["Jan",8],["Feb",5]]}"""
        val pending = listOf(MarkdownPart.Prose("Totals fell.\n"), MarkdownPart.PendingChart)
        val complete = listOf(MarkdownPart.Prose("Totals fell.\n"), MarkdownPart.Chart(data))
        assertEquals(pending, splitCodeFences(prefix + data, streaming = true))
        assertEquals(pending, splitCodeFences("$prefix$data\n```", streaming = true))
        assertEquals(complete, splitCodeFences("$prefix$data\n```"))
        assertEquals(complete + MarkdownPart.Prose("After."), splitCodeFences("$prefix$data\n```\nAfter.", streaming = true))
        assertEquals(MarkdownPart.Code("chatdeck-chart", data), splitCodeFences(prefix + data).last())
        assertEquals(listOf(MarkdownPart.Code("chatdeck-chart", data)), splitCodeFences("> ```chatdeck-chart\n> $data\n> ```"))
    }

    @Test fun anchorsCitationsToTheirOriginalOffsetsAroundAChart() {
        val before = "Before.\n"
        val chart = "```chatdeck-chart\ndata\n```\n"
        val after = "After."
        val source = "https://example.com"
        val refs = listOf(
            ReplySource(source, answerEnd = before.length - 1),
            ReplySource(source, answerEnd = before.length + chart.length + after.length)
        )
        assertEquals(
            listOf(MarkdownPart.Prose("Before. [1](<https://example.com>)\n"), MarkdownPart.Chart("data"),
                MarkdownPart.Prose("After. [1](<https://example.com>)")),
            splitCodeFences(before + chart + after, sources = refs)
        )
    }
}
