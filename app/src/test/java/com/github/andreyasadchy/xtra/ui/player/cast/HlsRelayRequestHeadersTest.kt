package com.github.andreyasadchy.xtra.ui.player.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HlsRelayRequestHeadersTest {

    @Test
    fun forwardsOnlySafeRangeAndRepresentationHeaders() {
        val forwarded = HlsRelayRequestHeaders.upstreamHeaders(
            mapOf(
                "rAnGe" to "bytes=100-999",
                "If-Range" to "\"etag-value\"",
                "Accept" to "video/mp2t,*/*",
                "Authorization" to "Bearer secret",
                "Cookie" to "session=secret",
                "Host" to "127.0.0.1",
                "X-Forwarded-For" to "attacker"
            )
        )

        assertEquals("bytes=100-999", forwarded["Range"])
        assertEquals("\"etag-value\"", forwarded["If-Range"])
        assertEquals("video/mp2t,*/*", forwarded["Accept"])
        assertEquals("identity", forwarded["Accept-Encoding"])
        assertFalse(forwarded.containsKey("Authorization"))
        assertFalse(forwarded.containsKey("Cookie"))
        assertFalse(forwarded.containsKey("Host"))
        assertFalse(forwarded.containsKey("X-Forwarded-For"))
    }

    @Test
    fun rejectsMalformedOrOversizedRangeAndHeaderInjection() {
        val forwarded = HlsRelayRequestHeaders.upstreamHeaders(
            mapOf(
                "Range" to "bytes=--",
                "If-Range" to "ok\r\nAuthorization: injected",
                "Accept" to "x".repeat(513)
            )
        )

        assertFalse(forwarded.containsKey("Range"))
        assertFalse(forwarded.containsKey("If-Range"))
        assertFalse(forwarded.containsKey("Accept"))
        assertEquals("identity", forwarded["Accept-Encoding"])
    }

    @Test
    fun supportsOpenEndedAndSuffixRanges() {
        val forwarded = HlsRelayRequestHeaders.upstreamHeaders(
            mapOf("Range" to "bytes=500-, -200")
        )

        assertEquals("bytes=500-, -200", forwarded["Range"])
    }
}
