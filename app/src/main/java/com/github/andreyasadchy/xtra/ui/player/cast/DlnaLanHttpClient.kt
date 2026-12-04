package com.github.andreyasadchy.xtra.ui.player.cast

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/**
 * Tiny HTTP/1.1 client for UPnP endpoints on the user's private IPv4 LAN.
 * It deliberately bypasses URLConnection's global cleartext policy only for
 * validated numeric private addresses; redirects and other destinations are refused.
 */
internal object DlnaLanHttpClient {
    data class Response(
        val statusCode: Int,
        val headers: Map<String, String>,
        val body: ByteArray
    ) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    fun get(uri: URI, connectTimeoutMs: Int, readTimeoutMs: Int, maxBodyBytes: Int): Response =
        request(uri, "GET", emptyMap(), ByteArray(0), connectTimeoutMs, readTimeoutMs, maxBodyBytes)

    fun post(
        uri: URI,
        headers: Map<String, String>,
        body: ByteArray,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        maxBodyBytes: Int
    ): Response = request(uri, "POST", headers, body, connectTimeoutMs, readTimeoutMs, maxBodyBytes)

    internal fun validatedRequestHeaders(
        host: String,
        port: Int,
        method: String,
        headers: Map<String, String>,
        bodySize: Int
    ): Map<String, String> {
        require(port in 1..65535)
        require(method == "GET" || method == "POST")
        require(bodySize >= 0)
        val requestHeaders = linkedMapOf(
            "Host" to if (port == 80) host else "$host:$port",
            "Connection" to "close",
            "Accept" to "*/*"
        )
        val seenHeaderNames = requestHeaders.keys.mapTo(mutableSetOf()) { it.lowercase() }
        headers.forEach { (name, value) ->
            require(name.matches(Regex("[A-Za-z0-9-]{1,64}")))
            require(!name.equals("Host", true) &&
                !name.equals("Connection", true) &&
                !name.equals("Content-Length", true) &&
                !name.equals("Transfer-Encoding", true)
            ) { "Reserved LAN HTTP header" }
            require(seenHeaderNames.add(name.lowercase())) { "Duplicate LAN HTTP request header" }
            require(value.length <= 4096 && value.none { it.code < 0x20 || it.code == 0x7f }) {
                "Invalid LAN HTTP header value"
            }
            requestHeaders[name] = value
        }
        if (method == "POST") {
            requestHeaders["Content-Length"] = bodySize.toString()
        }
        return requestHeaders
    }

