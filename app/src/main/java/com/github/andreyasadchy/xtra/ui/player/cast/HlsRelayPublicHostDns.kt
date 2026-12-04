package com.github.andreyasadchy.xtra.ui.player.cast

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Resolves each direct upstream hostname once, validates every returned address,
 * and returns that same address list to OkHttp for the connection. This closes the
 * validate-then-resolve-again gap for direct connections.
 *
 * When an HTTP proxy is used, the proxy may resolve the upstream hostname remotely;
 * this DNS guard can only validate hostnames resolved by this device (including the
 * proxy host). Remote proxy deployments must independently enforce destination policy.
 */
internal class HlsRelayPublicHostDns(
    private val delegate: Dns = Dns.SYSTEM
) : Dns {

    @Throws(UnknownHostException::class)
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        try {
            HlsRelayPublicHostPolicy.requirePublicHost(hostname, addresses)
        } catch (e: IllegalArgumentException) {
            throw UnknownHostException("Relay DNS target rejected: $hostname").apply {
                initCause(e)
            }
        }
        return addresses
    }
}
