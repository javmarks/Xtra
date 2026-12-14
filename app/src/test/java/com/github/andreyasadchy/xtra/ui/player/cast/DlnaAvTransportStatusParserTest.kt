package com.github.andreyasadchy.xtra.ui.player.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class DlnaAvTransportStatusParserTest {

    @Test
    fun readsTransportStateFromNamespacedSoapResponse() {
        val xml = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:GetTransportInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><CurrentTransportState>PLAYING</CurrentTransportState></u:GetTransportInfoResponse></s:Body></s:Envelope>"""
        assertEquals("PLAYING", DlnaAvTransportStatusParser.transportState(xml.toByteArray()))
    }

    @Test
    fun readsSafeSinkMimeTypesFromConnectionManagerProtocolInfo() {
        val xml = """<root><Source></Source><Sink>http-get:*:video/mp4:* , http-get:*:video/mp2t:* , http-get:*:application/vnd.apple.mpegurl:*</Sink></root>"""
        assertEquals(
            listOf("video/mp4", "video/mp2t", "application/vnd.apple.mpegurl"),
            DlnaAvTransportStatusParser.sinkContentFormats(xml.toByteArray())
        )
    }

    @Test
    fun readsPositionAndDurationIncludingFractionalSeconds() {
        val xml = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:GetPositionInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><TrackDuration>01:02:03</TrackDuration><RelTime>00:00:12.345</RelTime></u:GetPositionInfoResponse></s:Body></s:Envelope>"""
        assertEquals(DlnaPlaybackPosition(12_345L, 3_723_000L), DlnaAvTransportStatusParser.position(xml.toByteArray()))
    }

    @Test
    fun rejectsDoctypeAndExternalEntityPayloads() {
        val xml = """<!DOCTYPE foo [<!ENTITY x SYSTEM "file:///etc/passwd">]><foo>&x;</foo>"""
        assertNull(DlnaAvTransportStatusParser.transportState(xml.toByteArray()))
    }

    @Test
    fun rejectsMalformedTimeAndStateValues() {
        val state = """<root><CurrentTransportState>PLAYING<script></CurrentTransportState></root>"""
        val position = """<root><RelTime>99:99:99</RelTime><TrackDuration>not-a-time</TrackDuration></root>"""
        assertNull(DlnaAvTransportStatusParser.transportState(state.toByteArray()))
        assertNull(DlnaAvTransportStatusParser.position(position.toByteArray()))
    }
    @Test
    fun reportsOnlyBoundedElementNamesForUnexpectedSoapResponses() {
        val xml = """<s:Envelope xmlns:s="urn:soap"><s:Body><u:GetTransportInfoResponse xmlns:u="urn:av"><UnexpectedState>private-value</UnexpectedState><Other>https://example.test/signed?token=secret</Other></u:GetTransportInfoResponse></s:Body></s:Envelope>"""
        val shape = DlnaAvTransportStatusParser.responseShape(xml.toByteArray())
        assertTrue(shape.contains("root=Envelope"))
        assertTrue(shape.contains("GetTransportInfoResponse"))
        assertTrue(shape.contains("UnexpectedState"))
        assertFalse(shape.contains("private-value"))
        assertFalse(shape.contains("token=secret"))
    }

    @Test
    fun identifiesMalformedXmlWithoutEchoingItsContents() {
        val xml = """<root><secret>do-not-log</root>"""
        val shape = DlnaAvTransportStatusParser.responseShape(xml.toByteArray())
        assertTrue(shape.startsWith("unparseable XML"))
        assertTrue(shape.contains("SAX parse error line="))
        assertTrue(shape.contains(",column="))
        assertFalse(shape.contains("do-not-log"))
    }

}