    private fun request(
        uri: URI,
        method: String,
        headers: Map<String, String>,
        body: ByteArray,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        maxBodyBytes: Int
    ): Response {
        require(method == "GET" || method == "POST")
        require(connectTimeoutMs in 1..MAX_TIMEOUT_MS && readTimeoutMs in 1..MAX_TIMEOUT_MS)
        require(maxBodyBytes in 0..MAX_BODY_BYTES)
        val host = uri.host ?: throw IllegalArgumentException("Missing LAN host")
        require(uri.scheme.equals("http", true) && isPrivateIpv4(host)) {
            "Only private IPv4 HTTP endpoints are permitted"
        }
        require(uri.userInfo == null && uri.fragment == null)
        val port = if (uri.port == -1) 80 else uri.port
        require(port in 1..65535)
        val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") +
            (uri.rawQuery?.let { "?$it" } ?: "")
        require(path.startsWith("/") && path.all { it.code in 0x21..0x7e })

        val requestHeaders = validatedRequestHeaders(host, port, method, headers, body.size)

        Socket().use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getByName(host), port), connectTimeoutMs)
            socket.soTimeout = readTimeoutMs
            socket.tcpNoDelay = true
            val output = socket.getOutputStream()
            val head = buildString {
                append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                requestHeaders.forEach { (name, value) ->
                    append(name).append(": ").append(value).append("\r\n")
                }
                append("\r\n")
            }.toByteArray(Charsets.US_ASCII)
            output.write(head)
            if (body.isNotEmpty()) output.write(body)
            output.flush()

            val input = BufferedInputStream(socket.getInputStream())
            val statusLine = readLine(input, MAX_HEADER_BYTES)
            val statusMatch = Regex("HTTP/1\\.[01] ([0-9]{3})(?: .*)?").matchEntire(statusLine)
                ?: throw IllegalStateException("Invalid LAN HTTP status")
            val status = statusMatch.groupValues[1].toInt()
            val responseHeaders = linkedMapOf<String, String>()
            var headerBytes = statusLine.length + 2
            while (true) {
                val line = readLine(input, MAX_HEADER_BYTES - headerBytes)
                headerBytes += line.length + 2
                if (headerBytes > MAX_HEADER_BYTES) throw IllegalStateException("LAN HTTP headers too large")
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon <= 0) throw IllegalStateException("Invalid LAN HTTP header")
                val rawName = line.substring(0, colon)
                if (!rawName.matches(Regex("""[A-Za-z0-9!#$%&'*+.^_`|~-]{1,64}"""))) {
                    throw IllegalStateException("Invalid LAN HTTP header name")
                }
                val name = rawName.lowercase()
                val value = line.substring(colon + 1).trim()
                if (value.any { it.code < 0x20 || it.code == 0x7f } ||
                    responseHeaders.containsKey(name)
                ) {
                    throw IllegalStateException("Invalid or duplicate LAN HTTP header")
                }
                responseHeaders[name] = value
            }
            if (status in 300..399) throw IllegalStateException("LAN HTTP redirects are not allowed")
            val transferEncoding = responseHeaders["transfer-encoding"].orEmpty()
            require(transferEncoding.isEmpty() || transferEncoding.equals("chunked", true)) {
                "Unsupported LAN HTTP transfer encoding"
            }
            val rawContentLength = responseHeaders["content-length"]
            val contentLength = rawContentLength?.toLongOrNull()
            require(rawContentLength == null || contentLength != null) {
                "Invalid LAN HTTP content length"
            }
            require(transferEncoding.isEmpty() || contentLength == null) {
                "Ambiguous LAN HTTP response framing"
            }
            require(contentLength == null || contentLength in 0..maxBodyBytes.toLong()) {
                "LAN HTTP response too large"
            }
            val responseBody = when {
                status == 204 || status == 304 -> ByteArray(0)
                transferEncoding.equals("chunked", true) -> readChunked(input, maxBodyBytes)
                contentLength != null -> readExactly(input, contentLength.toInt())
                else -> readToEnd(input, maxBodyBytes)
            }
            return Response(status, responseHeaders, responseBody)
        }
    }

    private fun readLine(input: InputStream, remaining: Int): String {
        require(remaining > 0)
        val bytes = ByteArrayOutputStream()
        var previous = -1
        while (bytes.size() <= remaining) {
            val value = input.read()
            if (value == -1) throw IllegalStateException("Unexpected end of LAN HTTP headers")
            if (previous == 13 && value == 10) {
                val line = bytes.toByteArray()
                return line.toString(Charsets.US_ASCII).dropLast(1)
            }
            bytes.write(value)
            previous = value
        }
        throw IllegalStateException("LAN HTTP header line too long")
    }

    private fun readExactly(input: InputStream, length: Int): ByteArray {
        val result = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(result, offset, length - offset)
            if (count < 0) throw IllegalStateException("Truncated LAN HTTP response")
            offset += count
        }
        return result
    }

    private fun readToEnd(input: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream(minOf(limit, 16 * 1024))
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return output.toByteArray()
            require(output.size() + count <= limit) { "LAN HTTP response too large" }
            output.write(buffer, 0, count)
        }
    }

    internal fun readChunked(input: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream(minOf(limit, 16 * 1024))
        while (true) {
            val line = readLine(input, MAX_HEADER_BYTES)
            // Accept only the hexadecimal chunk-size token. Chunk extensions are
            // unnecessary for UPnP responses and are rejected rather than parsed loosely.
            if (!line.matches(Regex("[0-9A-Fa-f]{1,16}"))) {
                throw IllegalStateException("Invalid chunk size")
            }
            val size = line.toLongOrNull(16)
                ?: throw IllegalStateException("Invalid chunk size")
            if (size == 0L) {
                // Consume optional trailer headers, bounded and validated like normal headers.
                var total = 0
                val trailerNames = mutableSetOf<String>()
                while (true) {
                    val trailer = readLine(input, MAX_HEADER_BYTES - total)
                    total += trailer.length + 2
                    if (total > MAX_HEADER_BYTES) throw IllegalStateException("Chunk trailers too large")
                    if (trailer.isEmpty()) break
                    val colon = trailer.indexOf(':')
                    if (colon <= 0) throw IllegalStateException("Invalid chunk trailer")
                    val name = trailer.substring(0, colon)
                    if (!name.matches(Regex("""[A-Za-z0-9!#$%&'*+.^_`|~-]{1,64}"""))) {
                        throw IllegalStateException("Invalid chunk trailer name")
                    }
                    val normalizedName = name.lowercase()
                    if (normalizedName in FORBIDDEN_TRAILER_HEADERS ||
                        !trailerNames.add(normalizedName)
                    ) {
                        throw IllegalStateException("Forbidden or duplicate chunk trailer")
                    }
                    val value = trailer.substring(colon + 1)
                    if (value.any { it.code < 0x20 || it.code == 0x7f }) {
                        throw IllegalStateException("Invalid chunk trailer value")
                    }
                }
                return output.toByteArray()
            }
            require(size <= limit.toLong() - output.size()) { "LAN HTTP response too large" }
            val chunk = readExactly(input, size.toInt())
            output.write(chunk)
            if (input.read() != 13 || input.read() != 10) {
                throw IllegalStateException("Invalid chunk terminator")
            }
        }
    }

    private fun isPrivateIpv4(host: String): Boolean {
        if (!host.matches(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))) return false
        val address = try { InetAddress.getByName(host) } catch (_: Exception) { return false }
        return address is Inet4Address && address.isSiteLocalAddress &&
            !address.isLoopbackAddress && !address.isLinkLocalAddress &&
            !address.isAnyLocalAddress && address.hostAddress == host
    }

    private val FORBIDDEN_TRAILER_HEADERS = setOf(
        "content-length", "transfer-encoding", "host", "connection", "trailer"
    )
    private const val MAX_TIMEOUT_MS = 5_000
    private const val MAX_HEADER_BYTES = 16 * 1024
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024
}
