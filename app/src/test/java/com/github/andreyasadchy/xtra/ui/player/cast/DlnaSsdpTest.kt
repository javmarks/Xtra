package com.github.andreyasadchy.xtra.ui.player.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import java.net.InetAddress
import org.junit.Test

class DlnaSsdpTest {

    @Test
    fun createsRendererSearchDatagram() {
        val request = DlnaSsdp.searchRequest().toString(Charsets.US_ASCII)
        assertEquals(true, request.startsWith("M-SEARCH * HTTP/1.1\r\n"))
        assertEquals(true, request.contains("ST: ${DlnaSsdp.SEARCH_TARGET}\r\n"))
        assertEquals(true, request.endsWith("\r\n\r\n"))
    }

    @Test
    fun parsesPrivateLanRendererResponse() {
        val response = DlnaSsdp.parseResponse(
            "HTTP/1.1 200 OK\r\n" +
                "LOCATION: http://192.168.1.40:8200/rootDesc.xml\r\n" +
                "ST: ${DlnaSsdp.SEARCH_TARGET}\r\n" +
                "USN: uuid:renderer-1::${DlnaSsdp.SEARCH_TARGET}\r\n\r\n"
        )
        assertNotNull(response)
        assertEquals("192.168.1.40", response?.location?.host)
    }

    @Test
    fun rejectsNonSuccessAndNonLocalLocations() {
        assertNull(DlnaSsdp.parseResponse("HTTP/1.1 404 Not Found\r\n\r\n"))
        assertNull(
            DlnaSsdp.parseResponse(
                "HTTP/1.1 200 OK\r\n" +
                    "LOCATION: http://example.com/device.xml\r\n" +
                    "ST: upnp:rootdevice\r\nUSN: uuid:x\r\n\r\n"
            )
        )
    }

    @Test
    fun rejectsLocationThatDoesNotMatchResponseSender() {
        val packet =
            "HTTP/1.1 200 OK\r\n" +
                "LOCATION: http://192.168.1.40:8200/rootDesc.xml\r\n" +
                "ST: ${DlnaSsdp.SEARCH_TARGET}\r\n" +
                "USN: uuid:renderer-1\r\n\r\n"
        assertNull(DlnaSsdp.parseResponse(packet, InetAddress.getByName("192.168.1.41") as java.net.Inet4Address))
    }

    @Test
    fun rejectsCredentialsAndNonHttpLocations() {
        val headers = "HTTP/1.1 200 OK\r\nST: upnp:rootdevice\r\nUSN: uuid:x\r\n"
        assertNull(DlnaSsdp.parseResponse(headers + "LOCATION: http://user@192.168.1.2/device.xml\r\n\r\n"))
        assertNull(DlnaSsdp.parseResponse(headers + "LOCATION: https://192.168.1.2/device.xml\r\n\r\n"))
    }

    @Test
    fun rejectsMalformedStatusLineAndInvalidExplicitPort() {
        val prefix = "ST: ${DlnaSsdp.SEARCH_TARGET}\r\nUSN: uuid:renderer\r\n"
        assertNull(
            DlnaSsdp.parseResponse(
                "HTTP/1.1 2000 OK\r\nLOCATION: http://192.168.1.40/device.xml\r\n" +
                    prefix + "\r\n"
            )
        )
        assertNull(
            DlnaSsdp.parseResponse(
                "HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.40:0/device.xml\r\n" +
                    prefix + "\r\n"
            )
        )
    }

    @Test
    fun rejectsControlCharactersInUniqueServiceName() {
        assertNull(
            DlnaSsdp.parseResponse(
                "HTTP/1.1 200 OK\r\n" +
                    "LOCATION: http://192.168.1.40/device.xml\r\n" +
                    "ST: ${DlnaSsdp.SEARCH_TARGET}\r\n" +
                    "USN: uuid:renderer${1.toChar()}bad\r\n\r\n"
            )
        )
    }

    @Test
    fun rejectsMalformedAndControlCharacterHeaders() {
        val prefix =
            "HTTP/1.1 200 OK\\r\\n" +
                "LOCATION: http://192.168.1.40/device.xml\\r\\n" +
                "ST: ${DlnaSsdp.SEARCH_TARGET}\\r\\n" +
                "USN: uuid:renderer\\r\\n"
        assertNull(DlnaSsdp.parseResponse(prefix + "Invalid Header: value\\r\\n\\r\\n"))
        assertNull(DlnaSsdp.parseResponse(prefix + "X-Test: bad" + 1.toChar() + "value\\r\\n\\r\\n"))
    }

    @Test
    fun rejectsDuplicateSsdpHeaders() {
        val prefix =
            "HTTP/1.1 200 OK\r\n" +
                "LOCATION: http://192.168.1.40/device.xml\r\n" +
                "ST: ${DlnaSsdp.SEARCH_TARGET}\r\n" +
                "USN: uuid:renderer\r\n"
        assertNull(DlnaSsdp.parseResponse(prefix + "LOCATION: http://192.168.1.41/device.xml\r\n\r\n"))
        assertNull(DlnaSsdp.parseResponse(prefix + "ST: ${DlnaSsdp.SEARCH_TARGET}\r\n\r\n"))
    }

}
