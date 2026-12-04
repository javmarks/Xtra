package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class HlsRelayResourceRegistryTest {

    @Test
    fun mapsOpaqueTokensToOriginalSignedUrlsAndClearsSession() {
        val registry = HlsRelayResourceRegistry()
        val upstream = URI("https://video.example/segment.ts?token=private&sig=abc")

        val token = registry.register(upstream)

        assertNotEquals(upstream.toString(), token)
        assertEquals(upstream, registry.resolve(token))
        assertEquals(1, registry.size)
        assertEquals(token, registry.register(upstream))
        assertEquals(1, registry.size)

        registry.clear()

        assertNull(registry.resolve(token))
        assertEquals(0, registry.size)
    }

    @Test
    fun rejectsNonHttpAndCredentialBearingUrls() {
        val registry = HlsRelayResourceRegistry()

        assertThrows(IllegalArgumentException::class.java) {
            registry.register(URI("file:///private/video.ts"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            registry.register(URI("https://user:password@video.example/segment.ts"))
        }
    }

    @Test
    fun enforcesSessionResourceLimit() {
        val registry = HlsRelayResourceRegistry(maxResources = 1)
        registry.register(URI("https://video.example/one.ts"))

        assertThrows(IllegalStateException::class.java) {
            registry.register(URI("https://video.example/two.ts"))
        }
    }
}
