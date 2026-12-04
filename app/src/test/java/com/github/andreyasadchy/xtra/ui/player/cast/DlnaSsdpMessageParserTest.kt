package com.github.andreyasadchy.xtra.ui.player.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DlnaSsdpMessageParserTest {
    @Test
    fun buildsMediaRendererSearchRequest() {
        val request = DlnaSsdpMessageParser.searchRequest().toString(Charsets.US_ASCII)
        assertEquals(true, request.startsWith("M-SEARCH * HTTP/1.1\r\n"))
        assertEquals(true, request.contains("ST: ${DlnaSsdpMessageParser.SEARCH_TARGET}\r\n"))
        assertEquals(true, request.endsWith("\r\n\r\n"))
    }

    @Test
    fun parsesValidRendererAdvertisement() {
        val message = (
            "HTTP/1.1 200 OK\r\n" +
                "CACHE-CONTROL: max-age=1800\r\n" +
                "LOCATION: http://192.168.1.25:8080/rootDesc.xml\r\n" +
                "ST: ${DlnaSsdpMessageParser.SEARCH_TARGET}\r\n" +
                "USN: uuid:renderer-123::${DlnaSsdpMessageParser.SEARCH_TARGET}\r\n" +
                "SERVER: Android/14 UPnP/1.0 TV/1.0\r\n\r\n"
            ).toByteArray(Charsets.US_ASCII)

        val result = DlnaSsdpMessageParser.parseResponse(message)
        assertNotNull(result)
        assertEquals("192.168.1.25", result?.location?.host)
        assertEquals("uuid:renderer-123::${DlnaSsdpMessageParser.SEARCH_TARGET}", result?.uniqueServiceName)
    }

    @Test
    fun rejectsOtherDevicesAndNonSuccessResponses() {
        val wrongDevice = response().replace(
            DlnaSsdpMessageParser.SEARCH_TARGET,
            "urn:schemas-upnp-org:device:Basic:1"
        )
        assertNull(DlnaSsdpMessageParser.parseResponse(wrongDevice.toByteArray()))
        assertNull(DlnaSsdpMessageParser.parseResponse(
            response().replace("200 OK", "404 Not Found").toByteArray()
        ))
        assertNull(DlnaSsdpMessageParser.parseResponse(
            response().replace("200 OK", "2001 OK").toByteArray()
        ))
    }

    @Test
    fun rejectsUnsafeOrMalformedLocations() {
        listOf(
            "https://192.168.1.25/device.xml",
            "http://user:pass@192.168.1.25/device.xml",
            "http:///device.xml",
            "http://192.168.1.25/device.xml?x=1",
            "http://192.168.1.25:0/device.xml",
            "file:///device.xml"
        ).forEach { location ->
            assertNull(DlnaSsdpMessageParser.parseResponse(
                response().replace("http://192.168.1.25:8080/rootDesc.xml", location).toByteArray()
            ))
        }
    }

    @Test
    fun enforcesResponseSizeAndLengthBounds() {
        val bytes = response().toByteArray()
        assertNull(DlnaSsdpMessageParser.parseResponse(bytes, bytes.size + 1))
        assertNull(DlnaSsdpMessageParser.parseResponse(ByteArray(DlnaSsdpMessageParser.MAX_RESPONSE_BYTES + 1)))
    }

    private fun response() =
        "HTTP/1.1 200 OK\r\n" +
            "LOCATION: http://192.168.1.25:8080/rootDesc.xml\r\n" +
            "ST: ${DlnaSsdpMessageParser.SEARCH_TARGET}\r\n\r\n"

    @Test
    fun rejectsDuplicateLocationAndSearchTargetHeaders() {
        val base = response()
        assertNull(DlnaSsdpMessageParser.parseResponse(
            (base.removeSuffix("\r\n\r\n") + "\r\nLOCATION: http://192.168.1.26/device.xml\r\n\r\n").toByteArray()
        ))
        assertNull(DlnaSsdpMessageParser.parseResponse(
            (base.removeSuffix("\r\n\r\n") + "\r\nST: ${DlnaSsdpMessageParser.SEARCH_TARGET}\r\n\r\n").toByteArray()
        ))
    }


    @Test
    fun rejectsMalformedHeaderLinesAndControlCharacters() {
        assertNull(DlnaSsdpMessageParser.parseResponse(
            response().replace(
                "LOCATION:",
                "MalformedHeader\r\nLOCATION:"
            ).toByteArray()
        ))
        assertNull(DlnaSsdpMessageParser.parseResponse(
            response().replace(
                "LOCATION:",
                "Bad Header: value\r\nLOCATION:"
            ).toByteArray()
        ))
        assertNull(DlnaSsdpMessageParser.parseResponse(
            (response().removeSuffix("\r\n\r\n") +
                "SERVER: bad\u0001value\r\n\r\n").toByteArray()
        ))
    }
}
