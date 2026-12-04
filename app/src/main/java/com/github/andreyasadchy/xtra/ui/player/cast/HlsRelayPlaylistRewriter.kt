package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.URI
import java.net.URISyntaxException

/**
 * Rewrites remote resource references in an HLS playlist to session-scoped local relay URLs.
 *
 * The caller owns URL validation, session tokens, network requests and response streaming.
 * This class deliberately performs no I/O and keeps no playlist or segment data in memory.
 */
internal object HlsRelayPlaylistRewriter {
    private val uriAttribute = Regex("""(?i)(\\bURI\\s*=\\s*")([^"]*)(")""")

    /**
     * @param playlist HLS playlist text as received from the upstream server.
     * @param playlistUrl absolute URL of the playlist, used to resolve relative references.
     * @param localUrlForRemote maps an absolute HTTP(S) resource URI to a local relay URL.
     *
     * URI attributes in tags (KEY, SESSION-KEY, MAP, MEDIA, I-FRAME-STREAM-INF,
     * PART, PRELOAD-HINT, RENDITION-REPORT, etc.) and ordinary resource lines
     * are rewritten. Other tag text and line ordering are preserved.
     */
    fun rewrite(
        playlist: String,
        playlistUrl: String,
        localUrlForRemote: (URI) -> String
    ): String {
        val baseUri = URI(playlistUrl)
        require(baseUri.scheme.equals("http", ignoreCase = true) ||
            baseUri.scheme.equals("https", ignoreCase = true)) {
            "Playlist URL must use HTTP or HTTPS"
        }

        return playlist.lineSequence().joinToString("\n") { line ->
            if (line.isBlank()) {
                line
            } else if (line.startsWith("#")) {
                uriAttribute.replace(line) { match ->
                    val original = match.groupValues[2]
                    val rewritten = rewriteReference(baseUri, original, localUrlForRemote)
                    match.groupValues[1] + rewritten + match.groupValues[3]
                }
            } else {
                rewriteReference(baseUri, line.trim(), localUrlForRemote)
            }
        }
    }

    private fun rewriteReference(
        baseUri: URI,
        reference: String,
        localUrlForRemote: (URI) -> String
    ): String {
        if (reference.isEmpty()) return reference

        val resolved = try {
            baseUri.resolve(URI(reference))
        } catch (_: URISyntaxException) {
            // Keep malformed references intact; the relay layer can report them.
            return reference
        } catch (_: IllegalArgumentException) {
            return reference
        }

        val scheme = resolved.scheme
        return if (scheme.equals("http", ignoreCase = true) ||
            scheme.equals("https", ignoreCase = true)
        ) {
            localUrlForRemote(resolved)
        } else {
            reference
        }
    }
}
