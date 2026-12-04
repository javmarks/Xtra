package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.URI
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
        val requests = mutableListOf<Pair<URI, Pair<Map<String, String>, String>>>()
        val controller = DlnaAvTransportController(device, relayBase) { uri, headers, body ->
            requests += uri to (headers to body.toString(Charsets.UTF_8))
            DlnaLanHttpClient.Response(200, emptyMap(), ByteArray(0))
        }

        assertTrue(controller.setUriAndPlay(media, "Test stream"))
        assertEquals(2, requests.size)
        assertEquals(endpoint, requests[0].first)
        assertEquals("text/xml; charset=\\\"utf-8\\\"", requests[0].second.first["Content-Type"])
        assertTrue(requests[0].second.second.contains("<u:SetAVTransportURI"))
        assertTrue(requests[0].second.second.contains(media))
        assertEquals(
            "\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"",
            requests[0].second.first["SOAPAction"]
        )
        assertTrue(requests[1].second.second.contains("<u:Play"))
        assertEquals(
            "\"urn:schemas-upnp-org:service:AVTransport:1#Play\"",
            requests[1].second.first["SOAPAction"]
        )
    }

    @Test
    fun rejectsExternalMediaUrlBeforeSendingRendererRequest() {
        val endpoint = URI("http://192.168.1.30:1400/control")
        val device = DlnaDeviceDescriptionFetcher.Device(
            "TV", "uuid:test", URI("http://192.168.1.30:1400/description.xml"), endpoint
        )
        var requests = 0
        val controller = DlnaAvTransportController(device, URI("http://192.168.1.20:4321")) { _, _, _ ->
            requests++
            DlnaLanHttpClient.Response(200, emptyMap(), ByteArray(0))
        }

        assertFalse(controller.setUriAndPlay("https://example.com/live.m3u8"))
        assertEquals(0, requests)
    }

    @Test
    fun failedSetUriDoesNotSendPlay() {
        val endpoint = URI("http://192.168.1.30:1400/control")
        val device = DlnaDeviceDescriptionFetcher.Device(
            "TV", "uuid:test", URI("http://192.168.1.30:1400/description.xml"), endpoint
        )
        var requests = 0
        val controller = DlnaAvTransportController(device, URI("http://192.168.1.20:4321")) { _, _, _ ->
            requests++
            DlnaLanHttpClient.Response(500, emptyMap(), ByteArray(0))
        }
        val media = "http://192.168.1.20:4321/0123456789abcdef0123456789abcdef/abcdef0123456789abcdef0123456789"

        assertFalse(controller.setUriAndPlay(media))
        assertEquals(1, requests)
    }
}
