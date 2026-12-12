package com.relaychat.data

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.io.IOException
import java.io.Writer
import java.net.URI
import java.util.TreeMap
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.kxml2.io.KXmlParser
import org.xmlpull.v1.XmlPullParser

/** User-facing failure while reading an attachment. */
class DocumentTextException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Extracts bounded text for an attachment. Call off the main thread. PDFBox must be initialized first. */
object DocumentText {
    const val MAX_TEXT_CHARS = 100_000
    private const val MAX_FILE_BYTES = 50L * 1024 * 1024
    private const val MAX_XML_BYTES = 8 * 1024 * 1024
    private const val MAX_TOTAL_XML_BYTES = 32 * 1024 * 1024
    private const val MAX_ENTRIES = 2000
    private const val MAX_PARTS = 500
    private const val MAX_TABLE_COLSPAN = 1000
    private val cellWhitespace = Regex("\\s+")
    private val wordNamespaces = setOf(
        "http://schemas.openxmlformats.org/wordprocessingml/2006/main",
        "http://purl.oclc.org/ooxml/wordprocessingml/main"
    )
    private val presentationNamespaces = setOf(
        "http://schemas.openxmlformats.org/presentationml/2006/main",
        "http://purl.oclc.org/ooxml/presentationml/main"
    )
    private val drawingNamespaces = setOf(
        "http://schemas.openxmlformats.org/drawingml/2006/main",
        "http://purl.oclc.org/ooxml/drawingml/main"
    )
    private val relationshipNamespaces = listOf(
        "http://schemas.openxmlformats.org/officeDocument/2006/relationships",
        "http://purl.oclc.org/ooxml/officeDocument/relationships"
    )

    fun extract(file: File, mimeType: String?, name: String = file.name, scanPdf: ((File) -> String)? = null): String {
        if (!file.isFile || !file.canRead()) throw DocumentTextException("Cannot read this document. Please attach it again.")
        if (file.length() > MAX_FILE_BYTES) throw DocumentTextException("This document is too large. Choose a file under 50 MB.")
        val type = when {
            name.endsWith(".pdf", true) || mimeType == "application/pdf" -> "pdf"
            name.endsWith(".docx", true) || mimeType == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            name.endsWith(".pptx", true) || mimeType == "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
            name.endsWith(".xlsx", true) || mimeType == "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
            name.endsWith(".epub", true) || mimeType == "application/epub+zip" -> "epub"
            else -> throw DocumentTextException("Unsupported document type. Choose a PDF, DOCX, PPTX, XLSX, or EPUB file.")
        }
        try {
            val text = if (type == "pdf") pdf(file).ifBlank { scanPdf?.invoke(file).orEmpty() } else Archive(file).use { archive ->
                when (type) {
                    "docx" -> docx(archive)
                    "pptx" -> pptx(archive)
                    "xlsx" -> xlsx(archive)
                    else -> epub(archive)
                }
            }
            if (text.isBlank()) {
                throw DocumentTextException(if (type == "pdf" && scanPdf == null) "No selectable text found in this PDF. It may be scanned." else "No readable text found in this document.")
            }
            return text
        } catch (e: DocumentTextException) {
            throw e
        } catch (e: Exception) {
            throw DocumentTextException("Could not read this ${type.uppercase()} file. It may be damaged or password-protected.", e)
        }
    }

    private fun pdf(file: File): String {
        // PDFBox attempts certificate decryption before it exposes isEncrypted. The optional
        // CMS handler is not bundled, so handle its absence just like other encrypted PDFs.
        val loaded = try {
            PDDocument.load(file)
        } catch (missing: NoClassDefFoundError) {
            val name = missing.message.orEmpty().replace('.', '/')
            if ("org/bouncycastle/cms/" !in name && "org/bouncycastle/cert/" !in name) throw missing
            throw DocumentTextException("This PDF is certificate-protected. Choose an unencrypted copy.", missing)
        }
        loaded.use { document ->
            if (document.isEncrypted) throw DocumentTextException("This PDF is password-protected. Remove its password and try again.")
            if (document.numberOfPages > MAX_PARTS) {
                throw DocumentTextException("This PDF has more than $MAX_PARTS pages. Split it into smaller files and try again.")
            }
            val result = ExtractedText()
            PDFTextStripper().writeText(document, result)
            return result.text()
        }
    }

