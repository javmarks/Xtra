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
        assertEquals("text/xml; charset=\"utf-8\"", requests[0].second.first["Content-Type"])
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
    fun queriesConnectionManagerSinkFormatsWithCorrectServiceAction() {
        val avEndpoint = URI("http://192.168.1.30:1400/control")
        val cmEndpoint = URI("http://192.168.1.30:1400/connectionmanager")
        val description = URI("http://192.168.1.30:1400/description.xml")
        val device = DlnaDeviceDescriptionFetcher.Device(
            "TV", "uuid:test", description, avEndpoint, cmEndpoint
        )
        var requestedEndpoint: URI? = null
        var requestedAction: String? = null
        var requestedBody = ""
        val controller = DlnaAvTransportController(device, URI("http://192.168.1.20:4321")) { uri, headers, body ->
            requestedEndpoint = uri
            requestedAction = headers["SOAPAction"]
            requestedBody = body.toString(Charsets.UTF_8)
            val xml = """<root><Sink>http-get:*:application/vnd.apple.mpegurl:*,http-get:*:video/mp2t:*</Sink></root>"""
            DlnaLanHttpClient.Response(200, emptyMap(), xml.toByteArray())
        }

        assertEquals(
            listOf("application/vnd.apple.mpegurl", "video/mp2t"),
            controller.getSinkProtocolInfo()
        )
        assertEquals(cmEndpoint, requestedEndpoint)
        assertEquals(
            "\"urn:schemas-upnp-org:service:ConnectionManager:1#GetProtocolInfo\"",
            requestedAction
        )
        assertTrue(requestedBody.contains("<u:GetProtocolInfo"))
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

    @Test
    fun sendsRemotePausePlayAndRelativeTimeSeekCommands() {
        val endpoint = URI("http://192.168.1.30:1400/control")
        val device = DlnaDeviceDescriptionFetcher.Device(
            "TV", "uuid:test", URI("http://192.168.1.30:1400/description.xml"), endpoint
        )
        val requests = mutableListOf<Pair<String, String>>()
        val controller = DlnaAvTransportController(device, URI("http://192.168.1.20:4321")) { _, headers, body ->
            requests += headers["SOAPAction"].orEmpty() to body.toString(Charsets.UTF_8)
            DlnaLanHttpClient.Response(200, emptyMap(), ByteArray(0))
        }

        assertTrue(controller.pause())
        assertTrue(controller.play())
        assertTrue(controller.seekToSeconds(3_661))
        assertTrue(requests[0].first.contains("#Pause"))
        assertTrue(requests[1].first.contains("#Play"))
        assertTrue(requests[2].first.contains("#Seek"))
        assertTrue(requests[2].second.contains("<Target>01:01:01</Target>"))
    }

    @Test
    fun exposesSafeResponseShapeWhenTransportStateIsMissing() {
        val endpoint = URI("http://192.168.1.30:1400/control")
        val device = DlnaDeviceDescriptionFetcher.Device(
            "TV", "uuid:test", URI("http://192.168.1.30:1400/description.xml"), endpoint
        )
        val xml = """<root><VendorStatus>private-value</VendorStatus></root>"""
        val controller = DlnaAvTransportController(device, URI("http://192.168.1.20:4321")) { _, _, _ ->
            DlnaLanHttpClient.Response(
                200,
                mapOf("content-type" to "text/xml; charset=utf-8"),
                xml.toByteArray()
            )
        }

        assertEquals(null, controller.getTransportState())
        assertTrue(controller.lastStatusDiagnostic.contains("HTTP 200"))
        assertTrue(controller.lastStatusDiagnostic.contains("VendorStatus"))
        assertFalse(controller.lastStatusDiagnostic.contains("private-value"))
    }

    @Test
    fun queriesRendererTransportStateAndPosition() {
        val endpoint = URI("http://192.168.1.30:1400/control")
        val device = DlnaDeviceDescriptionFetcher.Device(
            "TV", "uuid:test", URI("http://192.168.1.30:1400/description.xml"), endpoint
        )
        val actions = mutableListOf<String>()
        val controller = DlnaAvTransportController(device, URI("http://192.168.1.20:4321")) { _, headers, _ ->
            val action = headers["SOAPAction"].orEmpty()
            actions += action
            val xml = if (action.contains("GetTransportInfo")) {
                """<root><CurrentTransportState>PLAYING</CurrentTransportState></root>"""
            } else {
                """<root><TrackDuration>00:10:00</TrackDuration><RelTime>00:01:23</RelTime></root>"""
            }
            DlnaLanHttpClient.Response(200, emptyMap(), xml.toByteArray())
        }

        assertEquals("PLAYING", controller.getTransportState())
        assertEquals(DlnaPlaybackPosition(83_000L, 600_000L), controller.getPositionInfo())
        assertTrue(actions[0].contains("GetTransportInfo"))
        assertTrue(actions[1].contains("GetPositionInfo"))
    }

}
