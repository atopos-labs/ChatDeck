package com.relaychat.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

internal sealed interface MarkdownPart {
    data class Prose(val text: String) : MarkdownPart
    data class Code(val language: String, val code: String) : MarkdownPart
}

private val markdownLines = Regex("[^\\n]*\\n|[^\\n]+$")
private val codeFence = Regex("^( {0,3})((?:`{3,}|~{3,}))(.*)$")
private val quoteMarker = Regex("^ {0,3}> ?")

// Keep line endings and non-code text intact for Markwon. A streaming, unclosed fence
// is deliberately rendered as code, so it does not flash back to prose while arriving.
internal fun splitCodeFences(text: String): List<MarkdownPart> {
    val parts = mutableListOf<MarkdownPart>()
    val prose = StringBuilder()
    val code = StringBuilder()
    var fenceChar: Char? = null
    var fenceLength = 0
    var fenceIndent = 0
    var language = ""
    var quoteDepth = 0
    fun unquote(line: String, maximum: Int = Int.MAX_VALUE): Pair<String, Int> {
        var rest = line
        var depth = 0
        while (depth < maximum) {
            val match = quoteMarker.find(rest) ?: break
            rest = rest.substring(match.range.last + 1)
            depth++
        }
        return rest to depth
    }
    fun flushProse() {
        if (prose.isNotEmpty()) { parts.add(MarkdownPart.Prose(prose.toString())); prose.clear() }
    }
    fun finishCode() {
        parts.add(MarkdownPart.Code(language, code.toString().removeSuffix("\n")))
        code.clear()
        fenceChar = null
    }
    for (match in markdownLines.findAll(text)) {
        val line = match.value
        val content = line.removeSuffix("\n").removeSuffix("\r")
        val (candidate, depth) = unquote(content, if (fenceChar == null) Int.MAX_VALUE else quoteDepth)
        // A block quote ending also ends the fenced block inside it.
        if (fenceChar != null && depth < quoteDepth) finishCode()
        if (fenceChar == null) {
            val opening = codeFence.matchEntire(candidate)
            val marker = opening?.groupValues?.get(2)
            val info = opening?.groupValues?.get(3)?.trim().orEmpty()
            if (marker != null && !(marker[0] == '`' && '`' in info)) {
                flushProse()
                fenceChar = marker[0]
                fenceLength = marker.length
                fenceIndent = opening.groupValues[1].length
                language = info.substringBefore(' ').substringBefore('\t')
                quoteDepth = depth
            } else prose.append(line)
        } else {
            val trimmed = candidate.trimStart(' ')
            val indent = candidate.length - trimmed.length
            val count = trimmed.takeWhile { it == fenceChar }.length
            if (indent <= 3 && count >= fenceLength && trimmed.drop(count).isBlank()) {
                finishCode()
            } else {
                code.append(candidate, minOf(indent, fenceIndent), candidate.length)
                if (line.endsWith('\n')) code.append('\n')
            }
        }
    }
    if (fenceChar != null) finishCode()
    flushProse()
    return parts
}

@Composable
internal fun MarkdownWithCodeBlocks(text: String, textSizeSp: Int, markdown: @Composable (String) -> Unit) {
    val parts = remember(text) { splitCodeFences(text) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parts.forEach { part ->
            when (part) {
                is MarkdownPart.Prose -> markdown(part.text)
                is MarkdownPart.Code -> ChatCodeBlock(part, textSizeSp)
            }
        }
    }
}

@Composable
private fun ChatCodeBlock(part: MarkdownPart.Code, textSizeSp: Int) {
    var wrapped by remember { mutableStateOf(false) }
    var collapsed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val codeStyle = chatContentStyle(textSizeSp, FontFamily.Monospace)
    Surface(shape = RoundedCornerShape(8.dp), color = colors.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(part.language.ifBlank { "Code" }, Modifier.weight(1f).padding(vertical = 12.dp), style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = { wrapped = !wrapped }) { Text(if (wrapped) "No wrap" else "Wrap") }
                TextButton(onClick = { collapsed = !collapsed }) { Text(if (collapsed) "Expand" else "Collapse") }
            }
            if (!collapsed) {
                val lines = remember(part.code) { part.code.split('\n') }
                val scroll = rememberScrollState()
                val contentModifier = if (wrapped) Modifier.fillMaxWidth() else Modifier.horizontalScroll(scroll)
                SelectionContainer {
                    Column(contentModifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                        lines.forEachIndexed { index, line ->
                            Row {
                                Text("${index + 1}".padStart(lines.size.toString().length), color = colors.onSurfaceVariant, style = codeStyle)
                                Spacer(Modifier.width(12.dp))
                                Text(highlightCode(line, part.language, colors.primary, colors.tertiary, colors.onSurfaceVariant), style = codeStyle, softWrap = wrapped)
                            }
                        }
                    }
                }
            }
        }
    }
}

// Lightweight, conservative highlighting; unknown languages remain plain text.
private val supportedCodeLanguages = setOf(
    "kotlin", "kt", "java", "javascript", "js", "typescript", "ts", "python", "py", "json", "c", "cpp",
    "c++", "csharp", "cs", "go", "rust", "rs", "swift", "bash", "sh"
)
private val highlightedTokens = Regex("//.*|#.*|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|\\b(?:class|interface|fun|val|var|let|const|function|def|return|if|else|for|while|in|import|from|package|public|private|static|void|new|this|true|false|null|None|async|await|try|catch|throw|struct|enum|fn|use|pub|impl)\\b")

private fun highlightCode(line: String, language: String, keyword: Color, string: Color, comment: Color) = buildAnnotatedString {
    append(line)
    if (language.lowercase() in supportedCodeLanguages) {
        highlightedTokens.findAll(line).forEach { match ->
            val value = match.value
            val color = when { value.startsWith("//") || value.startsWith("#") -> comment; value.startsWith('"') || value.startsWith('\'') -> string; else -> keyword }
            addStyle(SpanStyle(color = color), match.range.first, match.range.last + 1)
        }
    }
}