    private class Archive(file: File) : AutoCloseable {
        private val zip = ZipFile(file)
        private var total = 0
        init {
            if (zip.size() > MAX_ENTRIES) {
                zip.close()
                throw DocumentTextException("This document contains too many files to read safely.")
            }
        }
        fun xml(path: String): Document {
            val entry = zip.getEntry(path) ?: throw DocumentTextException("This document is missing required content: $path")
            if (entry.isDirectory || entry.size > MAX_XML_BYTES) throw DocumentTextException("This document contains content that is too large to read safely.")
            val bytes = zip.getInputStream(entry).use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (output.size() + count > MAX_XML_BYTES || total > MAX_TOTAL_XML_BYTES) throw DocumentTextException("This document contains content that is too large to read safely.")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            // KXmlParser does not process DTDs or fetch external entities with this
            // default configuration. Construct the DOM ourselves so no platform XML parser
            // ever sees untrusted input.
            val parser = KXmlParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(bytes.inputStream(), null)
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
            var parent: Node = document
            var depth = 0
            var nodes = 0
            while (true) {
                when (parser.nextToken()) {
                    XmlPullParser.END_DOCUMENT -> break
                    XmlPullParser.DOCDECL -> if (parser.text.contains('[')) {
                        throw DocumentTextException("This document contains unsupported XML entity declarations.")
                    }
                    XmlPullParser.START_TAG -> {
                        depth++
                        if (depth > 128 || ++nodes > 100_000) throw DocumentTextException("This document is too complex to read safely.")
                        val prefix = parser.prefix
                        val qualified = if (prefix.isNullOrEmpty()) parser.name else "$prefix:${parser.name}"
                        val element = document.createElementNS(parser.namespace?.ifEmpty { null }, qualified)
                        for (i in 0 until parser.attributeCount) {
                            val attrPrefix = parser.getAttributePrefix(i)
                            val attrName = if (attrPrefix.isNullOrEmpty()) parser.getAttributeName(i) else "$attrPrefix:${parser.getAttributeName(i)}"
                            element.setAttributeNS(parser.getAttributeNamespace(i)?.ifEmpty { null }, attrName, parser.getAttributeValue(i))
                        }
                        parent.appendChild(element)
                        parent = element
                    }
                    XmlPullParser.END_TAG -> { parent = parent.parentNode; depth-- }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.IGNORABLE_WHITESPACE -> {
                        if (parent !== document) {
                            if (++nodes > 100_000) throw DocumentTextException("This document is too complex to read safely.")
                            parent.appendChild(document.createTextNode(parser.text))
                        }
                    }
                    XmlPullParser.ENTITY_REF -> {
                        val value = when (parser.name) {
                            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
                            else -> if (parser.name.startsWith("#")) parser.text else null
                        } ?: throw DocumentTextException("This document contains an unsupported XML entity.")
                        if (++nodes > 100_000) throw DocumentTextException("This document is too complex to read safely.")
                        parent.appendChild(document.createTextNode(value))
                    }
                }
            }
            return document
        }
        fun contains(path: String) = zip.getEntry(path) != null
        override fun close() = zip.close()
    }

    private fun docx(zip: Archive): String {
        val doc = zip.xml("word/document.xml")
        val paragraphs = doc.getElementsByTagNameNS("*", "p")
        val result = ExtractedText()
        for (i in 0 until paragraphs.length) {
            val paragraph = paragraphs.item(i)
            if (paragraph.namespaceURI !in wordNamespaces) continue
            val children = paragraph.childNodes
            for (j in 0 until children.length) appendWordText(result, children.item(j))
            result.appendText("\n")
        }
        return result.text()
    }

    private fun appendWordText(out: ExtractedText, node: Node) {
        if (node !is Element) return
        if (node.namespaceURI in wordNamespaces) {
            when (node.localName) {
                "p", "pPr", "rPr" -> return
                "t" -> return out.appendText(node.textContent)
                "tab", "ptab" -> return out.appendText("\t")
                "br", "cr" -> return out.appendText("\n")
            }
        }
        val children = node.childNodes
        for (i in 0 until children.length) appendWordText(out, children.item(i))
    }

    private fun pptx(zip: Archive): String {
        val presentation = zip.xml("ppt/presentation.xml")
        val relationships = relationships(zip.xml("ppt/_rels/presentation.xml.rels"))
        val slideIds = presentation.getElementsByTagNameNS("*", "sldId")
        val slides = (0 until slideIds.length).mapNotNull { index ->
            (slideIds.item(index) as Element).takeIf { it.namespaceURI in presentationNamespaces }
        }
        if (slides.size > MAX_PARTS) throw DocumentTextException("This presentation has too many slides to read safely.")
        val result = ExtractedText()
        for ((index, slideId) in slides.withIndex()) {
            val id = relationshipNamespaces.firstNotNullOfOrNull { namespace ->
                slideId.getAttributeNS(namespace, "id").takeIf(String::isNotEmpty)
            }
            val target = relationships[id] ?: throw DocumentTextException("This presentation has a missing slide.")
            val slide = zip.xml(resolve("ppt/presentation.xml", target))
            val slideText = ExtractedText(trimLeading = false)
            appendDrawingText(slideText, slide.documentElement)
            if (slideText.hasText) {
                result.appendText("Slide ${index + 1}:\n")
                result.appendText(slideText.bufferedText())
            }
        }
        return result.text()
    }

