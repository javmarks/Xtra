package com.github.andreyasadchy.xtra.ui.player.cast

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class HlsRelayStreamCopierTest {

    @Test
    fun copiesLargeResponseUsingSmallFixedBuffer() {
        val source = ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
        val output = ByteArrayOutputStream()

        val copied = HlsRelayStreamCopier.copy(
            ByteArrayInputStream(source),
            output,
            bufferSize = 8 * 1024
        )

        assertEquals(source.size.toLong(), copied)
        assertArrayEquals(source, output.toByteArray())
    }

    @Test
    fun stopsWhenClientDisconnects() {
        val output = ByteArrayOutputStream()
        var checks = 0

        try {
            HlsRelayStreamCopier.copy(
                ByteArrayInputStream(ByteArray(1024 * 1024)),
                output,
                bufferSize = 1024,
                isCancelled = { ++checks > 2 }
            )
            fail("Expected cancellation")
        } catch (_: InterruptedIOException) {
            // Expected: cancellation must stop further upstream copying.
        }

        assertEquals(2 * 1024L, output.size().toLong())
    }

    @Test
    fun rejectsUnboundedBufferSizes() {
        try {
            HlsRelayStreamCopier.copy(
                ByteArrayInputStream(byteArrayOf(1)),
                ByteArrayOutputStream(),
                bufferSize = 1024 * 1024
            )
            fail("Expected invalid buffer size")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
