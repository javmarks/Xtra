package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.URI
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

}
