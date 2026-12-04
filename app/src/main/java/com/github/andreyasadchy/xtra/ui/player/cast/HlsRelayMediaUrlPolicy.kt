package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

/**
 * Restricts renderer media requests to an opaque resource hosted by this Xtra relay session.
 * Comparing the exact relay authority prevents the renderer from being directed to arbitrary
 * internet/LAN URLs through AVTransport.
 */
internal object HlsRelayMediaUrlPolicy {

    fun isAllowed(mediaUrl: String, relayBaseUrl: URI): Boolean {
        val media = try { URI(mediaUrl) } catch (_: Exception) { return false }
        if (!media.scheme.equals("http", true) ||
            media.userInfo != null ||
            media.query != null ||
            media.fragment != null ||
            media.rawPath.isNullOrBlank()
        ) return false

        if (!relayBaseUrl.scheme.equals("http", true) ||
            relayBaseUrl.userInfo != null ||
            relayBaseUrl.query != null ||
            relayBaseUrl.fragment != null ||
            relayBaseUrl.rawPath.orEmpty().let { it.isNotEmpty() && it != "/" } ||
            relayBaseUrl.port !in 1..65535 ||
            media.port !in 1..65535
        ) return false

        val relayHost = relayBaseUrl.host ?: return false
        val mediaHost = media.host ?: return false
        if (!relayHost.equals(mediaHost, ignoreCase = true) ||
            effectivePort(media) != effectivePort(relayBaseUrl)
        ) return false

        if (!isPrivateNumericIpv4(relayHost)) return false

        val segments = media.rawPath.split('/').filter { it.isNotEmpty() }
        return segments.size == 2 &&
            segments.all { segment ->
                segment.length == 32 && segment.all {
                    it in '0'..'9' || it in 'a'..'f'
                }
            }
    }

    private fun effectivePort(uri: URI): Int =
        if (uri.port >= 0) uri.port else 80

    private fun isPrivateNumericIpv4(host: String): Boolean {
        if (!host.matches(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))) return false
        val address = try { InetAddress.getByName(host) } catch (_: Exception) { return false }
        return address is Inet4Address &&
            address.isSiteLocalAddress &&
            !address.isLoopbackAddress &&
            !address.isLinkLocalAddress &&
            !address.isAnyLocalAddress &&
            address.hostAddress == host
    }
}
