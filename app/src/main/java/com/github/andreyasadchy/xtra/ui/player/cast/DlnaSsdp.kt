package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

/** Minimal SSDP primitives for discovering DLNA media renderers on the local network. */
internal object DlnaSsdp {

    const val MULTICAST_ADDRESS = "239.255.255.250"
    const val PORT = 1900
    const val SEARCH_TARGET = "urn:schemas-upnp-org:device:MediaRenderer:1"
    val SEARCH_TARGETS = buildList {
        add("upnp:rootdevice")
        add("ssdp:all")
        addAll((1..4).map { "urn:schemas-upnp-org:device:MediaRenderer:$it" })
        add("urn:schemas-upnp-org:service:AVTransport:1")
    }

    fun searchRequest(target: String = SEARCH_TARGET): ByteArray {
        require(target in SEARCH_TARGETS)
        return (
            "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: $MULTICAST_ADDRESS:$PORT\r\n" +
                "MAN: \"ssdp:discover\"\r\n" +
                "MX: 2\r\n" +
                "ST: $target\r\n" +
                "\r\n"
            ).toByteArray(Charsets.US_ASCII)
    }

    data class Response(
        val location: URI,
        val searchTarget: String,
        val uniqueServiceName: String
    )

    /**
     * Parse a response without fetching LOCATION. Only plain HTTP URLs on private IPv4
     * hosts are accepted; fetching device descriptions is a separate, bounded operation.
     */
    fun parseResponse(packet: String, sourceAddress: Inet4Address? = null): Response? {
        // SSDP responses are small UDP HTTP messages. Require canonical CRLF framing
        // and cap the decoded packet before parsing any untrusted header values.
        if (packet.length !in 1..MAX_RESPONSE_CHARS ||
            !packet.endsWith("\r\n\r\n") ||
            packet.replace("\r\n", "").any { it == '\r' || it == '\n' }
        ) return null
        val lines = packet.split("\r\n")
        if (!Regex("""^HTTP/1\.[01] 200(?: .*)?$""").matches(lines.firstOrNull().orEmpty())) {
            return null
        }

        val headers = mutableMapOf<String, String>()
        for (line in lines.drop(1)) {
            if (line.isEmpty()) break
            val separator = line.indexOf(':')
            if (separator <= 0) return null
            val rawName = line.substring(0, separator)
            if (!rawName.matches(Regex("""[A-Za-z0-9!#$%&'*+.^_`|~-]{1,64}"""))) return null
            val name = rawName.lowercase()
            val value = line.substring(separator + 1).trim()
            if (value.length > MAX_HEADER_VALUE_LENGTH ||
                value.any { it.code < 0x20 || it.code == 0x7f } ||
                headers.containsKey(name)
            ) return null
            headers[name] = value
        }

        val location = try { URI(headers["location"] ?: return null) } catch (_: Exception) {
            return null
        }
        val host = location.host ?: return null
        if (!location.scheme.equals("http", ignoreCase = true) ||
            location.userInfo != null ||
            (location.port != -1 && location.port !in 1..65535) ||
            location.query != null ||
            location.fragment != null
        ) return null

        // LOCATION must contain a numeric private IPv4 address. Never trigger DNS
        // resolution from an untrusted multicast response.
        if (!host.matches(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))) return null
        val address = try { InetAddress.getByName(host) } catch (_: Exception) { return null }
        if (address !is Inet4Address || !address.isSiteLocalAddress ||
            address.isLoopbackAddress || address.isLinkLocalAddress || address.isAnyLocalAddress ||
            address.hostAddress != host ||
            (sourceAddress != null && sourceAddress.hostAddress != address.hostAddress)
        ) return null

        val st = headers["st"] ?: return null
        if (!SEARCH_TARGETS.any { st.equals(it, ignoreCase = true) }) return null
        val usn = headers["usn"]?.takeIf {
            it.length in 1..512 && it.none { character -> character.isISOControl() }
        } ?: return null
        return Response(location, st, usn)
    }

    private const val MAX_RESPONSE_CHARS = 8 * 1024
    private const val MAX_HEADER_VALUE_LENGTH = 2048
}
