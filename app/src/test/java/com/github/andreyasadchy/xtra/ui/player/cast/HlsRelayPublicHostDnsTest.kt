package com.github.andreyasadchy.xtra.ui.player.cast

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class HlsRelayPublicHostDnsTest {

    @Test
    fun returnsTheExactValidatedAddressList() {
        val resolved = listOf(InetAddress.getByName("8.8.8.8"))
        val dns = HlsRelayPublicHostDns(Dns { resolved })

        assertEquals(resolved, dns.lookup("example.com"))
    }

    @Test
    fun rejectsPrivateAddressBeforeReturningItToOkHttp() {
        val dns = HlsRelayPublicHostDns(Dns {
            listOf(InetAddress.getByName("192.168.1.25"))
        })

        try {
            dns.lookup("example.com")
            fail("Expected private DNS answer to be rejected")
        } catch (_: UnknownHostException) {
            // Expected: the rejected address never reaches OkHttp's connector.
        }
    }


    @Test
    fun rejectsSpecialPurposeIpv6Addresses() {
        listOf(
            "2001:0:1::1",       // IETF protocol assignments
            "2002:0808:0808::1"  // 6to4 can embed an IPv4 destination
        ).forEach { value ->
            val address = InetAddress.getByName(value)
            try {
                HlsRelayPublicHostPolicy.requirePublicHost("example.com", listOf(address))
                fail("Expected special-purpose IPv6 address to be rejected: $value")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
        }
    }

    @Test
    fun rejectsLocalHostnameEvenWhenResolverReturnsPublicAddress() {
        val dns = HlsRelayPublicHostDns(Dns {
            listOf(InetAddress.getByName("8.8.8.8"))
        })

        try {
            dns.lookup("router.local")
            fail("Expected local hostname to be rejected")
        } catch (_: UnknownHostException) {
            // Expected.
        }
    }
}
