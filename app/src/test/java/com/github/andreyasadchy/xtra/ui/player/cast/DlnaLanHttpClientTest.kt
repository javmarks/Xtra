package com.github.andreyasadchy.xtra.ui.player.cast

import java.io.ByteArrayInputStream
import java.net.URI
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class DlnaLanHttpClientTest {

    @Test(expected = IllegalArgumentException::class)
    fun rejectsHostnameBeforeOpeningSocket() {
        DlnaLanHttpClient.get(
            URI("http://renderer.local/device.xml"),
            connectTimeoutMs = 100,
            readTimeoutMs = 100,
            maxBodyBytes = 1024
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPublicIpv4BeforeOpeningSocket() {
        DlnaLanHttpClient.get(
            URI("http://8.8.8.8/device.xml"),
            connectTimeoutMs = 100,
            readTimeoutMs = 100,
            maxBodyBytes = 1024
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUserInfoEvenForPrivateAddress() {
        DlnaLanHttpClient.get(
            URI("http://user@192.168.1.40/device.xml"),
            connectTimeoutMs = 100,
            readTimeoutMs = 100,
            maxBodyBytes = 1024
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnboundedResponseLimit() {
        DlnaLanHttpClient.get(
            URI("http://192.168.1.40/device.xml"),
            connectTimeoutMs = 100,
            readTimeoutMs = 100,
            maxBodyBytes = 2 * 1024 * 1024 + 1
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsCaseInsensitiveDuplicateRequestHeadersBeforeConnecting() {
        DlnaLanHttpClient.validatedRequestHeaders(
            "192.168.1.40",
            80,
            "POST",
            linkedMapOf("Content-Type" to "text/xml", "content-type" to "text/plain"),
            4
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsControlCharactersInRequestHeaderValuesBeforeConnecting() {
        DlnaLanHttpClient.validatedRequestHeaders(
            "192.168.1.40",
            80,
            "POST",
            mapOf("SOAPAction" to "\"urn:test\"\u0000"),
            4
        )
    }

    @Test
    fun readsChunkedBodyWithValidTrailer() {
        val body = "4\r\ntest\r\n0\r\nX-Checksum: ok\r\n\r\n".toByteArray()
        val result = DlnaLanHttpClient.readChunked(ByteArrayInputStream(body), 1024)
        assertArrayEquals("test".toByteArray(), result)
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsWhitespaceInChunkSize() {
        val body = " 1\\r\\na\\r\\n0\\r\\n\\r\\n".toByteArray()
        DlnaLanHttpClient.readChunked(ByteArrayInputStream(body), 1024)
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsChunkExtensionsInsteadOfParsingLoosely() {
        val body = "1;foo=bar\\r\\na\\r\\n0\\r\\n\\r\\n".toByteArray()
        DlnaLanHttpClient.readChunked(ByteArrayInputStream(body), 1024)
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsMalformedChunkTrailer() {
        val body = "1\r\na\r\n0\r\nNot-A-Header\r\n\r\n".toByteArray()
        DlnaLanHttpClient.readChunked(ByteArrayInputStream(body), 1024)
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsFramingHeaderInChunkTrailer() {
        val body = "1\r\na\r\n0\r\nContent-Length: 0\r\n\r\n".toByteArray()
        DlnaLanHttpClient.readChunked(ByteArrayInputStream(body), 1024)
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsDuplicateChunkTrailers() {
        val body = "1\r\na\r\n0\r\nX-Test: one\r\nX-Test: two\r\n\r\n".toByteArray()
        DlnaLanHttpClient.readChunked(ByteArrayInputStream(body), 1024)
    }

}
