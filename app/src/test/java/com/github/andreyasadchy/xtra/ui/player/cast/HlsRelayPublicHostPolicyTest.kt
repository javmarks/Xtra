package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.URI
import org.junit.Assert.fail
import org.junit.Test

class HlsRelayPublicHostPolicyTest {

    @Test
    fun rejectsLoopbackPrivateAndLocalHostnames() {
        listOf(
            "http://127.0.0.1/segment.ts",
            "http://[::1]/segment.ts",
            "http://[fd00::1]/segment.ts",
            "http://10.0.0.8/segment.ts",
            "http://192.168.1.20/segment.ts",
            "http://localhost/segment.ts",
            "http://router.local/segment.ts"
        ).forEach { value ->
            try {
                HlsRelayPublicHostPolicy.requirePublicHttpTarget(URI(value))
                fail("Expected local target to be rejected: $value")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
        }
    }

    @Test
    fun rejectsEmbeddedCredentialsAndNonHttpSchemes() {
        listOf(
            "https://user:password@example.com/segment.ts",
            "file:///etc/passwd",
            "ftp://example.com/segment.ts"
        ).forEach { value ->
            try {
                HlsRelayPublicHostPolicy.requirePublicHttpTarget(URI(value))
                fail("Expected invalid target to be rejected: $value")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
        }
    }
    @Test
    fun rejectsAdditionalReservedIpv4RangesAtResolutionTime() {
        listOf(
            "192.0.2.10",
            "192.88.99.1"
        ).forEach { address ->
            try {
                HlsRelayPublicHostPolicy.requirePublicHost(
                    "cdn.example.test",
                    listOf(java.net.InetAddress.getByName(address))
                )
                fail("Expected reserved address to be rejected: $address")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
        }
    }

}