    private fun appendDrawingText(out: ExtractedText, node: Node, inParagraph: Boolean = false) {
        if (node !is Element) return
        val drawingElement = node.namespaceURI in drawingNamespaces
        if (drawingElement) {
            when (node.localName) {
                "pPr", "rPr", "endParaRPr" -> return
                "t" -> {
                    out.appendText(node.textContent)
                    if (!inParagraph) out.appendText("\n")
                    return
                }
                "br" -> return out.appendText("\n")
            }
        }
        val paragraph = drawingElement && node.localName == "p"
        val children = node.childNodes
        for (i in 0 until children.length) appendDrawingText(out, children.item(i), inParagraph || paragraph)
        if (paragraph) out.appendText("\n")
    }

    private fun xlsx(zip: Archive): String {
        fun Node.elements(name: String): Sequence<Element> {
            val children = (this as Element).getElementsByTagNameNS("*", name)
            return (0 until children.length).asSequence().map { children.item(it) as Element }
        }
        fun Element.spreadsheetText() = elements("t").joinToString("") { it.textContent }
        val workbookPath = "xl/workbook.xml"
        val workbook = zip.xml(workbookPath).documentElement
        val references = relationships(zip.xml("xl/_rels/workbook.xml.rels"))
        val strings = if (zip.contains("xl/sharedStrings.xml")) {
            zip.xml("xl/sharedStrings.xml").documentElement.elements("si").map { it.spreadsheetText() }.toList()
        } else emptyList()
        val sheets = workbook.elements("sheet").toList()
        if (sheets.size > MAX_PARTS) throw DocumentTextException("This workbook has too many sheets to read safely.")
        val output = ExtractedText()
        for (sheet in sheets) {
            val id = relationshipNamespaces.firstNotNullOfOrNull { sheet.getAttributeNS(it, "id").takeIf(String::isNotEmpty) }
            val target = references[id] ?: throw DocumentTextException("This workbook has a missing worksheet.")
            val data = zip.xml(resolve(workbookPath, target)).documentElement
            val rows = data.elements("row").iterator()
            if (!rows.hasNext()) continue
            output.appendText("Sheet: ${sheet.getAttribute("name")}\n")
            for (row in rows) {
                var first = true
                for (cell in row.elements("c")) {
                    val raw = cell.elements("v").firstOrNull()?.textContent
                    val value = when (cell.getAttribute("t")) {
                        "s" -> raw?.toIntOrNull()?.let(strings::getOrNull)
                        "inlineStr" -> cell.spreadsheetText()
                        "b" -> raw?.let { if (it == "1") "TRUE" else "FALSE" }
                        else -> raw ?: cell.elements("f").firstOrNull()?.textContent?.let { "=$it" }
                    }?.replace(cellWhitespace, " ")?.trim().orEmpty()
                    if (value.isEmpty()) continue
                    if (!first) output.appendText("\t")
                    val coordinate = cell.getAttribute("r")
                    if (coordinate.isNotBlank()) output.appendText("$coordinate: ")
                    output.appendText(value)
                    first = false
                }
                if (!first) output.appendText("\n")
            }
            output.appendText("\n")
        }
        return output.text()
    }

    private fun epub(zip: Archive): String {
        val container = zip.xml("META-INF/container.xml")
        val roots = container.getElementsByTagNameNS("*", "rootfile")
        if (roots.length == 0) throw DocumentTextException("This EPUB has no reading order.")
        val packagePath = (roots.item(0) as Element).getAttribute("full-path")
        val opf = zip.xml(packagePath)
        val manifest = mutableMapOf<String, String>()
        val items = opf.getElementsByTagNameNS("*", "item")
        for (i in 0 until items.length) {
            val item = items.item(i) as Element
            manifest[item.getAttribute("id")] = item.getAttribute("href")
        }
        val refs = opf.getElementsByTagNameNS("*", "itemref")
        if (refs.length > MAX_PARTS) throw DocumentTextException("This EPUB has too many sections to read safely.")
        val result = ExtractedText()
        for (i in 0 until refs.length) {
            val ref = refs.item(i) as Element
            if (ref.getAttribute("linear") == "no") continue
            val href = manifest[ref.getAttribute("idref")] ?: throw DocumentTextException("This EPUB has a missing section.")
            val chapter = zip.xml(resolve(packagePath, href))
            val bodies = chapter.getElementsByTagNameNS("*", "body")
            if (bodies.length > 0) appendNodeText(result, bodies.item(0))
            result.appendText("\n\n")
        }
        return result.text()
    }

