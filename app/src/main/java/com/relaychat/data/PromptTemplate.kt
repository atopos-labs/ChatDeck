package com.relaychat.data

private val placeholder = Regex("""(?<!\{)\{\{[ \t]*([\p{L}_][\p{L}\p{M}\p{N}_-]*)[ \t]*\}\}(?!\})""")

internal class PromptTemplate(private val text: String) {
    private val matches = placeholder.findAll(text).toList()
    val variables = matches.map { it.groupValues[1] }.distinct()

    fun expandedLength(values: Map<String, String>): Long = text.length.toLong() + matches.sumOf { match ->
        val value = values[match.groupValues[1]]
        (value?.takeIf { it.isNotBlank() }?.length?.minus(match.value.length) ?: 0).toLong()
    }

    // Keep empty fields visible in the preview and insert values without parsing them again.
    fun preview(values: Map<String, String>, maxLength: Int): String? = buildString {
        var start = 0
        for (match in matches) {
            val value = values[match.groupValues[1]]?.takeIf { it.isNotBlank() } ?: match.value
            val before = match.range.first
            if (before - start > maxLength - length - value.length) return null
            append(text, start, before)
            append(value)
            start = match.range.last + 1
        }
        if (text.length - start > maxLength - length) return null
        append(text, start, text.length)
    }
}
