package com.github.andreyasadchy.xtra.ui.player.cast

/**
 * Builds a deliberately small upstream header set from an untrusted TV request.
 *
 * Never forwards TV-supplied Authorization, Cookie, Host, proxy, or arbitrary headers.
 * Twitch credentials and upstream request headers must be supplied separately by Xtra.
 */
internal object HlsRelayRequestHeaders {
    private val rangePattern = Regex("""(?i)^bytes=(?:\d*-\d*)(?:,\s*\d*-\d*)*$""")

    fun upstreamHeaders(requestHeaders: Map<String, String>): Map<String, String> {
        val normalized = requestHeaders.entries.associate { it.key.lowercase() to it.value }
        val result = linkedMapOf<String, String>()

        normalized["range"]?.takeIf { value ->
            value.length <= MAX_RANGE_HEADER_LENGTH &&
                rangePattern.matches(value) &&
                value.substringAfter("bytes=", "").split(',').all { part ->
                    val bounds = part.trim().split('-', limit = 2)
                    bounds.size == 2 && (bounds[0].isNotEmpty() || bounds[1].isNotEmpty())
                }
        }?.let { result["Range"] = it }

        normalized["if-range"]?.takeIf { it.length <= MAX_VALIDATOR_LENGTH && !it.contains('\r') && !it.contains('\n') }
            ?.let { result["If-Range"] = it }

        normalized["accept"]?.takeIf { it.length <= MAX_ACCEPT_LENGTH && !it.contains('\r') && !it.contains('\n') }
            ?.let { result["Accept"] = it }

        // Prevent transparent decompression from invalidating byte-range semantics.
        result["Accept-Encoding"] = "identity"
        return result
    }

    private const val MAX_RANGE_HEADER_LENGTH = 256
    private const val MAX_VALIDATOR_LENGTH = 512
    private const val MAX_ACCEPT_LENGTH = 512
}
