package com.github.andreyasadchy.xtra.ui.player.cast

import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.SecureRandom

/**
 * Small LAN HTTP endpoint used by a DLNA renderer to request registered HLS resources.
 *
 * It never accepts upstream URLs from the renderer. The renderer only supplies opaque
 * resource IDs previously embedded by HlsRelayPlaylistRewriter.
 */
internal class HlsRelayHttpServer(
    private val registry: HlsRelayResourceRegistry,
    private val upstream: UpstreamFetcher,
    private val advertisedBaseUrl: () -> String,
    private val sessionToken: String = createSessionToken()
) : NanoHTTPD("0.0.0.0", 0) {

    fun interface UpstreamFetcher {
        /** Must apply Xtra's selected proxy/authentication policy and enforce public-host policy. */
        @Throws(IOException::class)
        fun fetch(uri: URI, requestHeaders: Map<String, String>): UpstreamResponse
    }

    data class UpstreamResponse(
        val statusCode: Int,
        val reason: String,
        val contentType: String?,
        val contentLength: Long,
        val headers: Map<String, String>,
        val body: InputStream
    ) : AutoCloseable {
        override fun close() = body.close()
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.method != Method.GET) {
            return textResponse(Response.Status.METHOD_NOT_ALLOWED, "GET required")
        }

        val parts = session.uri.split('/').filter { it.isNotEmpty() }
        if (parts.size != 2 || parts[0] != sessionToken) {
            return textResponse(Response.Status.NOT_FOUND, "Not found")
        }

        val upstreamUri = registry.resolve(parts[1])
            ?: return textResponse(Response.Status.NOT_FOUND, "Resource expired")

        val headers = HlsRelayRequestHeaders.upstreamHeaders(session.headers)
        val response = try {
            upstream.fetch(upstreamUri, headers)
        } catch (_: IOException) {
            return textResponse(RelayStatus(502, "Bad Gateway"), "Upstream request failed")
        }

        val mimeType = response.contentType?.substringBefore(';')?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "application/octet-stream"
        // Only successful playlists are consumed and rewritten. Non-success responses,
        // including playlist 4xx/5xx bodies, must remain open for NanoHTTPD to transmit.
        val rewritePlaylist = isPlaylist(upstreamUri, mimeType) &&
            response.statusCode in 200..299

        var handedOffToNanoHttpd = false
        try {
            val body: InputStream
            val length: Long
            val responseMimeType: String
            if (rewritePlaylist) {
                val playlistBytes = readBounded(response.body, MAX_PLAYLIST_BYTES)
                    ?: return textResponse(RelayStatus(502, "Bad Gateway"), "Playlist exceeds size limit")
                val playlistText = playlistBytes.toString(Charsets.UTF_8)
                val rewritten = HlsRelayPlaylistRewriter.rewrite(
                    playlistText,
                    upstreamUri.toString()
                ) { remoteUri ->
                    val resourceId = registry.register(remoteUri)
                    "${validatedAdvertisedBaseUrl()}/$sessionToken/$resourceId"
                }
                val rewrittenBytes = rewritten.toByteArray(Charsets.UTF_8)
                body = ByteArrayInputStream(rewrittenBytes)
                length = rewrittenBytes.size.toLong()
                responseMimeType = "application/vnd.apple.mpegurl"
            } else {
                body = response.body
                length = response.contentLength
                responseMimeType = mimeType
            }

            val status = RelayStatus(response.statusCode, response.reason)
            val relayResponse = if (length >= 0) {
                newFixedLengthResponse(status, responseMimeType, body, length)
            } else {
                newChunkedResponse(status, responseMimeType, body)
            }
            copySafeResponseHeaders(response.headers, relayResponse)
            relayResponse.addHeader("Cache-Control", "no-store")
            handedOffToNanoHttpd = !rewritePlaylist
            return relayResponse
        } catch (_: Exception) {
            return textResponse(RelayStatus(502, "Bad Gateway"), "Unable to process upstream response")
        } finally {
            // A rewritten playlist is fully buffered and can be closed immediately.
            // For streamed bodies, ownership transfers only after the response is
            // successfully constructed and returned to NanoHTTPD. Close on every
            // earlier failure to avoid leaking the upstream OkHttp response.
            if (rewritePlaylist || !handedOffToNanoHttpd) {
                try { response.close() } catch (_: IOException) { }
            }
        }
    }

    fun resourceUrl(resourceId: String): String {
        check(isAlive) { "Relay server must be started before creating resource URLs" }
        return "${validatedAdvertisedBaseUrl()}/$sessionToken/$resourceId"
    }

    private fun validatedAdvertisedBaseUrl(): String {
        val raw = advertisedBaseUrl().trim().trimEnd('/')
        val uri = try { URI(raw) } catch (e: Exception) {
            throw IllegalStateException("Invalid relay LAN address", e)
        }
        val host = uri.host?.lowercase()
        check(uri.scheme.equals("http", ignoreCase = true) &&
            !host.isNullOrBlank() &&
            uri.userInfo == null &&
            uri.query == null &&
            uri.fragment == null &&
            uri.port in -1..65535 &&
            host != "0.0.0.0" &&
            host != "localhost" &&
            host != "127.0.0.1" &&
            host != "::1"
        ) { "Relay must advertise a reachable LAN HTTP address" }
        return raw
    }

    fun closeRelay() {
        stop()
        registry.clear()
    }

    private fun isPlaylist(uri: URI, mimeType: String): Boolean {
        val normalized = mimeType.substringBefore(';').trim().lowercase()
        return uri.path.orEmpty().lowercase().endsWith(".m3u8") ||
            normalized == "application/vnd.apple.mpegurl" ||
            normalized == "application/x-mpegurl" ||
            normalized == "audio/mpegurl"
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray? {
        val output = ByteArrayOutputStream(minOf(maxBytes, 32 * 1024))
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) return output.toByteArray()
            if (output.size() + count > maxBytes) return null
            output.write(buffer, 0, count)
        }
    }

    private fun copySafeResponseHeaders(headers: Map<String, String>, response: Response) {
        val allowed = setOf("content-range", "accept-ranges", "etag", "last-modified", "expires")
        headers.forEach { (name, value) ->
            if (name.lowercase() in allowed &&
                value.length <= MAX_RESPONSE_HEADER_LENGTH &&
                !value.contains('\r') && !value.contains('\n')
            ) {
                response.addHeader(name, value)
            }
        }
    }

    private fun textResponse(status: Response.IStatus, message: String): Response =
        newFixedLengthResponse(status, "text/plain; charset=utf-8", message)

    private data class RelayStatus(
        private val code: Int,
        private val reason: String
    ) : Response.IStatus {
        override fun getRequestStatus(): Int = code
        override fun getDescription(): String = reason.ifBlank { "Relay response" }
    }

    companion object {
        private const val MAX_PLAYLIST_BYTES = 2 * 1024 * 1024
        private const val MAX_RESPONSE_HEADER_LENGTH = 1024

        private fun createSessionToken(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }
}
