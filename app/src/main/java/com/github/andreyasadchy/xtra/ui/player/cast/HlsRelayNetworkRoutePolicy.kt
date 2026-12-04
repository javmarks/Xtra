package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.Proxy

/**
 * Current relay policy is deliberately direct-only. A configured HTTP proxy may resolve
 * the destination remotely, so device-side DNS validation cannot guarantee the final IP.
 */
internal object HlsRelayNetworkRoutePolicy {

    fun requireDirectRoute(configuredProxy: Proxy?, selectedProxies: List<Proxy>) {
        require(configuredProxy == null || configuredProxy == Proxy.NO_PROXY) {
            "HLS relay requires a direct network route"
        }
        require(selectedProxies.isNotEmpty() && selectedProxies.all { it == Proxy.NO_PROXY }) {
            "HLS relay requires a direct network route"
        }
    }
}
