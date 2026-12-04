package com.github.andreyasadchy.xtra.ui.player.cast

import android.content.Context

/**
 * Turns one SSDP scan into renderers with parsed AVTransport endpoints.
 * Call discover() off the main thread; the scan and each description fetch are blocking.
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
        return discovery.discover(timeoutMs)
            .take(MAX_RENDERERS_TO_DESCRIBE)
            .mapNotNull { response ->
                val device = DlnaDeviceDescriptionFetcher.fetch(response) ?: return@mapNotNull null
                Renderer(response.uniqueServiceName, device)
            }
    }

    companion object {
        private const val DEFAULT_SCAN_TIMEOUT_MS = 3_000
        private const val MAX_RENDERERS_TO_DESCRIBE = 8
    }
}
