package com.github.andreyasadchy.xtra.ui.player.cast

import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.FilterInputStream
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
    private val diagnostics: HlsRelayDiagnostics? = null,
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
        val body: InputStream,
        val effectiveUri: URI? = null
    ) : AutoCloseable {
        override fun close() = body.close()
    }

    init {
        require(sessionToken.matches(Regex("[0-9a-f]{32}"))) {
            "Relay session token must be 128-bit lowercase hexadecimal"
        }
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.method != Method.GET) {
            return textResponse(Response.Status.METHOD_NOT_ALLOWED, "GET required")
        }

        // Accept only the exact two-token route. Filtering empty path components would
        // otherwise make duplicate or trailing slashes equivalent to a valid resource URL.
        val path = session.uri
        if (!path.matches(Regex("/[0-9a-f]{32}/[0-9a-f]{32}"))) {
            return textResponse(Response.Status.NOT_FOUND, "Not found")
        }
        val parts = path.substring(1).split('/')
        if (parts[0] != sessionToken) {
            return textResponse(Response.Status.NOT_FOUND, "Not found")
        }

        val upstreamUri = registry.resolve(parts[1])
            ?: return textResponse(Response.Status.NOT_FOUND, "Resource expired")

        val guessedKind = classifyResource(upstreamUri, null)
        diagnostics?.event("TV_GET requestedPath=" + safeDiagnosticPath(upstreamUri.path.orEmpty()))
        val headers = HlsRelayRequestHeaders.upstreamHeaders(session.headers)
        val response = try {
            upstream.fetch(upstreamUri, headers)
        } catch (error: Exception) {
            diagnostics?.relayRequestFailed(guessedKind, error.javaClass.simpleName + ": " + (error.message ?: "no details"))
            // Policy rejections and unexpected adapter failures must become a bounded
            // relay error, not escape the NanoHTTPD request thread.
            return textResponse(RelayStatus(502, "Bad Gateway"), "Upstream request failed")
        }

        val mimeType = response.contentType?.substringBefore(';')?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "application/octet-stream"
        val effectiveUri = response.effectiveUri ?: upstreamUri
        // Twitch/custom-proxy URLs do not always retain media-file extensions. Use
        // the upstream MIME type as well, otherwise real HLS resources are all counted
        // as "other" and the cast can falsely look successful without media payload.
        val kind = classifyResource(effectiveUri, mimeType)
        diagnostics?.event("TV_RESOURCE kind=$kind mime=$mimeType declaredLength=" + response.contentLength +
            " path=" + safeDiagnosticPath(effectiveUri.path.orEmpty()))
        diagnostics?.relayRequest(kind, response.statusCode, response.contentLength, response.statusCode in 200..299)
        // Only successful playlists are consumed and rewritten. Non-success responses,
        // including playlist 4xx/5xx bodies, must remain open for NanoHTTPD to transmit.
        val rewritePlaylist = isPlaylist(upstreamUri, mimeType) ||
            isPlaylist(effectiveUri, mimeType)
        val shouldRewritePlaylist = rewritePlaylist && response.statusCode in 200..299

        var handedOffToNanoHttpd = false
        var playlistStage = "not_started"
        try {
            val body: InputStream
            val length: Long
            val responseMimeType: String
            if (shouldRewritePlaylist) {
                playlistStage = "read_body"
                val playlistBytes = readBounded(response.body, MAX_PLAYLIST_BYTES)
                    ?: return textResponse(RelayStatus(502, "Bad Gateway"), "Playlist exceeds size limit")
                val playlistText = playlistBytes.toString(Charsets.UTF_8)
                diagnostics?.event(describePlaylist(playlistText, playlistBytes.size))
                playlistStage = "rewrite_resources"
                val sessionDataTags = playlistText.lineSequence().count {
                    it.trimStart().startsWith("#EXT-X-SESSION-DATA:", ignoreCase = true)
                }
                if (sessionDataTags > 0) {
                    diagnostics?.event("PLAYLIST_COMPAT removedSessionData=$sessionDataTags")
                }
                val rewrittenResources = HlsRelayPlaylistRewriter.rewrite(
                    playlistText,
                    effectiveUri.toString()
                ) { remoteUri ->
                    val resourceId = registry.register(remoteUri)
                    "${advertisedBaseUrl().trimEnd('/')}/$sessionToken/$resourceId"
                }
                playlistStage = "simplify_master"
                val compatibleMaster = HlsRelayPlaylistRewriter.simplifyMasterPlaylistForDlna(rewrittenResources)
                if (compatibleMaster.variantCount > 1) {
                    diagnostics?.event(
                        "PLAYLIST_COMPAT masterVariants=${compatibleMaster.variantCount} retained=1 selectedBandwidth=${compatibleMaster.selectedBandwidth ?: "unknown"}"
                    )
                }
                val rewritten = compatibleMaster.playlist
                playlistStage = "serialize_playlist"
                val rewrittenBytes = rewritten.toByteArray(Charsets.UTF_8)
                diagnostics?.event("PLAYLIST_REWRITTEN bytes=" + rewrittenBytes.size)
                diagnostics?.event("PLAYLIST_PIPELINE_COMPLETE type=" + if (compatibleMaster.variantCount > 0) "master" else "media")
                body = ByteArrayInputStream(rewrittenBytes)
                length = rewrittenBytes.size.toLong()
                responseMimeType = "application/vnd.apple.mpegurl"
            } else {
                // NanoHTTPD owns the response stream after handoff. Tie its close
                // directly to the upstream response so OkHttp resources are released
                // when the renderer finishes or disconnects.
                body = object : FilterInputStream(response.body) {
                    private var upstreamClosed = false
                    private var bytesRead = 0L

                    private fun closeUpstream() {
                        synchronized(this) {
                            if (upstreamClosed) return
                            upstreamClosed = true
                        }
                        response.close()
                    }

                    private fun recordRead(count: Int) {
                        if (count == -1) {
                            closeUpstream()
                        } else if (count > 0) {
                            diagnostics?.relayBytes(kind, count)
                            bytesRead += count
                            // NanoHTTPD's fixed-length sender stops after the declared
                            // byte count and may never issue a final EOF read.
                            if (response.contentLength >= 0 && bytesRead >= response.contentLength) closeUpstream()
                        }
                    }

                    // Close on EOF, declared content-length completion, or renderer
                    // disconnect. The length check matters because NanoHTTPD may stop
                    // reading immediately after the final fixed-length byte.
                    override fun read(): Int = super.read().also { value ->
                        recordRead(if (value == -1) -1 else 1)
                    }

                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                        super.read(buffer, offset, length).also(::recordRead)

                    override fun close() {
                        closeUpstream()
                    }
                }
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
            handedOffToNanoHttpd = !shouldRewritePlaylist
            return relayResponse
        } catch (error: Exception) {
            if (shouldRewritePlaylist) {
                // Keep diagnostics useful without exposing upstream URLs, query tokens,
                // or exception messages that may contain credentials.
                diagnostics?.event("PLAYLIST_PROCESSING_FAILED stage=$playlistStage type=${error.javaClass.simpleName}")
            }
            return textResponse(RelayStatus(502, "Bad Gateway"), "Unable to process upstream response")
        } finally {
            // A rewritten playlist is fully buffered and can be closed immediately.
            // For streamed bodies, ownership transfers only after the response is
            // successfully constructed and returned to NanoHTTPD. Close on every
            // earlier failure to avoid leaking the upstream OkHttp response.
            if (shouldRewritePlaylist || !handedOffToNanoHttpd) {
                try { response.close() } catch (_: Exception) { }
            }
        }
    }

    fun resourceUrl(resourceId: String): String {
        check(isAlive) { "Relay server must be started before creating resource URLs" }
        return "${advertisedBaseUrl().trimEnd('/')}/$sessionToken/$resourceId"
    }

    fun closeRelay() {
        stop()
        registry.clear()
    }

    /**
     * Records playlist shape without exposing stream URLs, query strings, or credentials.
     * This distinguishes a master playlist from a media playlist and highlights
     * constructs that some embedded DLNA renderers cannot consume.
     */
    private fun describePlaylist(text: String, byteCount: Int): String {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val tags = lines.filter { it.startsWith("#") }
        val resources = lines.filter { !it.startsWith("#") }
        val variants = tags.count { it.startsWith("#EXT-X-STREAM-INF:", true) }
        val audioRenditions = tags.count { it.startsWith("#EXT-X-MEDIA:", true) }
        val hasEndList = tags.any { it.startsWith("#EXT-X-ENDLIST", true) }
        val hasByteRange = tags.any { it.startsWith("#EXT-X-BYTERANGE:", true) }
        val hasMap = tags.any { it.startsWith("#EXT-X-MAP:", true) }
        val hasKey = tags.any { it.startsWith("#EXT-X-KEY:", true) || it.startsWith("#EXT-X-SESSION-KEY:", true) }
        val hasParts = tags.any { it.startsWith("#EXT-X-PART:", true) || it.startsWith("#EXT-X-PRELOAD-HINT:", true) }
        val hasVariables = tags.any { it.startsWith("#EXT-X-DEFINE:", true) }
        val kind = if (variants > 0) "master" else "media"
        val tagNames = tags.mapNotNull { line ->
            if (!line.startsWith("#EXT")) null else line.substringBefore(':').removePrefix("#")
        }.distinct().take(12).joinToString(",")
        return "PLAYLIST_SHAPE type=$kind bytes=$byteCount resourceRefs=${resources.size} variants=$variants audioRenditions=$audioRenditions endList=$hasEndList byteRange=$hasByteRange map=$hasMap encryptionKey=$hasKey lowLatencyParts=$hasParts variables=$hasVariables tags=$tagNames"
    }

    private fun classifyResource(uri: URI, mimeType: String?): String {
        val path = uri.path.orEmpty().lowercase()
        val mime = mimeType.orEmpty().substringBefore(';').trim().lowercase()
        if (path.endsWith(".m3u8") || mime in setOf(
                "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl"
            )
        ) return "playlist"
        if (path.matches(Regex(".*\\.(ts|m4s|mp4|aac|m4a|mp3|cmfv|cmfa|m4v|webm)$")) ||
            mime.startsWith("video/") || mime.startsWith("audio/")
        ) return "segment"
        return "other"
    }

    /** Keep query strings and long opaque token-like path components out of diagnostics. */
    private fun safeDiagnosticPath(path: String): String =
        path.split('/').joinToString("/") { part ->
            if (part.length >= 32 && part.matches(Regex("[A-Za-z0-9_-]+"))) "<redacted>" else part
        }.takeLast(120)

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
            if (count == 0) {
                // InputStream implementations should normally make progress for a
                // non-empty buffer, but some wrappers can return zero. Fall back to
                // a single-byte read so a broken wrapper cannot spin this request thread.
                val singleByte = input.read()
                if (singleByte == -1) return output.toByteArray()
                if (output.size() >= maxBytes) return null
                output.write(singleByte)
                continue
            }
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
        override fun getDescription(): String = "$code ${reason.ifBlank { "Relay response" }}"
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
