package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Session-scoped mapping between unguessable local resource IDs and upstream HLS URLs.
 *
 * Repeated playlist refreshes reuse IDs for resources already registered. The HTTP
 * server must require the session ID and resource ID on every request and discard
 * this registry when casting stops. Upstream signed URLs never appear in TV URLs.
 */
internal class HlsRelayResourceRegistry(
    private val maxResources: Int = DEFAULT_MAX_RESOURCES,
    private val random: SecureRandom = SecureRandom()
) {
    private val resources = ConcurrentHashMap<String, URI>()
    private val tokensByResource = ConcurrentHashMap<URI, String>()

    init {
        require(maxResources > 0)
    }

    @Synchronized
    fun register(upstream: URI): String {
        require(upstream.scheme.equals("http", ignoreCase = true) ||
            upstream.scheme.equals("https", ignoreCase = true)) {
            "Only HTTP(S) resources can be relayed"
        }
        require(!upstream.host.isNullOrBlank() && upstream.userInfo == null) {
            "Resource URL must have a host and cannot contain user information"
        }

        tokensByResource[upstream]?.let { return it }
        check(resources.size < maxResources) { "Relay resource limit reached" }

        val tokenBytes = ByteArray(TOKEN_BYTES)
        var token: String
        do {
            random.nextBytes(tokenBytes)
            token = tokenBytes.joinToString("") { byte ->
                "%02x".format(byte.toInt() and 0xff)
            }
        } while (resources.putIfAbsent(token, upstream) != null)

        tokensByResource[upstream] = token
        return token
    }

    fun resolve(token: String): URI? = resources[token]

    @Synchronized
    fun clear() {
        resources.clear()
        tokensByResource.clear()
    }

    val size: Int
        get() = resources.size

    companion object {
        private const val TOKEN_BYTES = 16
        const val DEFAULT_MAX_RESOURCES = 4096
    }
}
