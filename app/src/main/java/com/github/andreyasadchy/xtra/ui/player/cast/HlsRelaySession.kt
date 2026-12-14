package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.Inet4Address
import java.net.URI

/**
 * Owns one renderer-facing relay session. It is intentionally explicit and foreground-owned:
 * callers start it only after the user selects Cast and must close it on disconnect/stream change.
 */
internal class HlsRelaySession(
    private val upstream: HlsRelayHttpServer.UpstreamFetcher,
    private val diagnostics: HlsRelayDiagnostics? = null,
    private val localAddress: () -> Inet4Address? = { HlsRelayLanAddress.findAdvertisableAddress() }
) : AutoCloseable {

    private val registry = HlsRelayResourceRegistry()
    private val server = HlsRelayHttpServer(
        registry = registry,
        upstream = upstream,
        diagnostics = diagnostics,
        advertisedBaseUrl = {
            val address = checkNotNull(localAddress()) {
                "No reachable local network address"
            }
            HlsRelayLanAddress.baseUrl(address, serverPort())
        }
    )

    private var started = false
    private var rootPlaylistUrl: String? = null

    @Synchronized
    fun start(masterPlaylistUri: URI): String {
        check(!started) { "Relay session is already started" }
        require(masterPlaylistUri.scheme.equals("http", true) ||
            masterPlaylistUri.scheme.equals("https", true)) {
            "Master playlist must use HTTP or HTTPS"
        }
        require(masterPlaylistUri.host != null && masterPlaylistUri.userInfo == null) {
            "Master playlist URL is invalid"
        }

        return try {
            server.start(SOCKET_READ_TIMEOUT_MS, false)
            started = true
            val resourceId = registry.register(masterPlaylistUri)
            server.resourceUrl(resourceId).also { rootPlaylistUrl = it }
        } catch (error: Exception) {
            // A bind/start failure can happen before started becomes true. Always stop
            // the NanoHTTPD instance and clear session resources before allowing retry.
            started = false
            rootPlaylistUrl = null
            server.closeRelay()
            throw error
        }
    }

    @Synchronized
    fun currentPlaylistUrl(): String? = rootPlaylistUrl

    /** The local HTTP authority used by renderer-facing media URLs. */
    @Synchronized
    fun relayBaseUrl(): URI? {
        val playlist = rootPlaylistUrl?.let { try { URI(it) } catch (_: Exception) { null } }
            ?: return null
        return try {
            URI(playlist.scheme, playlist.userInfo, playlist.host, playlist.port, null, null, null)
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    override fun close() {
        if (!started) return
        started = false
        rootPlaylistUrl = null
        server.closeRelay()
    }

    private fun serverPort(): Int {
        check(started) { "Relay server is not started" }
        return server.listeningPort
    }

    companion object {
        private const val SOCKET_READ_TIMEOUT_MS = 5_000
    }
}
