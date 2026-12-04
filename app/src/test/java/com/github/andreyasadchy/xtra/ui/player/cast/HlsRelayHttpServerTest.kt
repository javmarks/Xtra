package com.github.andreyasadchy.xtra.ui.player.cast

import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsRelayHttpServerTest {

    @Test
    fun streamsRegisteredResourceWithoutAcceptingAnUpstreamUrlFromClient() {
        val registry = HlsRelayResourceRegistry()
        val upstreamUri = URI("https://cdn.example.test/video/segment.ts?sig=secret")
        val resourceId = registry.register(upstreamUri)
        val payload = "segment bytes".toByteArray()
        lateinit var server: HlsRelayHttpServer
        server = HlsRelayHttpServer(
            registry,
            { uri, headers ->
                assertEquals(upstreamUri, uri)
                assertTrue(headers["Authorization"] == null)
                HlsRelayHttpServer.UpstreamResponse(
                    200,
                    "OK",
                    "video/mp2t",
                    payload.size.toLong(),
                    emptyMap(),
                    ByteArrayInputStream(payload)
                )
            },
            { "http://127.0.0.1:${server.listeningPort}" }
        )

        try {
            server.start(5_000, false)
            val connection = URL(server.resourceUrl(resourceId)).openConnection() as HttpURLConnection
            try {
                assertEquals(200, connection.responseCode)
                assertEquals("segment bytes", connection.inputStream.bufferedReader().readText())
            } finally {
                connection.disconnect()
            }
        } finally {
            server.closeRelay()
        }
    }

    @Test
    fun rewritesPlaylistReferencesToOpaqueLocalResourceIds() {
        val registry = HlsRelayResourceRegistry()
        val playlistUri = URI("https://cdn.example.test/live/index.m3u8")
        val playlist = "#EXTM3U\nsegment.ts?token=secret\n".toByteArray()
        lateinit var server: HlsRelayHttpServer
        server = HlsRelayHttpServer(
            registry,
            { _, _ ->
                HlsRelayHttpServer.UpstreamResponse(
                    200,
                    "OK",
                    "application/vnd.apple.mpegurl",
                    playlist.size.toLong(),
                    emptyMap(),
                    ByteArrayInputStream(playlist)
                )
            },
            { "http://127.0.0.1:${server.listeningPort}" }
        )
        val playlistId = registry.register(playlistUri)

        try {
            server.start(5_000, false)
            val connection = URL(server.resourceUrl(playlistId)).openConnection() as HttpURLConnection
            val rewritten = try {
                connection.inputStream.bufferedReader().readText()
            } finally {
                connection.disconnect()
            }

            assertTrue(rewritten.contains("http://127.0.0.1:${server.listeningPort}/"))
            assertTrue(!rewritten.contains("token=secret"))
            assertEquals(2, registry.size)
        } finally {
            server.closeRelay()
        }
    }
    @Test
    fun preservesErrorBodyForPlaylistResponses() {
        val registry = HlsRelayResourceRegistry()
        val playlistUri = URI("https://cdn.example.test/live/index.m3u8")
        val errorBody = "upstream unavailable".toByteArray()
        lateinit var server: HlsRelayHttpServer
        server = HlsRelayHttpServer(
            registry,
            { _, _ ->
                HlsRelayHttpServer.UpstreamResponse(
                    403,
                    "Forbidden",
                    "application/vnd.apple.mpegurl",
                    errorBody.size.toLong(),
                    emptyMap(),
                    ByteArrayInputStream(errorBody)
                )
            },
            { "http://127.0.0.1:${server.listeningPort}" }
        )
        val playlistId = registry.register(playlistUri)

        try {
            server.start(5_000, false)
            val connection = URL(server.resourceUrl(playlistId)).openConnection() as HttpURLConnection
            try {
                assertEquals(403, connection.responseCode)
                assertEquals("upstream unavailable", connection.errorStream.bufferedReader().readText())
            } finally {
                connection.disconnect()
            }
        } finally {
            server.closeRelay()
        }
    }


    @Test
    fun closesBufferedPlaylistBodyBeforeReturningResponse() {
        val registry = HlsRelayResourceRegistry()
        val playlistUri = URI("https://cdn.example.test/live/index.m3u8")
        var bodyClosed = false
        lateinit var server: HlsRelayHttpServer
        server = HlsRelayHttpServer(
            registry,
            { _, _ ->
                HlsRelayHttpServer.UpstreamResponse(
                    200,
                    "OK",
                    "application/vnd.apple.mpegurl",
                    -1,
                    emptyMap(),
                    object : ByteArrayInputStream("#EXTM3U\\nsegment.ts\\n".toByteArray()) {
                        override fun close() {
                            bodyClosed = true
                            super.close()
                        }
                    }
                )
            },
            { "http://127.0.0.1:${server.listeningPort}" }
        )
        val playlistId = registry.register(playlistUri)

        try {
            server.start(5_000, false)
            val connection = URL(server.resourceUrl(playlistId)).openConnection() as HttpURLConnection
            try {
                assertEquals(200, connection.responseCode)
                connection.inputStream.bufferedReader().readText()
                assertTrue("Buffered upstream playlist must close after rewrite", bodyClosed)
            } finally {
                connection.disconnect()
            }
        } finally {
            server.closeRelay()
        }
    }

    @Test
    fun closesOversizedPlaylistBodyWhenRejectingIt() {
        val registry = HlsRelayResourceRegistry()
        val playlistUri = URI("https://cdn.example.test/live/index.m3u8")
        var bodyClosed = false
        lateinit var server: HlsRelayHttpServer
        server = HlsRelayHttpServer(
            registry,
            { _, _ ->
                HlsRelayHttpServer.UpstreamResponse(
                    200,
                    "OK",
                    "application/vnd.apple.mpegurl",
                    -1,
                    emptyMap(),
                    object : ByteArrayInputStream(ByteArray(2 * 1024 * 1024 + 1)) {
                        override fun close() {
                            bodyClosed = true
                            super.close()
                        }
                    }
                )
            },
            { "http://127.0.0.1:${server.listeningPort}" }
        )
        val playlistId = registry.register(playlistUri)

        try {
            server.start(5_000, false)
            val connection = URL(server.resourceUrl(playlistId)).openConnection() as HttpURLConnection
            try {
                assertEquals(502, connection.responseCode)
                assertTrue("Rejected playlist body must be closed", bodyClosed)
            } finally {
                connection.disconnect()
            }
        } finally {
            server.closeRelay()
        }
    }



    @Test
    fun closesStreamedSegmentBodyWhenRendererClosesResponse() {
        val registry = HlsRelayResourceRegistry()
        val segmentUri = URI("https://cdn.example.test/live/segment.ts")
        val payload = "segment payload".toByteArray()
        var bodyClosed = false
        lateinit var server: HlsRelayHttpServer
        server = HlsRelayHttpServer(
            registry,
            { _, _ ->
                HlsRelayHttpServer.UpstreamResponse(
                    200,
                    "OK",
                    "video/mp2t",
                    payload.size.toLong(),
                    emptyMap(),
                    object : ByteArrayInputStream(payload) {
                        override fun close() {
                            bodyClosed = true
                            super.close()
                        }
                    }
                )
            },
            { "http://127.0.0.1:${server.listeningPort}" }
        )
        val segmentId = registry.register(segmentUri)

        try {
            server.start(5_000, false)
            val connection = URL(server.resourceUrl(segmentId)).openConnection() as HttpURLConnection
            try {
                assertEquals(200, connection.responseCode)
                assertEquals("segment payload", connection.inputStream.bufferedReader().readText())
                assertTrue("Renderer response close must release streamed upstream body", bodyClosed)
            } finally {
                connection.disconnect()
            }
        } finally {
            server.closeRelay()
        }
    }


}