    private fun relationships(doc: Document): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val nodes = doc.getElementsByTagNameNS("*", "Relationship")
        for (i in 0 until nodes.length) {
            val node = nodes.item(i) as Element
            if (node.getAttribute("TargetMode") != "External") result[node.getAttribute("Id")] = node.getAttribute("Target")
        }
        return result
    }

    private fun resolve(base: String, target: String): String {
        val uri = URI(target)
        if (uri.isAbsolute || uri.rawAuthority != null) throw DocumentTextException("This document contains an invalid content path.")
        val resolved = URI("/" + base).resolve(uri).normalize().path.removePrefix("/")
        if (resolved.isBlank() || resolved.startsWith("../")) throw DocumentTextException("This document contains an invalid content path.")
        return resolved
    }

    private fun appendNodeText(out: ExtractedText, node: Node) {
        when {
            node.nodeType == Node.TEXT_NODE -> out.appendText(node.nodeValue.orEmpty())
            node !is Element || node.localName in setOf("script", "style") -> return
            node.localName == "table" -> appendTable(out, node)
            else -> {
                val children = node.childNodes
                for (i in 0 until children.length) appendNodeText(out, children.item(i))
                if (node.localName in setOf("p", "div", "li", "br", "h1", "h2", "h3", "h4", "h5", "h6")) {
                    out.appendText("\n")
                }
            }
        }
    }

    private fun appendTable(out: ExtractedText, table: Element) {
        out.appendText("\n")
        val directRows = mutableListOf<Element>()
        for (child in table.childElements()) {
            if (child.localName == "tr") {
                directRows += child
                continue
            }
            if (directRows.isNotEmpty()) {
                appendTableRows(out, directRows)
                directRows.clear()
            }
            when (child.localName) {
                "caption" -> {
                    appendNodeText(out, child)
                    out.appendText("\n")
                }
                "thead", "tbody", "tfoot" -> appendTableRows(out, child.childElements().filter { it.localName == "tr" })
            }
        }
        appendTableRows(out, directRows)
    }

    private fun appendTableRows(out: ExtractedText, rows: List<Element>) {
        val occupiedUntil = TreeMap<Int, Int>()
        for ((rowIndex, row) in rows.withIndex()) {
            occupiedUntil.entries.removeAll { it.value <= rowIndex }
            var column = 0
            out.appendText("|")
            for (cell in row.childElements()) {
                if (cell.localName != "td" && cell.localName != "th") continue
                val width = cell.getAttribute("colspan").toIntOrNull()?.coerceIn(1, MAX_TABLE_COLSPAN) ?: 1
                // HTML rowspan=0 fills the rest of the current row group.
                val height = when (val span = cell.getAttribute("rowspan").toIntOrNull()) {
                    0 -> rows.size - rowIndex
                    null -> 1
                    else -> span.coerceIn(1, rows.size - rowIndex)
                }
                while (true) {
                    val blocked = occupiedUntil.ceilingKey(column) ?: break
                    if (blocked >= column + width) break
                    repeat(blocked - column + 1) { out.appendText(" |") }
                    column = blocked + 1
                }
                val text = ExtractedText()
                appendNodeText(text, cell)
                out.appendText(" ")
                out.appendText(text.text().replace(cellWhitespace, " ").replace("|", "\\|"))
                out.appendText(" |")
                repeat(width - 1) { out.appendText(" |") }
                if (height > 1) {
                    for (index in column until column + width) occupiedUntil[index] = rowIndex + height
                }
                column += width
            }
            val lastOccupied = occupiedUntil.lastEntry()?.key ?: -1
            repeat((lastOccupied - column + 1).coerceAtLeast(0)) { out.appendText(" |") }
            out.appendText("\n")
        }
    }

    private fun Element.childElements(): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    private class ExtractedText(private val trimLeading: Boolean = true) : Writer() {
        private val buffer = StringBuilder()
        private var contentEnd = 0
        val hasText: Boolean get() = contentEnd > 0

        fun text(): String = buffer.substring(0, contentEnd)

        fun bufferedText(): String = buffer.toString()

        fun appendText(text: CharSequence) {
            text.forEach(::appendCharacter)
        }

        private fun appendCharacter(character: Char) {
            val whitespace = character.isWhitespace()
            if (whitespace && trimLeading && buffer.isEmpty()) return
            if (buffer.length == MAX_TEXT_CHARS) {
                // Whitespace past the limit is harmless only if it stays at the end.
                if (whitespace) return
                throw DocumentTextException(
                    "This document exceeds the $MAX_TEXT_CHARS-character text limit. Split it into smaller files and try again."
                )
            }
            buffer.append(character)
            if (!whitespace) contentEnd = buffer.length
        }

        override fun write(chars: CharArray, offset: Int, length: Int) {
            for (i in offset until offset + length) appendCharacter(chars[i])
        }

        override fun flush() = Unit

        override fun close() = Unit
    }
}
