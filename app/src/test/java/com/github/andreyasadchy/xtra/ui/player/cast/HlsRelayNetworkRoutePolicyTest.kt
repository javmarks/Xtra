package com.github.andreyasadchy.xtra.ui.player.cast

import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy

class HlsRelayNetworkRoutePolicyTest {

    @Test
    fun allowsDirectRoute() {
        HlsRelayNetworkRoutePolicy.requireDirectRoute(null, listOf(Proxy.NO_PROXY))
    }

    @Test
    fun rejectsConfiguredProxy() {
        try {
            HlsRelayNetworkRoutePolicy.requireDirectRoute(
                Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 8080)),
                listOf(Proxy.NO_PROXY)
            )
            fail("Expected configured proxy to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun rejectsProxySelectorResults() {
        try {
            HlsRelayNetworkRoutePolicy.requireDirectRoute(
                null,
                listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("proxy.example", 8080)))
            )
            fail("Expected proxy route to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun rejectsEmptyRouteSelection() {
        try {
            HlsRelayNetworkRoutePolicy.requireDirectRoute(null, emptyList())
            fail("Expected empty route selection to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun permitsOnlyDirectOkHttpPlaybackForRelay() {
        HlsRelayNetworkRoutePolicy.requireRelayCompatible(HlsRelayPlaybackRoute.DIRECT_OKHTTP)
    }

    @Test
    fun rejectsEveryPlaybackRouteThatCouldBeSilentlyBypassed() {
        listOf(
            HlsRelayPlaybackRoute.CUSTOM_PROXY,
            HlsRelayPlaybackRoute.STREAM_PROXY,
            HlsRelayPlaybackRoute.CRONET,
            HlsRelayPlaybackRoute.HTTP_ENGINE,
            HlsRelayPlaybackRoute.UNKNOWN
        ).forEach { route ->
            try {
                HlsRelayNetworkRoutePolicy.requireRelayCompatible(route)
                fail("Expected $route to be rejected")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
        }
    }


}
