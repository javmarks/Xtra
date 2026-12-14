package com.github.andreyasadchy.xtra.ui.player.cast

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Bounded, URL-free diagnostics retained by the playback service after a cast attempt. */
internal class HlsRelayDiagnostics {
    private val events = ArrayDeque<String>()
    private var playlistRequests = 0
    private var segmentRequests = 0
    private var otherRequests = 0
    private var relaySuccesses = 0
    private var relayFailures = 0
    private var bytesServed = 0L
    private var lastTransportState = "not queried"
    private var lastPosition = "not queried"
    private var startedAt = System.currentTimeMillis()
    private var endedAt: Long? = null

    @Synchronized
    fun begin(route: String) {
        events.clear()
        playlistRequests = 0
        segmentRequests = 0
        otherRequests = 0
        relaySuccesses = 0
        relayFailures = 0
        bytesServed = 0L
        lastTransportState = "not queried"
        lastPosition = "not queried"
        startedAt = System.currentTimeMillis()
        endedAt = null
        add("CAST_ATTEMPT route=" + route)
    }

    @Synchronized
    fun event(value: String) = add(value.take(240))

    @Synchronized
    fun relayRequest(kind: String, status: Int, bytes: Long, success: Boolean) {
        when (kind) {
            "playlist" -> playlistRequests++
            "segment" -> segmentRequests++
            else -> otherRequests++
        }
        if (success) relaySuccesses++ else relayFailures++
        if (bytes > 0) bytesServed += bytes
        add("RELAY kind=" + kind + " http=" + status + " bytes=" + bytes + " success=" + success)
    }

    @Synchronized
    fun relayRequestFailed(kind: String, reason: String) {
        when (kind) {
            "playlist" -> playlistRequests++
            "segment" -> segmentRequests++
            else -> otherRequests++
        }
        relayFailures++
        add("RELAY kind=" + kind + " failed=" + reason.take(120))
    }

    @Synchronized
    fun transport(state: String?, position: String? = null) {
        if (state != null) lastTransportState = state.take(80)
        if (position != null) lastPosition = position.take(80)
        add("TV_STATE state=" + (state ?: "unavailable") + " position=" + (position ?: "unavailable"))
    }

    @Synchronized
    fun finish(reason: String) {
        endedAt = System.currentTimeMillis()
        add("CAST_END reason=" + reason.take(160))
    }

    @Synchronized
    fun report(): String {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return buildString {
            appendLine("Xtra DLNA casting diagnostics")
            appendLine("Started: " + format.format(Date(startedAt)))
            endedAt?.let { appendLine("Ended: " + format.format(Date(it))) }
            appendLine("TV transport state: " + lastTransportState)
            appendLine("TV position/duration: " + lastPosition)
            appendLine("Relay requests: playlists=" + playlistRequests + ", segments=" + segmentRequests + ", other=" + otherRequests)
            appendLine("Relay responses: success=" + relaySuccesses + ", failures=" + relayFailures + ", bytesServed=" + bytesServed)
            appendLine("Event trail (oldest first):")
            if (events.isEmpty()) appendLine("No events recorded") else events.forEach { appendLine(it) }
        }.trim()
    }

    private fun add(value: String) {
        val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        events.addLast(stamp + " " + value)
        while (events.size > MAX_EVENTS) events.removeFirst()
    }

    companion object { private const val MAX_EVENTS = 60 }
}
