package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsRelayPlaylistRewriterTest {

    @Test
    fun rewritesRelativeSegmentsAndUriAttributesAgainstPlaylistUrl() {
        val requested = mutableListOf<String>()
        val playlist = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="../keys/key.bin?sig=K"
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:4.0,
            segments/segment-1.ts?sig=S
            #EXT-X-ENDLIST
        """.trimIndent()

        val rewritten = HlsRelayPlaylistRewriter.rewrite(
            playlist,
            "https://cdn.example/live/index.m3u8?token=master"
        ) { uri ->
            requested += uri.toString()
            "/relay/${requested.size}"
        }

        assertEquals(
            listOf(
                "https://cdn.example/keys/key.bin?sig=K",
                "https://cdn.example/live/init.mp4",
                "https://cdn.example/live/segments/segment-1.ts?sig=S"
            ),
            requested
        )
        assertTrue(rewritten.contains("""URI="/relay/1""""))
        assertTrue(rewritten.contains("""URI="/relay/2""""))
        assertTrue(rewritten.contains("/relay/3"))
        assertTrue(rewritten.contains("#EXTINF:4.0,"))
    }

    @Test
    fun rewritesAbsoluteVariantUrlAndPreservesNonHttpUris() {
        val requested = mutableListOf<String>()
        val playlist = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,URI="https://audio.example/track.m3u8?sig=A"
            #EXT-X-SESSION-KEY:METHOD=AES-128,URI="skd://license/key"
            https://video.example/variant.m3u8?sig=V
        """.trimIndent()

        val rewritten = HlsRelayPlaylistRewriter.rewrite(
            playlist,
            "https://cdn.example/master.m3u8"
        ) { uri: URI ->
            requested += uri.toString()
            "/local/${requested.size}"
        }

        assertEquals(
            listOf(
                "https://audio.example/track.m3u8?sig=A",
                "https://video.example/variant.m3u8?sig=V"
            ),
            requested
        )
        assertTrue(rewritten.contains("""URI="/local/1""""))
        assertTrue(rewritten.contains("""URI="skd://license/key""""))
        assertTrue(rewritten.contains("/local/2"))
    }

    @Test
    fun stripsOptionalSessionDataFromMasterPlaylistButKeepsVariants() {
        val requested = mutableListOf<String>()
        val playlist = """
            #EXTM3U
            #EXT-X-SESSION-DATA:DATA-ID="com.example.info",VALUE="metadata"
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
            variant-720.m3u8
        """.trimIndent()

        val rewritten = HlsRelayPlaylistRewriter.rewrite(
            playlist,
            "https://cdn.example/live/master.m3u8"
        ) { uri ->
            requested += uri.toString()
            "/relay/variant"
        }

        assertTrue(!rewritten.contains("EXT-X-SESSION-DATA"))
        assertTrue(rewritten.contains("#EXT-X-STREAM-INF:BANDWIDTH=2500000"))
        assertTrue(rewritten.contains("/relay/variant"))
        assertEquals(listOf("https://cdn.example/live/variant-720.m3u8"), requested)
    }

    @Test
    fun simplifiesMultiVariantMasterToLowestBandwidthVariant() {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-SESSION-DATA:DATA-ID="metadata",VALUE="ignored"
            #EXT-X-STREAM-INF:BANDWIDTH=450000,RESOLUTION=640x360
            /relay/low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
            /relay/high.m3u8
        """.trimIndent()

        val result = HlsRelayPlaylistRewriter.simplifyMasterPlaylistForDlna(playlist)

        assertEquals(2, result.variantCount)
        assertEquals(450000L, result.selectedBandwidth)
        assertTrue(result.playlist.contains("#EXT-X-VERSION:3"))
        assertTrue(result.playlist.contains("BANDWIDTH=450000"))
        assertTrue(result.playlist.contains("/relay/low.m3u8"))
        assertTrue(!result.playlist.contains("BANDWIDTH=2500000"))
        assertTrue(!result.playlist.contains("SESSION-DATA"))
    }

    @Test
    fun preservesCrLfTrailingNewlineAndResourceLineWhitespace() {
        val playlist = "#EXTM3U\\r\\n  segment.ts?sig=1  \\r\\n"
        val rewritten = HlsRelayPlaylistRewriter.rewrite(
            playlist,
            "https://cdn.example/live/index.m3u8"
        ) { uri ->
            assertEquals("https://cdn.example/live/segment.ts?sig=1", uri.toString())
            "/relay/segment"
        }

        assertEquals("#EXTM3U\\r\\n  /relay/segment  \\r\\n", rewritten)
    }

    @Test
    fun preservesWhitespaceOnlyLinesWithoutAttemptingToRewriteThem() {
        val playlist = "#EXTM3U\\n    \\t  \\nsegment.ts\\n"
        val rewritten = HlsRelayPlaylistRewriter.rewrite(
            playlist,
            "https://cdn.example/live/index.m3u8"
        ) { "/relay/segment" }

        assertEquals("#EXTM3U\\n    \\t  \\n/relay/segment\\n", rewritten)
    }

    @Test
    fun resolvesQueryOnlyReferencesAgainstCurrentPlaylistPath() {
        val rewritten = HlsRelayPlaylistRewriter.rewrite(
            "#EXTM3U\\n#EXT-X-MEDIA:TYPE=AUDIO,URI=\\\"?audio=1\\\"",
            "https://cdn.example/live/audio.m3u8?old=1"
        ) { uri ->
            assertEquals("https://cdn.example/live/audio.m3u8?audio=1", uri.toString())
            "/relay/audio"
        }

        assertTrue(rewritten.contains("""URI="/relay/audio""""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnexpandedHlsVariablesInsteadOfLeakingThemToRenderer() {
        HlsRelayPlaylistRewriter.rewrite(
            "#EXTM3U\\n#EXT-X-DEFINE:NAME=segment,VALUE=part\\n{\${'}.ts\\n",
            "https://cdn.example/live/index.m3u8"
        ) { "/relay/resource" }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnexpandedVariableReferenceEvenWithoutDefineTag() {
        HlsRelayPlaylistRewriter.rewrite(
            "#EXTM3U\\nsegment-{\\$segment}.ts\\n",
            "https://cdn.example/live/index.m3u8"
        ) { "/relay/resource" }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedResourceUriInsteadOfLeavingItForRenderer() {
        HlsRelayPlaylistRewriter.rewrite(
            "#EXTM3U\\nsegments/bad uri.ts\\n",
            "https://cdn.example/live/index.m3u8"
        ) { "/relay/resource" }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedUriAttributeInsteadOfLeavingItForRenderer() {
        HlsRelayPlaylistRewriter.rewrite(
            "#EXTM3U\\n#EXT-X-KEY:METHOD=AES-128,URI=\\\"bad key.bin\\\"\\n",
            "https://cdn.example/live/index.m3u8"
        ) { "/relay/key" }
    }
}
}segment}.ts\\n",
            "https://cdn.example/live/index.m3u8"
        ) { "/relay/resource" }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnexpandedVariableReferenceEvenWithoutDefineTag() {
        HlsRelayPlaylistRewriter.rewrite(
            "#EXTM3U\\nsegment-{\${'}.ts\\n",
            "https://cdn.example/live/index.m3u8"
        ) { "/relay/resource" }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedResourceUriInsteadOfLeavingItForRenderer() {
        HlsRelayPlaylistRewriter.rewrite(
            "#EXTM3U\\nsegments/bad uri.ts\\n",
            "https://cdn.example/live/index.m3u8"
        ) { "/relay/resource" }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedUriAttributeInsteadOfLeavingItForRenderer() {
        HlsRelayPlaylistRewriter.rewrite(
            "#EXTM3U\\n#EXT-X-KEY:METHOD=AES-128,URI=\\\"bad key.bin\\\"\\n",
            "https://cdn.example/live/index.m3u8"
        ) { "/relay/key" }
    }
}
}segment}.ts\\n",
            "https://cdn.example/live/index.m3u8"
        ) { "/relay/resource" }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedResourceUriInsteadOfLeavingItForRenderer() {
        HlsRelayPlaylistRewriter.rewrite(
            "#EXTM3U\\nsegments/bad uri.ts\\n",
            "https://cdn.example/live/index.m3u8"
        ) { "/relay/resource" }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedUriAttributeInsteadOfLeavingItForRenderer() {
        HlsRelayPlaylistRewriter.rewrite(
            "#EXTM3U\\n#EXT-X-KEY:METHOD=AES-128,URI=\\\"bad key.bin\\\"\\n",
            "https://cdn.example/live/index.m3u8"
        ) { "/relay/key" }
    }
}
