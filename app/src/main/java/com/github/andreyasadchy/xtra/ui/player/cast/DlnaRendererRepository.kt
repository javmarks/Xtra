package com.github.andreyasadchy.xtra.ui.player.cast

import android.content.Context

/**
 * Turns one SSDP scan into renderers with parsed AVTransport endpoints.
 * Call discover() off the main thread; the scan and description fetches are blocking.
 */
internal class DlnaRendererRepository(context: Context) {

    data class Renderer(
        val uniqueServiceName: String,
        val device: DlnaDeviceDescriptionFetcher.Device
    ) {
        val displayName: String
            get() = device.friendlyName
        val canPlayMedia: Boolean
            get() = device.avTransportControlUrl != null
    }

    private val discovery = DlnaRendererDiscovery(context)

    fun discover(timeoutMs: Int = DEFAULT_SCAN_TIMEOUT_MS): List<Renderer> {
        require(timeoutMs in 1..MAX_SCAN_TIMEOUT_MS)
        val responses = discovery.discover(timeoutMs)
            .take(MAX_RENDERERS_TO_DESCRIBE)
        val deadline = System.nanoTime() + DESCRIPTION_BUDGET_MS * 1_000_000L
        val renderers = mutableListOf<Renderer>()

        for (response in responses) {
            val remainingMs = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
            if (remainingMs <= 0) break
            val perRequestMs = minOf(MAX_DESCRIPTION_REQUEST_MS, remainingMs)
            val device = DlnaDeviceDescriptionFetcher.fetch(
                response,
                connectTimeoutMs = perRequestMs,
                readTimeoutMs = perRequestMs
            ) ?: continue
            renderers += Renderer(response.uniqueServiceName, device)
        }
        return renderers
    }

    companion object {
        private const val DEFAULT_SCAN_TIMEOUT_MS = 3_000
        private const val MAX_SCAN_TIMEOUT_MS = 10_000
        private const val MAX_RENDERERS_TO_DESCRIBE = 8
        private const val MAX_DESCRIPTION_REQUEST_MS = 900
        private const val DESCRIPTION_BUDGET_MS = 4_000L
    }
}
