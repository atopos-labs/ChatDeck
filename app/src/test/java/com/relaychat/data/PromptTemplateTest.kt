package com.relaychat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PromptTemplateTest {
    @Test
    fun findsDistinctVariablesInOrderAndReusesTheirValues() {
        val template = PromptTemplate("Summarize {{topic}} for {{ audience }}. Return to {{topic}}.")

        assertEquals(listOf("topic", "audience"), template.variables)
        assertEquals(
            "Summarize Kotlin for new developers. Return to Kotlin.",
            template.preview(mapOf("topic" to "Kotlin", "audience" to "new developers"), 100)
        )
    }

    @Test
    fun preservesUnfilledMarkersAndUsesEnteredValuesLiterally() {
        val template = PromptTemplate("{{topic}} for {{audience}} in {{language}}")
        val topic = "{{language}}\n\$1\\example"

        assertEquals(
            "$topic for {{audience}} in Kotlin",
            template.preview(mapOf("topic" to topic, "audience" to " ", "language" to "Kotlin"), 100)
        )
    }

    @Test
    fun leavesOrdinaryTextAndOtherBraceSyntaxIntact() {
        val text = "Explain {x}, {{{name}}}, {{two words}}, and {{unfinished"
        val template = PromptTemplate(text)

        assertEquals(emptyList<String>(), template.variables)
        assertEquals(text, template.preview(emptyMap(), text.length))
    }

    @Test
    fun rejectsAnExpansionOverTheLimitIncludingRepeatedValuesAndSurroundingText() {
        val template = PromptTemplate("a{{x}}/{{x}}z")
        val values = mapOf("x" to "123")

        assertEquals(9L, template.expandedLength(values))
        assertEquals("a123/123z", template.preview(values, 9))
        assertNull(template.preview(values, 8))
        assertNull(template.preview(values, 4))
    }
}
