package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.URI
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsRelayMediaUrlPolicyTest {

    private val relayBase = URI("http://192.168.1.20:49152")

    @Test
    fun acceptsOnlyOpaqueResourcesOnTheSamePrivateRelayAuthority() {
        assertTrue(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://192.168.1.20:49152/0123456789abcdef0123456789abcdef/0123456789abcdef0123456789abcdef",
                relayBase
            )
        )
    }

    @Test
    fun rejectsExternalHostsAndOtherLanDevices() {
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "https://cdn.example.test/master.m3u8",
                relayBase
            )
        )
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://192.168.1.21:49152/0123456789abcdef/0123456789abcdef",
                relayBase
            )
        )
    }

    @Test
    fun rejectsWrongPortAndNonOpaquePaths() {
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://192.168.1.20:49153/0123456789abcdef/0123456789abcdef",
                relayBase
            )
        )
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://192.168.1.20:49152/master.m3u8",
                relayBase
            )
        )
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://192.168.1.20:49152/a/b/c",
                relayBase
            )
        )
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://192.168.1.20:49152/short/0123456789abcdef0123456789abcdef",
                relayBase
            )
        )
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://192.168.1.20:49152/0123456789ABCDEF0123456789ABCDEF/0123456789abcdef0123456789abcdef",
                relayBase
            )
        )
    }

    @Test
    fun rejectsRelayBaseWithUnexpectedPathOrInvalidPort() {
        val media = "http://192.168.1.20:49152/0123456789abcdef0123456789abcdef/0123456789abcdef0123456789abcdef"
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                media,
                URI("http://192.168.1.20:49152/unexpected")
            )
        )
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://192.168.1.20/0123456789abcdef0123456789abcdef/0123456789abcdef0123456789abcdef",
                relayBase
            )
        )
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://192.168.1.20:70000/0123456789abcdef0123456789abcdef/0123456789abcdef0123456789abcdef",
                relayBase
            )
        )
    }

    @Test
    fun rejectsCredentialsQueriesFragmentsAndLoopbackRelayBases() {
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://user@192.168.1.20:49152/a/b",
                relayBase
            )
        )
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://192.168.1.20:49152/a/b?redirect=https://example.test",
                relayBase
            )
        )
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://192.168.1.20:49152/a/b#fragment",
                relayBase
            )
        )
        assertFalse(
            HlsRelayMediaUrlPolicy.isAllowed(
                "http://127.0.0.1:49152/a/b",
                URI("http://127.0.0.1:49152")
            )
        )
    }
}
