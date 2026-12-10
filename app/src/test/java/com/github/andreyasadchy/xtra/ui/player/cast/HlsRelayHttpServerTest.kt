package com.github.andreyasadchy.xtra.ui.player.cast

import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun rewritesRelativeReferencesAgainstFinalRedirectedPlaylistUrl() {
        val registry = HlsRelayResourceRegistry()
        val originalUri = URI("https://origin.example/live/index.m3u8")
        val finalUri = URI("https://cdn.example/redirected/master.m3u8?token=private")
        val resourceId = registry.register(originalUri)
        val playlist = "#EXTM3U\nsegment.ts\n".toByteArray()
        lateinit var server: HlsRelayHttpServer
        server = HlsRelayHttpServer(
            registry,
            { requestedUri, _ ->
                assertEquals(originalUri, requestedUri)
                HlsRelayHttpServer.UpstreamResponse(
                    200,
                    "OK",
                    "application/vnd.apple.mpegurl",
                    playlist.size.toLong(),
                    emptyMap(),
                    ByteArrayInputStream(playlist),
                    effectiveUri = finalUri
                )
            },
            { "http://127.0.0.1:${server.listeningPort}" }
        )

        try {
            server.start(5_000, false)
            val connection = URL(server.resourceUrl(resourceId)).openConnection() as HttpURLConnection
            val rewritten = try {
                assertEquals(200, connection.responseCode)
                connection.inputStream.bufferedReader().readText()
            } finally {
                connection.disconnect()
            }
            val childId = Regex("/([0-9a-f]{32})\\n").find(rewritten)?.groupValues?.get(1)
                ?: error("Expected rewritten child resource URL")
            assertEquals(finalUri.resolve("segment.ts"), registry.resolve(childId))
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
                    object : ByteArrayInputStream("#EXTM3U\nsegment.ts\n".toByteArray()) {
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



    @Test
    fun rejectsUnknownSessionAndResourceIdsWithoutFetchingUpstream() {
        val registry = HlsRelayResourceRegistry()
        var fetchCount = 0
        lateinit var server: HlsRelayHttpServer
        server = HlsRelayHttpServer(
            registry,
            { _, _ ->
                fetchCount++
                throw AssertionError("Unregistered resource must never reach upstream")
            },
            { "http://127.0.0.1:${server.listeningPort}" },
            sessionToken = "0123456789abcdef0123456789abcdef"
        )
        try {
            server.start(5_000, false)
            val wrongSession = URL("http://127.0.0.1:${server.listeningPort}/ffffffffffffffffffffffffffffffff/anything")
                .openConnection() as HttpURLConnection
            try {
                assertEquals(404, wrongSession.responseCode)
            } finally {
                wrongSession.disconnect()
            }

            val unknownResource = URL("http://127.0.0.1:${server.listeningPort}/0123456789abcdef0123456789abcdef/not-registered")
                .openConnection() as HttpURLConnection
            try {
                assertEquals(404, unknownResource.responseCode)
            } finally {
                unknownResource.disconnect()
            }
            assertEquals(0, fetchCount)
        } finally {
            server.closeRelay()
        }
    }

    @Test
    fun rejectsNonCanonicalResourcePathsWithoutFetchingUpstream() {
        val registry = HlsRelayResourceRegistry()
        var fetchCount = 0
        val sessionToken = "0123456789abcdef0123456789abcdef"
        val resourceId = registry.register(URI("https://cdn.example.test/live/segment.ts"))
        lateinit var server: HlsRelayHttpServer
        server = HlsRelayHttpServer(
            registry,
            { _, _ ->
                fetchCount++
                throw AssertionError("Non-canonical path must not reach upstream")
            },
            { "http://127.0.0.1:${server.listeningPort}" },
            sessionToken = sessionToken
        )

        try {
            server.start(5_000, false)
            listOf(
                "/$sessionToken//$resourceId",
                "/$sessionToken/$resourceId/",
                "/$sessionToken/$resourceId/extra",
                "/${sessionToken.uppercase()}/$resourceId"
            ).forEach { path ->
                val connection = URL("http://127.0.0.1:${server.listeningPort}$path")
                    .openConnection() as HttpURLConnection
                try {
                    assertEquals(404, connection.responseCode)
                } finally {
                    connection.disconnect()
                }
            }
            assertEquals(0, fetchCount)
        } finally {
            server.closeRelay()
        }
    }

    @Test
    fun rejectsNonGetMethodsBeforeResolvingResources() {
        val registry = HlsRelayResourceRegistry()
        var fetchCount = 0
        lateinit var server: HlsRelayHttpServer
        server = HlsRelayHttpServer(
            registry,
            { _, _ ->
                fetchCount++
                throw AssertionError("Non-GET method must not reach upstream")
            },
            { "http://127.0.0.1:${server.listeningPort}" },
            sessionToken = "0123456789abcdef0123456789abcdef"
        )
        try {
            server.start(5_000, false)
            val connection = URL("http://127.0.0.1:${server.listeningPort}/0123456789abcdef0123456789abcdef/resource")
                .openConnection() as HttpURLConnection
            connection.requestMethod = "HEAD"
            try {
                assertEquals(405, connection.responseCode)
            } finally {
                connection.disconnect()
            }
            assertEquals(0, fetchCount)
        } finally {
            server.closeRelay()
        }
    }



    @Test
    fun containsUpstreamPolicyFailuresAsGatewayErrors() {
        val registry = HlsRelayResourceRegistry()
        val resourceId = registry.register(URI("https://cdn.example.test/live/segment.ts"))
        lateinit var server: HlsRelayHttpServer
        server = HlsRelayHttpServer(
            registry,
            { _, _ -> throw IllegalArgumentException("Blocked by public-host policy") },
            { "http://127.0.0.1:${server.listeningPort}" }
        )

        try {
            server.start(5_000, false)
            val connection = URL(server.resourceUrl(resourceId)).openConnection() as HttpURLConnection
            try {
                assertEquals(502, connection.responseCode)
                assertEquals("Upstream request failed", connection.errorStream.bufferedReader().readText())
            } finally {
                connection.disconnect()
            }
        } finally {
            server.closeRelay()
        }
    }

    @Test
    fun closeFailureDoesNotEscapeWhenPlaylistReadFails() {
        val registry = HlsRelayResourceRegistry()
        val resourceId = registry.register(URI("https://cdn.example.test/live/index.m3u8"))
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
                    object : ByteArrayInputStream(byteArrayOf()) {
                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                            throw java.io.IOException("simulated read failure")
                        }

                        override fun close() {
                            throw IllegalStateException("simulated close failure")
                        }
                    }
                )
            },
            { "http://127.0.0.1:${server.listeningPort}" }
        )

        try {
            server.start(5_000, false)
            val connection = URL(server.resourceUrl(resourceId)).openConnection() as HttpURLConnection
            try {
                assertEquals(502, connection.responseCode)
                assertEquals(
                    "Unable to process upstream response",
                    connection.errorStream.bufferedReader().readText()
                )
            } finally {
                connection.disconnect()
            }
        } finally {
            server.closeRelay()
        }
    }

    @Test
    fun forwardsOnlyExplicitlySafeResponseHeaders() {
        val registry = HlsRelayResourceRegistry()
        val segmentUri = URI("https://cdn.example.test/live/segment.ts")
        val resourceId = registry.register(segmentUri)
        lateinit var server: HlsRelayHttpServer
        server = HlsRelayHttpServer(
            registry,
            { _, _ ->
                HlsRelayHttpServer.UpstreamResponse(
                    206,
                    "Partial Content",
                    "video/mp2t",
                    4,
                    mapOf(
                        "Content-Range" to "bytes 0-3/8",
                        "Accept-Ranges" to "bytes",
                        "Set-Cookie" to "session=private",
                        "Location" to "https://private.example.test/redirect",
                        "Content-Encoding" to "gzip"
                    ),
                    ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
                )
            },
            { "http://127.0.0.1:${server.listeningPort}" }
        )

        try {
            server.start(5_000, false)
            val connection = URL(server.resourceUrl(resourceId)).openConnection() as HttpURLConnection
            try {
                assertEquals(206, connection.responseCode)
                assertEquals("bytes 0-3/8", connection.getHeaderField("Content-Range"))
                assertEquals("bytes", connection.getHeaderField("Accept-Ranges"))
                assertEquals("no-store", connection.getHeaderField("Cache-Control"))
                assertEquals(null, connection.getHeaderField("Set-Cookie"))
                assertEquals(null, connection.getHeaderField("Location"))
                assertEquals(null, connection.getHeaderField("Content-Encoding"))
                connection.inputStream.close()
            } finally {
                connection.disconnect()
            }
        } finally {
            server.closeRelay()
        }
    }

    @Test
    fun playlistReaderMakesProgressWhenInputStreamReturnsZero() {
        val registry = HlsRelayResourceRegistry()
        val resourceId = registry.register(URI("https://cdn.example.test/live/index.m3u8"))
        val playlist = "#EXTM3U\nsegment.ts\n".toByteArray()
        var firstRead = true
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
                    object : ByteArrayInputStream(playlist) {
                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                            if (firstRead) {
                                firstRead = false
                                return 0
                            }
                            return super.read(buffer, offset, length)
                        }
                    }
                )
            },
            { "http://127.0.0.1:${server.listeningPort}" }
        )

        try {
            server.start(5_000, false)
            val connection = URL(server.resourceUrl(resourceId)).openConnection() as HttpURLConnection
            try {
                assertEquals(200, connection.responseCode)
                val rewrittenPlaylist = connection.inputStream.bufferedReader().readText()
                assertTrue(rewrittenPlaylist.contains("http://127.0.0.1:${server.listeningPort}/"))
                assertFalse(rewrittenPlaylist.contains("https://cdn.example.test"))
            } finally {
                connection.disconnect()
            }
        } finally {
            server.closeRelay()
        }
    }

}
