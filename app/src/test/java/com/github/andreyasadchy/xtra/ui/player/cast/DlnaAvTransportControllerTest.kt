package com.github.andreyasadchy.xtra.ui.player.cast

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaAvTransportControllerTest {

    @Test
    fun setUriAndPlaySendsValidatedRelayUrlThenPlay() {
        val endpoint = URI("http://192.168.1.30:1400/upnp/control/AVTransport")
        val description = URI("http://192.168.1.30:1400/description.xml")
        val relayBase = URI("http://192.168.1.20:4321")
        val media = "http://192.168.1.20:4321/0123456789abcdef0123456789abcdef/abcdef0123456789abcdef0123456789"
        val device = DlnaDeviceDescriptionFetcher.Device("TV", "uuid:test", description, endpoint)
        val connections = mutableListOf<FakeConnection>()
        val controller = DlnaAvTransportController(device, relayBase) {
            FakeConnection(it.toURL()).also { connection -> connections += connection }
        }

        assertTrue(controller.setUriAndPlay(media, "Test stream"))
        assertEquals(2, connections.size)
        assertEquals("POST", connections[0].requestMethod)
        assertFalse(connections[0].instanceFollowRedirects)
        assertEquals("text/xml; charset=\\\"utf-8\\\"", connections[0].getRequestProperty("Content-Type"))
        assertTrue(connections[0].body().contains("<u:SetAVTransportURI"))
        assertTrue(connections[0].body().contains(media))
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"", connections[0].getRequestProperty("SOAPAction"))
        assertEquals("POST", connections[1].requestMethod)
        assertFalse(connections[1].instanceFollowRedirects)
        assertTrue(connections[1].body().contains("<u:Play"))
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#Play\"", connections[1].getRequestProperty("SOAPAction"))
        assertTrue(connections.all { it.disconnected })
    }

    @Test
    fun rejectsExternalMediaUrlBeforeOpeningRendererConnection() {
        val endpoint = URI("http://192.168.1.30:1400/control")
        val device = DlnaDeviceDescriptionFetcher.Device(
            "TV", "uuid:test", URI("http://192.168.1.30:1400/description.xml"), endpoint
        )
        var opened = false
        val controller = DlnaAvTransportController(device, URI("http://192.168.1.20:4321")) {
            opened = true
            FakeConnection(it.toURL())
        }

        assertFalse(controller.setUriAndPlay("https://example.com/live.m3u8"))
        assertFalse(opened)
    }

    @Test
    fun redirectResponseIsNotFollowedAndDoesNotSendPlay() {
        val endpoint = URI("http://192.168.1.30:1400/control")
        val device = DlnaDeviceDescriptionFetcher.Device(
            "TV", "uuid:test", URI("http://192.168.1.30:1400/description.xml"), endpoint
        )
        var calls = 0
        val controller = DlnaAvTransportController(device, URI("http://192.168.1.20:4321")) {
            calls++
            FakeConnection(it.toURL(), status = 302)
        }
        val media = "http://192.168.1.20:4321/0123456789abcdef0123456789abcdef/abcdef0123456789abcdef0123456789"

        assertFalse(controller.setUriAndPlay(media))
        assertEquals(1, calls)
    }

    @Test
    fun soapFaultResponseStopsBeforePlay() {
        val endpoint = URI("http://192.168.1.30:1400/control")
        val device = DlnaDeviceDescriptionFetcher.Device(
            "TV", "uuid:test", URI("http://192.168.1.30:1400/description.xml"), endpoint
        )
        var calls = 0
        val controller = DlnaAvTransportController(device, URI("http://192.168.1.20:4321")) {
            calls++
            FakeConnection(it.toURL(), status = 500)
        }
        val media = "http://192.168.1.20:4321/0123456789abcdef0123456789abcdef/abcdef0123456789abcdef0123456789"

        assertFalse(controller.setUriAndPlay(media))
        assertEquals(1, calls)
    }

    private class FakeConnection(url: URL, private val status: Int = 200) : HttpURLConnection(url) {
        private val output = ByteArrayOutputStream()
        var disconnected = false
            private set

        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getOutputStream(): OutputStream = output
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getResponseCode(): Int = status
        fun body(): String = output.toString("UTF-8")
    }
}
