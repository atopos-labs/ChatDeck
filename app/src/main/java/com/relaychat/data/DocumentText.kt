package com.relaychat.data

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.io.IOException
import java.net.URI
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

    fun extract(file: File, mimeType: String?, name: String = file.name): String {
        if (!file.isFile || !file.canRead()) throw DocumentTextException("Cannot read this document. Please attach it again.")
        if (file.length() > MAX_FILE_BYTES) throw DocumentTextException("This document is too large. Choose a file under 50 MB.")
        val type = when {
            name.endsWith(".pdf", true) || mimeType == "application/pdf" -> "pdf"
            name.endsWith(".docx", true) || mimeType == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            name.endsWith(".pptx", true) || mimeType == "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
            name.endsWith(".epub", true) || mimeType == "application/epub+zip" -> "epub"
            else -> throw DocumentTextException("Unsupported document type. Choose a PDF, DOCX, PPTX, or EPUB file.")
        }
        try {
            val text = if (type == "pdf") pdf(file) else Archive(file).use { archive ->
                when (type) {
                    "docx" -> docx(archive)
                    "pptx" -> pptx(archive)
                    else -> epub(archive)
                }
            }
            if (text.isBlank()) {
                throw DocumentTextException(if (type == "pdf") "No selectable text found in this PDF. It may be scanned; use OCR first." else "No readable text found in this document.")
            }
            return text.trim().take(MAX_TEXT_CHARS)
        } catch (e: DocumentTextException) {
            throw e
        } catch (e: Exception) {
            throw DocumentTextException("Could not read this ${type.uppercase()} file. It may be damaged or password-protected.", e)
        }
    }

    private fun pdf(file: File): String {
        PDDocument.load(file).use { document ->
            if (document.isEncrypted) throw DocumentTextException("This PDF is password-protected. Remove its password and try again.")
            val result = StringBuilder()
            val stripper = PDFTextStripper()
            for (page in 1..minOf(document.numberOfPages, MAX_PARTS)) {
                stripper.startPage = page
                stripper.endPage = page
                appendBounded(result, stripper.getText(document))
                if (result.length >= MAX_TEXT_CHARS) break
            }
            return result.toString()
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
        override fun close() = zip.close()
    }

    private fun docx(zip: Archive): String {
        val doc = zip.xml("word/document.xml")
        val paragraphs = doc.getElementsByTagNameNS("*", "p")
        val result = StringBuilder()
        for (i in 0 until paragraphs.length) {
            val paragraph = paragraphs.item(i)
            if (paragraph.namespaceURI !in wordNamespaces) continue
            val children = paragraph.childNodes
            for (j in 0 until children.length) appendWordText(result, children.item(j))
            appendBounded(result, "\n")
            if (result.length >= MAX_TEXT_CHARS) break
        }
        return result.toString()
    }

    private fun appendWordText(out: StringBuilder, node: Node) {
        if (out.length >= MAX_TEXT_CHARS || node !is Element) return
        if (node.namespaceURI in wordNamespaces) {
            when (node.localName) {
                "p", "pPr", "rPr" -> return
                "t" -> return appendBounded(out, node.textContent)
                "tab", "ptab" -> return appendBounded(out, "\t")
                "br", "cr" -> return appendBounded(out, "\n")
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
        val result = StringBuilder()
        for ((index, slideId) in slides.withIndex()) {
            val id = relationshipNamespaces.firstNotNullOfOrNull { namespace ->
                slideId.getAttributeNS(namespace, "id").takeIf(String::isNotEmpty)
            }
            val target = relationships[id] ?: throw DocumentTextException("This presentation has a missing slide.")
            val slide = zip.xml(resolve("ppt/presentation.xml", target))
            val slideText = StringBuilder()
            appendDrawingText(slideText, slide.documentElement)
            if (slideText.isNotBlank()) {
                appendBounded(result, "Slide ${index + 1}:\n")
                appendBounded(result, slideText.toString())
            }
            if (result.length >= MAX_TEXT_CHARS) break
        }
        return result.toString()
    }

    private fun appendDrawingText(out: StringBuilder, node: Node, inParagraph: Boolean = false) {
        if (out.length >= MAX_TEXT_CHARS || node !is Element) return
        val drawingElement = node.namespaceURI in drawingNamespaces
        if (drawingElement) {
            when (node.localName) {
                "pPr", "rPr", "endParaRPr" -> return
                "t" -> {
                    appendBounded(out, node.textContent)
                    if (!inParagraph) appendBounded(out, "\n")
                    return
                }
                "br" -> return appendBounded(out, "\n")
            }
        }
        val paragraph = drawingElement && node.localName == "p"
        val children = node.childNodes
        for (i in 0 until children.length) appendDrawingText(out, children.item(i), inParagraph || paragraph)
        if (paragraph) appendBounded(out, "\n")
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
        val result = StringBuilder()
        for (i in 0 until refs.length) {
            val ref = refs.item(i) as Element
            if (ref.getAttribute("linear") == "no") continue
            val href = manifest[ref.getAttribute("idref")] ?: throw DocumentTextException("This EPUB has a missing section.")
            val chapter = zip.xml(resolve(packagePath, href))
            val bodies = chapter.getElementsByTagNameNS("*", "body")
            if (bodies.length > 0) appendNodeText(result, bodies.item(0))
            appendBounded(result, "\n\n")
            if (result.length >= MAX_TEXT_CHARS) break
        }
        return result.toString()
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

    private fun appendNodeText(out: StringBuilder, node: Node) {
        if (out.length >= MAX_TEXT_CHARS) return
        if (node.nodeType == Node.TEXT_NODE) appendBounded(out, node.nodeValue ?: "")
        else if (node.nodeType == Node.ELEMENT_NODE && node.localName !in setOf("script", "style")) {
            val children = node.childNodes
            for (i in 0 until children.length) appendNodeText(out, children.item(i))
            if (node.localName in setOf("p", "div", "li", "br", "h1", "h2", "h3", "h4", "h5", "h6")) appendBounded(out, "\n")
        }
    }

    private fun appendBounded(out: StringBuilder, text: String) {
        val remaining = MAX_TEXT_CHARS - out.length
        if (remaining > 0) out.append(text, 0, minOf(text.length, remaining))
    }
}
