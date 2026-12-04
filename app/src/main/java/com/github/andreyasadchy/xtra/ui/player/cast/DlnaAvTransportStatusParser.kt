package com.github.andreyasadchy.xtra.ui.player.cast

import java.io.ByteArrayInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

internal data class DlnaPlaybackPosition(
    val positionMs: Long?,
    val durationMs: Long?
)

/** Parses untrusted AVTransport SOAP responses with external XML access disabled. */
internal object DlnaAvTransportStatusParser {

    fun transportState(xml: ByteArray): String? {
        val document = parse(xml) ?: return null
        val value = document.getElementsByTagNameNS("*", "CurrentTransportState")
            .item(0)?.textContent?.trim()?.uppercase()
        return value?.takeIf { it.matches(Regex("[A-Z_]{1,32}")) }
    }

    fun position(xml: ByteArray): DlnaPlaybackPosition? {
        val document = parse(xml) ?: return null
        val position = document.getElementsByTagNameNS("*", "RelTime").item(0)?.textContent
            ?.trim()?.let(::parseTime)
        val duration = document.getElementsByTagNameNS("*", "TrackDuration").item(0)?.textContent
            ?.trim()?.let(::parseTime)
        if (position == null && duration == null) return null
        return DlnaPlaybackPosition(position, duration)
    }

    private fun parse(xml: ByteArray): org.w3c.dom.Document? {
        if (xml.isEmpty() || xml.size > MAX_RESPONSE_BYTES) return null
        return try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isXIncludeAware = false
                isExpandEntityReferences = false
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                // Android XML providers vary in support for JAXP access attributes.
                // Entity expansion and external entity features above remain disabled
                // even when these optional attributes are unavailable.
                runCatching { setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
                runCatching { setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "") }
            }
            factory.newDocumentBuilder().parse(ByteArrayInputStream(xml))
        } catch (_: Exception) {
            null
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
    private val TIME_PATTERN = Regex("(\\d+):([0-5]\\d):([0-5]\\d)(?:\\.(\\d+))?")
}
