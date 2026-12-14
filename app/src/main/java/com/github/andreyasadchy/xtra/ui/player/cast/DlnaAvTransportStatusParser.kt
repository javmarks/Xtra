package com.github.andreyasadchy.xtra.ui.player.cast

import java.io.ByteArrayInputStream
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

internal data class DlnaPlaybackPosition(
    val positionMs: Long?,
    val durationMs: Long?
)

/** Parses untrusted AVTransport SOAP responses with external XML access disabled. */
internal object DlnaAvTransportStatusParser {

    fun transportState(xml: ByteArray): String? {
        val document = parse(xml).document ?: return null
        val value = document.getElementsByTagNameNS("*", "CurrentTransportState")
            .item(0)?.textContent?.trim()?.uppercase()
        return value?.takeIf { it.matches(Regex("[A-Z_]{1,32}")) }
    }

    /**
     * Returns bounded XML structure metadata for diagnostics. Element text, attributes,
     * URLs and signed tokens are deliberately never included.
     */
    fun responseShape(xml: ByteArray): String {
        val attempt = parse(xml)
        val document = attempt.document ?: return attempt.failure
            ?: "unparseable XML (" + xml.size + " bytes)"
        val root = document.documentElement?.let(::elementName) ?: return "empty XML document"
        val names = linkedSetOf<String>()
        val nodes = document.getElementsByTagName("*")
        for (index in 0 until minOf(nodes.length, MAX_DIAGNOSTIC_ELEMENTS)) {
            val node = nodes.item(index) ?: continue
            names += elementName(node)
        }
        return "root=$root; elements=" + names.take(MAX_DIAGNOSTIC_NAMES).joinToString(",")
    }

    private fun elementName(node: org.w3c.dom.Node): String {
        val raw = node.localName ?: node.nodeName.substringAfter(':')
        return raw.take(48).filter { it.isLetterOrDigit() || it == '_' || it == '-' }
            .ifBlank { "unknown" }
    }

    /** Returns safe Sink content-format tokens from ConnectionManager:GetProtocolInfo. */
    fun sinkContentFormats(xml: ByteArray): List<String> {
        val document = parse(xml).document ?: return emptyList()
        val sink = document.getElementsByTagNameNS("*", "Sink").item(0)?.textContent ?: return emptyList()
        val formats = linkedSetOf<String>()
        sink.split(',').take(256).forEach { entry ->
            val fields = entry.trim().split(':', limit = 4)
            if (fields.size != 4) return@forEach
            val format = fields[2].trim().lowercase()
            if (format.isNotEmpty() && format.length <= 96 &&
                format.all { it.isLetterOrDigit() || it in "/.+-_*" }
            ) formats += format
        }
        return formats.take(64)
    }

    fun position(xml: ByteArray): DlnaPlaybackPosition? {
        val document = parse(xml).document ?: return null
        val position = document.getElementsByTagNameNS("*", "RelTime").item(0)?.textContent
            ?.trim()?.let(::parseTime)
        val duration = document.getElementsByTagNameNS("*", "TrackDuration").item(0)?.textContent
            ?.trim()?.let(::parseTime)
        if (position == null && duration == null) return null
        return DlnaPlaybackPosition(position, duration)
    }

    private data class ParseAttempt(
        val document: org.w3c.dom.Document?,
        val failure: String?
    )

    private fun parse(xml: ByteArray): ParseAttempt {
        if (xml.isEmpty()) return ParseAttempt(null, "empty XML response")
        if (xml.size > MAX_RESPONSE_BYTES) return ParseAttempt(null, "XML response exceeds parser limit")
        return try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                // XInclude is disabled by default. Do not call setXIncludeAware(false):
                // some Android XML providers throw UnsupportedOperationException for it.
                isExpandEntityReferences = false
                // Some Android JAXP providers reject standard features with
                // ParserConfigurationException. Apply supported hardening features
                // without making parser construction depend on optional capabilities.
                runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                // Android XML providers vary in support for these optional JAXP attributes.
                runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
                runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "") }
            }
            val builder = factory.newDocumentBuilder().apply {
                // Never resolve external entities, even if this provider does not
                // support one or more of the optional JAXP security features above.
                setEntityResolver { _, _ -> InputSource(StringReader("")) }
                // Suppress the parser's default stderr output.
                setErrorHandler(object : DefaultHandler() {
                    override fun fatalError(exception: SAXParseException) {
                        throw exception
                    }
                })
            }
            ParseAttempt(builder.parse(ByteArrayInputStream(xml)), null)
        } catch (error: SAXParseException) {
            ParseAttempt(null, "unparseable XML (" + xml.size + " bytes; SAX parse error line=" +
                error.lineNumber.coerceAtLeast(0) + ",column=" + error.columnNumber.coerceAtLeast(0) + ")")
        } catch (error: Exception) {
            val category = error.javaClass.simpleName.filter { it.isLetterOrDigit() }
                .take(40).ifBlank { "ParserException" }
            ParseAttempt(null, "unparseable XML (" + xml.size + " bytes; " + category + ")")
        }
    }

    private fun parseTime(value: String): Long? {
        val match = TIME_PATTERN.matchEntire(value) ?: return null
        val hours = match.groupValues[1].toLongOrNull() ?: return null
        val minutes = match.groupValues[2].toLongOrNull() ?: return null
        val seconds = match.groupValues[3].toLongOrNull() ?: return null
        val fraction = match.groupValues[4].take(3).padEnd(3, '0').toLongOrNull() ?: 0L
        if (minutes > 59 || seconds > 59) return null
        return try {
            Math.addExact(
                Math.multiplyExact(Math.addExact(Math.addExact(Math.multiplyExact(hours, 3600L), Math.multiplyExact(minutes, 60L)), seconds), 1000L),
                fraction
            )
        } catch (_: ArithmeticException) {
            null
        }
    }

    private const val MAX_RESPONSE_BYTES = 16 * 1024
    private const val MAX_DIAGNOSTIC_ELEMENTS = 64
    private const val MAX_DIAGNOSTIC_NAMES = 8
    private val TIME_PATTERN = Regex("(\\d+):([0-5]\\d):([0-5]\\d)(?:\\.(\\d+))?")
}
