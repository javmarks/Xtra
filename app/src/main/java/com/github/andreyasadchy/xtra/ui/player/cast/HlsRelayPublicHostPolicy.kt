package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * Validates the syntax and hostname form of URLs learned from untrusted HLS playlists.
 * Address validation is performed by HlsRelayPublicHostDns at connection-time, using
 * the exact address list returned to OkHttp. Avoid a separate DNS lookup here: it would
 * add latency and create a second, potentially different resolution result.
 */
internal object HlsRelayPublicHostPolicy {

    fun requirePublicHttpTarget(uri: URI) {
        require(uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) {
            "Only HTTP(S) relay targets are allowed"
        }
        val host = uri.host?.trim()?.removePrefix("[")?.removeSuffix("]")?.trimEnd('.')?.lowercase()
        require(!host.isNullOrBlank() && uri.userInfo == null) {
            "Relay target must have a host and no embedded credentials"
        }
        require(host != "localhost" && !host.endsWith(".localhost") &&
            !host.endsWith(".local") && !host.endsWith(".internal")) {
            "Local hostnames cannot be relayed"
        }
        // Reject numeric IP literals immediately as well as at connection-time DNS.
        // Domain names remain validated against the exact DNS answer used by OkHttp.
        if (host.matches(Regex("[0-9.]+")) || host.contains(":")) {
            val address = try { InetAddress.getByName(host) } catch (_: Exception) {
                throw IllegalArgumentException("Invalid IP address")
            }
            require(isPublicAddress(address)) { "Relay target must use a public IP address" }
        }

        // The connection-time DNS resolver validates all returned addresses.
    }

    fun requirePublicHost(hostname: String, addresses: List<InetAddress>) {
        val host = hostname.trim().removePrefix("[").removeSuffix("]").trimEnd('.').lowercase()
        require(host.isNotBlank() && host != "localhost" &&
            !host.endsWith(".localhost") && !host.endsWith(".local") &&
            !host.endsWith(".internal")) {
            "Local hostnames cannot be relayed"
        }
        require(addresses.isNotEmpty() && addresses.all(::isPublicAddress)) {
            "Relay target resolves to a non-public address"
        }
    }

    private fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isLinkLocalAddress || address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) return false

        val bytes = address.address
        if (address is Inet4Address) {
            val a = bytes[0].toInt() and 0xff
            val b = bytes[1].toInt() and 0xff
            return when {
                a == 0 || a == 10 || a == 127 -> false
                a == 100 && b in 64..127 -> false // shared address space (100.64/10)
                a == 169 && b == 254 -> false
                a == 172 && b in 16..31 -> false
                a == 192 && b == 0 -> false // IETF protocol assignments
                a == 192 && b == 2 -> false // TEST-NET-1 documentation range
                a == 192 && b == 88 && (bytes[2].toInt() and 0xff) == 99 -> false // deprecated 6to4 relay anycast
                a == 192 && b == 168 -> false
                a == 198 && b in 18..19 -> false // benchmarking
                a == 198 && b == 51 && (bytes[2].toInt() and 0xff) == 100 -> false
                a == 203 && b == 0 && (bytes[2].toInt() and 0xff) == 113 -> false
                a >= 224 -> false
                else -> true
            }
        }

        if (address is Inet6Address) {
            // Unique-local fc00::/7, link-local fe80::/10, and documentation 2001:db8::/32.
            val first = bytes[0].toInt() and 0xff
            val second = bytes[1].toInt() and 0xff
            if ((first and 0xfe) == 0xfc) return false
            if (first == 0xfe && (second and 0xc0) == 0x80) return false
            if (first == 0x20 && second == 0x01 &&
                (bytes[2].toInt() and 0xff) == 0x0d &&
                (bytes[3].toInt() and 0xff) == 0xb8
            ) return false // documentation 2001:db8::/32
            // IETF protocol assignments (2001::/23) and 6to4 (2002::/16)
            // can represent non-public or special-purpose destinations.
            if (first == 0x20 && second == 0x01 &&
                (bytes[2].toInt() and 0xff) <= 0x01
            ) return false
            if (first == 0x20 && second == 0x02) return false
        }
        return true
    }
}
