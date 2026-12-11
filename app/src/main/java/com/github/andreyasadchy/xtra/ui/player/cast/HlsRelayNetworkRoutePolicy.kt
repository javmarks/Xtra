package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.Proxy

/**
 * Playback transport selected by Xtra. Custom proxy mode rewrites the HLS playlist URL
 * before it reaches the player, so the relay fetches that proxy URL directly. Stream
 * proxy, Cronet and HTTP Engine paths are not yet supported by the relay.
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
 * Custom-proxy playlist URLs are supported because the selected media URI itself points
 * at the configured proxy endpoint. The relay still validates every fetched host and does
 * not silently replace stream-proxy or alternate network-library routes.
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
        require(
            route == HlsRelayPlaybackRoute.DIRECT_OKHTTP ||
                route == HlsRelayPlaybackRoute.CUSTOM_PROXY
        ) {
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
