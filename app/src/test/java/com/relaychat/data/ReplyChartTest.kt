package com.relaychat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class ReplyChartTest {
    private val chart = """
        {"type":"bar","title":"Cash flow","unit":"USD","rows":[["Jan",-12.25],["Feb",18.1234567890123456789]]}
    """.trimIndent()

    @Test fun chartKeepsUnitAndExactPositiveAndNegativeValues() {
        val result = requireNotNull(parseReplyChart(chart))
        assertEquals(ReplyChartType.BAR, result.type)
        assertEquals("USD", result.unit)
        assertEquals(listOf("Jan", "Feb"), result.points.map { it.label })
        assertEquals(listOf("-12.25", "18.1234567890123456789"), result.points.map { it.value.toPlainString() })
        assertEquals(ReplyChartType.LINE, parseReplyChart(chart.replace("bar", "line"))?.type)
    }

    @Test fun invalidAndOversizedDataDoesNotRender() {
        val many = (1..25).joinToString(",") { """["P$it",$it]""" }
        for (input in listOf(
            chart.dropLast(1),
            "$chart {}",
            chart.replace("\"bar\"", "\"pie\""),
            chart.replace("-12.25", "\"12.25\""),
            chart.replace("-12.25", "1e999999"),
            chart.replace("-12.25", "[1]"),
            """{"type":"bar","title":"Long series","rows":[$many]}""",
            chart + " ".repeat(9000)
        )) assertNull(parseReplyChart(input))
    }

    @Test fun formattingHintChangesOnlyTheOutgoingUserTurnForTextModels() {
        val text = ChatModel(Provider.OPENAI, "text", "Text")
        val imageOnly = text.copy(settings = ModelSettings(inputModalities = setOf(ModelModality.IMAGE)))
        val imageOutput = text.copy(settings = ModelSettings(outputModalities = setOf(ModelModality.IMAGE)))
        assertNull(imageOnly.replyChartHint)
        assertNull(imageOutput.replyChartHint)
        val photo = AttachmentInput("image/jpeg", "aW1hZ2U=")
        val turns = listOf(ChatTurn(Role.ASSISTANT, "Earlier reply"), ChatTurn(Role.USER, "Compare", listOf(photo)))
        val formatted = turns.withReplyChartHint(requireNotNull(text.replyChartHint))
        assertEquals("Compare", turns.last().text)
        assertEquals(turns.first(), formatted.first())
        assertEquals(listOf(photo), formatted.last().attachments)
        assertTrue(formatted.last().text.contains("```chatdeck-chart"))
        assertTrue(formatted.last().text.endsWith("\n\nCompare"))
    }
}
