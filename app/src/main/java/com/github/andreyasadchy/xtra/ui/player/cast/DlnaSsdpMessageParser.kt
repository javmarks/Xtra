package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.URI
import java.util.Locale

/**
 * Small, allocation-bounded parser for SSDP responses to our MediaRenderer search.
 * It deliberately parses only discovery metadata; device descriptions are fetched later
 * by a separate, timeout-bounded component.
 */
internal object DlnaSsdpMessageParser {
    const val SEARCH_TARGET = "urn:schemas-upnp-org:device:MediaRenderer:1"
    const val MULTICAST_ADDRESS = "239.255.255.250"
    const val PORT = 1900
    const val MAX_RESPONSE_BYTES = 16 * 1024

    data class RendererAdvertisement(
        val location: URI,
        val searchTarget: String,
        val uniqueServiceName: String?,
        val server: String?
    )

    fun searchRequest(): ByteArray = (
        "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: $MULTICAST_ADDRESS:$PORT\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: $SEARCH_TARGET\r\n\r\n"
        ).toByteArray(Charsets.US_ASCII)

    fun parseResponse(bytes: ByteArray, length: Int = bytes.size): RendererAdvertisement? {
        if (length !in 1..minOf(bytes.size, MAX_RESPONSE_BYTES)) return null
        val text = try {
            Charsets.US_ASCII.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(bytes, 0, length))
                .toString()
        } catch (_: Exception) {
            return null
        }
        val lines = text.split("\r\n")
        val statusLine = lines.firstOrNull().orEmpty()
        if (statusLine != "HTTP/1.1 200" && !statusLine.startsWith("HTTP/1.1 200 ") &&
            statusLine != "HTTP/1.0 200" && !statusLine.startsWith("HTTP/1.0 200 ")
        ) return null

        val headers = LinkedHashMap<String, String>()
        for (line in lines.drop(1)) {
            if (line.isEmpty()) break
            val separator = line.indexOf(':')
            if (separator <= 0) return null
            val rawName = line.substring(0, separator)
            if (!rawName.matches(Regex("[A-Za-z0-9!#$%&'*+.^_\u0060|~-]{1,64}"))) return null
            val name = rawName.lowercase(Locale.ROOT)
            val value = line.substring(separator + 1).trim()
            if (value.any { it.code < 0x20 || it.code == 0x7f }) return null
            if (name in headers) return null
            if (value.isNotEmpty()) headers[name] = value
        }

        val target = headers["st"] ?: return null
        if (!target.equals(SEARCH_TARGET, ignoreCase = true)) return null
        val location = try { URI(headers["location"] ?: return null) } catch (_: Exception) {
            return null
        }
        if (!location.scheme.equals("http", ignoreCase = true) ||
            location.host.isNullOrBlank() ||
            location.userInfo != null ||
            location.query != null ||
            location.fragment != null ||
            (location.port != -1 && location.port !in 1..65535) ||
            location.path.isNullOrEmpty()
        ) return null

        return RendererAdvertisement(
            location = location,
            searchTarget = target,
            uniqueServiceName = headers["usn"]?.take(MAX_HEADER_VALUE_LENGTH),
            server = headers["server"]?.take(MAX_HEADER_VALUE_LENGTH)
        )
    }

    private const val MAX_HEADER_VALUE_LENGTH = 512
}
