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
        val hasAvTransport: Boolean
            get() = device.avTransportControlUrl != null
    }

    private val discovery = DlnaRendererDiscovery(context)
    var lastDiagnostic: String = "Discovery has not run"
        private set

    fun discover(timeoutMs: Int = DEFAULT_SCAN_TIMEOUT_MS): List<Renderer> {
        require(timeoutMs in 1..MAX_SCAN_TIMEOUT_MS)
        val discoveredResponses = discovery.discover(timeoutMs)
        val responses = discoveredResponses.take(MAX_RENDERERS_TO_DESCRIBE)
        if (responses.isEmpty()) {
            lastDiagnostic = discovery.lastDiagnostic
            return emptyList()
        }
        var descriptionsFetched = 0
        var descriptionFailures = 0
        var lastDescriptionFailure = ""
        var avTransportFound = 0
        val deadline = System.nanoTime() + DESCRIPTION_BUDGET_MS * 1_000_000L
        val renderers = mutableListOf<Renderer>()

        for (response in responses) {
            val remainingMs = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
            if (remainingMs <= 0) break
            // Connect and read are separate blocking phases. Split the remaining
            // budget between them so a slow renderer cannot consume nearly twice
            // the time left in the description phase.
            val perPhaseTimeoutMs = minOf(MAX_DESCRIPTION_REQUEST_MS, remainingMs / 2)
            if (perPhaseTimeoutMs <= 0) break
            val device = DlnaDeviceDescriptionFetcher.fetch(
                response,
                connectTimeoutMs = perPhaseTimeoutMs,
                readTimeoutMs = perPhaseTimeoutMs
            )
            if (device == null) {
                descriptionFailures++
                lastDescriptionFailure = DlnaDeviceDescriptionFetcher.lastFailure
                continue
            }
            descriptionsFetched++
            val renderer = Renderer(response.uniqueServiceName, device)
            if (renderer.hasAvTransport) avTransportFound++
            renderers += renderer
        }
        lastDiagnostic = when {
            avTransportFound > 0 -> "${responses.size} UPnP device response(s); $descriptionsFetched description(s) fetched; $avTransportFound DLNA renderer(s) found"
            descriptionsFetched > 0 -> "${responses.size} UPnP device response(s); $descriptionsFetched description(s) fetched, but none advertise AVTransport (DLNA playback service)"
            else -> "${responses.size} UPnP response(s); $descriptionFailures description fetch(es) failed. $lastDescriptionFailure"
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
