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
