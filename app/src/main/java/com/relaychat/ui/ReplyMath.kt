package com.relaychat.ui

// Keep literal code spans and escaped currency intact while accepting the delimiters used by chat models.
private val mathToken = Regex(
    "(`+)([\\s\\S]*?)\\1" +
        "|(?<!\\\\)\\\\\\[([\\s\\S]*?)\\\\\\]" +
        "|(?<!\\\\)\\\\\\(([^\\n]*?)\\\\\\)" +
        "|(?<![\\\\$])\\$\\$([^$`]*?)\\$\\$(?!\\$)" +
        "|(?<![\\\\$])\\$(?![\\s$])([^$`\\r\\n]+?)(?<!\\s)\\$(?![\\d$])"
)
private val disabledMathCommands = Regex(
    """\\(?:def|gdef|xdef|edef|let|newcommand|renewcommand|providecommand|includegraphics|include|input|write|read|openin|openout|usepackage|special|catcode|csname|loop|repeat|rule|raisebox|scalebox|resizebox)\b""",
    RegexOption.IGNORE_CASE
)
private const val DOUBLE_DOLLAR = "$$"

internal fun normalizeReplyMath(markdown: String): String = mathToken.replace(markdown) { match ->
    if (match.groups[1] != null) return@replace match.value
    val formula = (3..6).firstNotNullOf { match.groups[it]?.value }.trim()
    if (formula.isEmpty() || formula.length > 1_500 || formula.count { it == '{' } > 100 ||
        '`' in formula || disabledMathCommands.containsMatchIn(formula)) {
        return@replace match.value.replace("$", "\\$")
    }
    val standalone = (match.range.first == 0 || markdown[match.range.first - 1] == '\n') &&
        (match.range.last == markdown.lastIndex || markdown[match.range.last + 1] in "\r\n")
    if (match.groups[3] != null || match.groups[5] != null && (standalone || '\n' in formula)) {
        "\n$DOUBLE_DOLLAR\n$formula\n$DOUBLE_DOLLAR\n"
    } else "$DOUBLE_DOLLAR$formula$DOUBLE_DOLLAR"
}
