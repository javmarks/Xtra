package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.Proxy

/**
 * Playback transport selected by Xtra. The relay must never silently substitute a
 * direct OkHttp connection for a different playback transport or proxy route.
 */
internal enum class HlsRelayPlaybackRoute {
    DIRECT_OKHTTP,
    CUSTOM_PROXY,
    STREAM_PROXY,
    CRONET,
    HTTP_ENGINE,
    UNKNOWN
}

/**
 * Current relay policy is deliberately direct-only. A configured HTTP proxy may resolve
 * the destination remotely, so device-side DNS validation cannot guarantee the final IP.
 */
internal object HlsRelayNetworkRoutePolicy {

    fun classifyPlaybackRoute(
        networkLibrary: String,
        okhttpLibrary: String,
        cronetLibrary: String,
        httpEngineLibrary: String,
        customProxyActive: Boolean,
        streamProxyActive: Boolean
    ): HlsRelayPlaybackRoute = when {
        networkLibrary != okhttpLibrary -> when (networkLibrary) {
            cronetLibrary -> HlsRelayPlaybackRoute.CRONET
            httpEngineLibrary -> HlsRelayPlaybackRoute.HTTP_ENGINE
            else -> HlsRelayPlaybackRoute.UNKNOWN
        }
        streamProxyActive -> HlsRelayPlaybackRoute.STREAM_PROXY
        customProxyActive -> HlsRelayPlaybackRoute.CUSTOM_PROXY
        else -> HlsRelayPlaybackRoute.DIRECT_OKHTTP
    }

    fun requireRelayCompatible(route: HlsRelayPlaybackRoute) {
        require(route == HlsRelayPlaybackRoute.DIRECT_OKHTTP) {
            "HLS relay is unavailable for the selected playback network route"
        }
    }

    fun requireDirectRoute(configuredProxy: Proxy?, selectedProxies: List<Proxy>) {
        require(configuredProxy == null || configuredProxy == Proxy.NO_PROXY) {
            "HLS relay requires a direct network route"
        }
        require(selectedProxies.isNotEmpty() && selectedProxies.all { it == Proxy.NO_PROXY }) {
            "HLS relay requires a direct network route"
        }
    }
}
