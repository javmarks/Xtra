package com.github.andreyasadchy.xtra.ui.player.cast

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream

/**
 * Copies an upstream response to a TV connection with a fixed-size memory buffer.
 *
 * The caller owns both streams and their lifecycle. No segment is accumulated in memory.
 * Cancellation is checked between reads so a disconnected TV can stop upstream work.
 */
internal object HlsRelayStreamCopier {
    const val DEFAULT_BUFFER_SIZE = 16 * 1024

    @Throws(IOException::class)
    fun copy(
        input: InputStream,
        output: OutputStream,
        bufferSize: Int = DEFAULT_BUFFER_SIZE,
        isCancelled: () -> Boolean = { false }
    ): Long {
        require(bufferSize in 1..MAX_BUFFER_SIZE) { "Buffer size must be between 1 and $MAX_BUFFER_SIZE bytes" }

        val buffer = ByteArray(bufferSize)
        var totalBytes = 0L

        while (true) {
            if (Thread.currentThread().isInterrupted || isCancelled()) {
                throw InterruptedIOException("HLS relay request cancelled")
            }

            val count = input.read(buffer)
            if (count == -1) return totalBytes
            if (count == 0) continue

            output.write(buffer, 0, count)
            totalBytes += count
        }
    }

    private const val MAX_BUFFER_SIZE = 64 * 1024
}
