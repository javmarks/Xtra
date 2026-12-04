package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HlsRelayLanAddressTest {

    private fun candidate(name: String, address: String, up: Boolean = true,
                          loopback: Boolean = false, virtual: Boolean = false) =
        HlsRelayLanAddress.Candidate(
            name, up, loopback, virtual, InetAddress.getByName(address)
        )

    @Test
    fun prefersWifiAddressOverOtherPrivateInterfaces() {
        val selected = HlsRelayLanAddress.selectAddress(
            listOf(
                candidate("eth0", "192.168.1.4"),
                candidate("wlan0", "192.168.1.8")
            )
        )
        assertEquals("192.168.1.8", selected?.hostAddress)
    }

    @Test
    fun ignoresLoopbackLinkLocalPublicAndIpv6Addresses() {
        val selected = HlsRelayLanAddress.selectAddress(
            listOf(
                candidate("wlan0", "127.0.0.1", loopback = true),
                candidate("wlan1", "169.254.1.2"),
                candidate("wlan2", "8.8.8.8"),
                candidate("wlan3", "2001:4860:4860::8888")
            )
        )
        assertNull(selected)
    }

    @Test
    fun ignoresDownAndVirtualInterfaces() {
        val selected = HlsRelayLanAddress.selectAddress(
            listOf(
                candidate("wlan0", "192.168.1.8", up = false),
                candidate("wlan1", "192.168.1.9", virtual = true)
            )
        )
        assertNull(selected)
    }

    @Test
    fun buildsPhoneReachableHttpBaseUrl() {
        val address = InetAddress.getByName("192.168.1.8") as Inet4Address
        assertEquals("http://192.168.1.8:49152", HlsRelayLanAddress.baseUrl(address, 49152))
    }
}
