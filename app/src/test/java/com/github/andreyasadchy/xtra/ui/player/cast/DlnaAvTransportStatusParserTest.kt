package com.github.andreyasadchy.xtra.ui.player.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DlnaAvTransportStatusParserTest {

    @Test
    fun readsTransportStateFromNamespacedSoapResponse() {
        val xml = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:GetTransportInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><CurrentTransportState>PLAYING</CurrentTransportState></u:GetTransportInfoResponse></s:Body></s:Envelope>"""
        assertEquals("PLAYING", DlnaAvTransportStatusParser.transportState(xml.toByteArray()))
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
}
