package com.github.andreyasadchy.xtra.ui.player.cast

import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsRelaySessionTest {

    @Test
    fun startsOneRelaySessionAndExposesOnlyItsLocalPlaylistUrl() {
        val playlist = "#EXTM3U\n#EXT-X-ENDLIST\n".toByteArray()
        val session = HlsRelaySession(
            upstream = { uri, _ ->
                assertEquals(URI("https://cdn.example.test/master.m3u8"), uri)
                HlsRelayHttpServer.UpstreamResponse(
                    200,
                    "OK",
                    "application/vnd.apple.mpegurl",
                    playlist.size.toLong(),
                    emptyMap(),
                    ByteArrayInputStream(playlist)
                )
            },
            localAddress = { InetAddress.getByName("127.0.0.1") as java.net.Inet4Address }
        )

        try {
            val localUrl = session.start(URI("https://cdn.example.test/master.m3u8"))
            assertTrue(localUrl.startsWith("http://127.0.0.1:"))
            assertNotNull(session.currentPlaylistUrl())
            val relayBase = session.relayBaseUrl()
            assertNotNull(relayBase)
            assertEquals("http", relayBase?.scheme)
            assertEquals("127.0.0.1", relayBase?.host)
            assertEquals(URI(localUrl).port, relayBase?.port)
            assertNull(relayBase?.path?.takeIf { it.isNotEmpty() })

            val connection = URL(localUrl).openConnection() as HttpURLConnection
            try {
                assertEquals(200, connection.responseCode)
                assertTrue(connection.inputStream.bufferedReader().readText().contains("#EXTM3U"))
            } finally {
                connection.disconnect()
            }
        } finally {
            session.close()
        }

        assertNull(session.currentPlaylistUrl())
        assertNull(session.relayBaseUrl())
    }

    @Test
    fun failedAddressAdvertisementClosesPartialSessionAndAllowsRetry() {
        val playlist = "#EXTM3U\\n#EXT-X-ENDLIST\\n".toByteArray()
        var addressAvailable = false
        val session = HlsRelaySession(
            upstream = { _, _ ->
                HlsRelayHttpServer.UpstreamResponse(
                    200,
                    "OK",
                    "application/vnd.apple.mpegurl",
                    playlist.size.toLong(),
                    emptyMap(),
                    ByteArrayInputStream(playlist)
                )
            },
            localAddress = {
                if (addressAvailable) {
                    InetAddress.getByName("192.168.1.20") as java.net.Inet4Address
                } else {
                    null
                }
            }
        )

        try {
            try {
                session.start(URI("https://cdn.example.test/master.m3u8"))
                fail("Expected relay startup to fail when no LAN address is available")
            } catch (_: IllegalStateException) {
                // Expected: the partial session must be cleaned up before retrying.
            }
            assertNull(session.currentPlaylistUrl())
            assertNull(session.relayBaseUrl())

            addressAvailable = true
            val retryUrl = session.start(URI("https://cdn.example.test/master.m3u8"))
            assertTrue(retryUrl.startsWith("http://192.168.1.20:"))
            assertNotNull(session.relayBaseUrl())
        } finally {
            session.close()
        }
    }

    @Test(expected = IllegalStateException::class)
    fun refusesToStartASecondTimeWithoutClosingFirstSession() {
        val session = HlsRelaySession(
            upstream = { _, _ -> throw AssertionError("No request expected") },
            localAddress = { InetAddress.getByName("127.0.0.1") as java.net.Inet4Address }
        )
        try {
            session.start(URI("https://cdn.example.test/master.m3u8"))
            session.start(URI("https://cdn.example.test/other.m3u8"))
        } finally {
            session.close()
        }
    }
}
