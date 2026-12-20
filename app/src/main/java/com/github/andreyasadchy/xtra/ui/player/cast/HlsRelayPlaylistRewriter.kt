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
    private val uriAttribute = Regex("""(?i)(\bURI\s*=\s*")([^"]*)(")""")
    private val nonLineBreak = Regex("""[^\r\n]+""")
    private val hlsVariableReference = Regex("""\{\$[A-Za-z0-9_-]+\}""")

    /**
     * @param playlist HLS playlist text as received from the upstream server.
     * @param playlistUrl absolute URL of the playlist, used to resolve relative references.
     * @param localUrlForRemote maps an absolute HTTP(S) resource URI to a local relay URL.
     *
     * URI attributes in tags (KEY, SESSION-KEY, MAP, MEDIA, I-FRAME-STREAM-INF,
     * PART, PRELOAD-HINT, RENDITION-REPORT, etc.) and ordinary resource lines
     * are rewritten. Other tag text, whitespace and line endings are preserved.
     */
    fun rewrite(
        playlist: String,
        playlistUrl: String,
        localUrlForRemote: (URI) -> String
    ): String {
        // HLS variable substitution (EXT-X-DEFINE / {$name}) needs playlist
        // scope shared across master and child playlists. Until that scope is
        // implemented, reject it rather than forwarding unresolved remote URLs
        // directly to the renderer.
        require(!playlist.lineSequence().any { line ->
            line.trimStart().startsWith("#EXT-X-DEFINE:", ignoreCase = true) ||
                hlsVariableReference.containsMatchIn(line)
        }) { "HLS playlist variables are not supported by the relay" }

        val baseUri = URI(playlistUrl)
        require(baseUri.scheme.equals("http", ignoreCase = true) ||
            baseUri.scheme.equals("https", ignoreCase = true)) {
            "Playlist URL must use HTTP or HTTPS"
        }

        return nonLineBreak.replace(playlist) { match ->
            val line = match.value
            // EXT-X-SESSION-DATA is optional master-playlist metadata, not a
            // playback resource. Some embedded DLNA parsers reject this tag
            // instead of ignoring it, so omit it from the renderer-facing copy.
            if (line.trimStart().startsWith("#EXT-X-SESSION-DATA:", ignoreCase = true)) {
                ""
            } else if (line.startsWith("#")) {
                uriAttribute.replace(line) { attribute ->
                    val original = attribute.groupValues[2]
                    val rewritten = rewriteReference(baseUri, original, localUrlForRemote)
                    attribute.groupValues[1] + rewritten + attribute.groupValues[3]
                }
            } else {
                val leadingWhitespace = line.takeWhile { it.isWhitespace() }
                if (leadingWhitespace.length == line.length) return@replace line
                val trailingWhitespace = line.takeLastWhile { it.isWhitespace() }
                val end = line.length - trailingWhitespace.length
                val reference = line.substring(leadingWhitespace.length, end)
                leadingWhitespace + rewriteReference(baseUri, reference, localUrlForRemote) + trailingWhitespace
            }
        }
    }

    data class DlnaMasterPlaylistResult(
        val playlist: String,
        val variantCount: Int,
        val selectedBandwidth: Long?
    )

    /**
     * Reduce a master playlist to one conservative variant for DLNA renderers
     * that repeatedly fetch the master but never follow its variant references.
     * The child media playlist and all media resources still go through the relay.
     */
    fun simplifyMasterPlaylistForDlna(playlist: String): DlnaMasterPlaylistResult {
        val lines = playlist.lineSequence().map { it.trim() }.toList()
        data class Variant(val tag: String, val uri: String, val bandwidth: Long?, val hasVideo: Boolean)
        val variants = mutableListOf<Variant>()
        var index = 0
        while (index < lines.size) {
            val tag = lines[index]
            if (tag.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                var uriIndex = index + 1
                while (uriIndex < lines.size &&
                    (lines[uriIndex].isBlank() || lines[uriIndex].startsWith("#"))
                ) uriIndex++
                if (uriIndex < lines.size) {
                    val bandwidth = Regex("""(?:^|,)BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
                        .find(tag.substringAfter(':'))
                        ?.groupValues?.get(1)?.toLongOrNull()
                    // A master can contain audio-only renditions alongside video
                    // variants. Selecting solely by bandwidth can accidentally hand a
                    // DLNA renderer an audio-only playlist, producing sound with a
                    // black picture. Prefer variants explicitly advertising a video
                    // resolution or a recognized video codec; retain the old fallback
                    // when the source provides no video metadata at all.
                    val attributes = tag.substringAfter(':')
                    val resolution = Regex("""(?:^|,)RESOLUTION=\\d+x\\d+""", RegexOption.IGNORE_CASE)
                        .containsMatchIn(attributes)
                    val codecs = Regex("""(?:^|,)CODECS="([^"]+)"""", RegexOption.IGNORE_CASE)
                        .find(attributes)?.groupValues?.get(1).orEmpty()
                    val hasVideoCodec = codecs.split(',').any { codec ->
                        val value = codec.trim().lowercase()
                        listOf("avc1", "avc3", "hvc1", "hev1", "vp09", "vp9", "av01", "dvhe", "dvh1", "mp4v").any(value::startsWith)
                    }
                    variants += Variant(tag, lines[uriIndex], bandwidth, resolution || hasVideoCodec)
                }
            }
            index++
        }
        if (variants.size <= 1) {
            return DlnaMasterPlaylistResult(playlist, variants.size, variants.firstOrNull()?.bandwidth)
        }

        // Prefer the least demanding rendition until the renderer demonstrates
        // that it can follow a multi-variant master playlist.
        val videoVariants = variants.filter { it.hasVideo }
        val candidates = videoVariants.ifEmpty { variants }
        val selected = candidates.minByOrNull { it.bandwidth ?: Long.MAX_VALUE }!!
        val version = lines.firstOrNull { it.startsWith("#EXT-X-VERSION:", ignoreCase = true) }
        val output = buildList {
            add("#EXTM3U")
            if (version != null) add(version)
            add(selected.tag)
            add(selected.uri)
        }.joinToString("\n", postfix = "\n")
        return DlnaMasterPlaylistResult(output, variants.size, selected.bandwidth)
    }

    private fun rewriteReference(
        baseUri: URI,
        reference: String,
        localUrlForRemote: (URI) -> String
    ): String {
        if (reference.isEmpty()) return reference

        val resolved = try {
            // java.net.URI.resolve("?x=1") incorrectly resolves against the parent
            // directory on some supported runtimes; a query-only HLS reference keeps
            // the current playlist path and replaces only its query component.
            if (reference.startsWith("?")) {
                URI(baseUri.scheme, baseUri.authority, baseUri.path, reference.substring(1), null)
            } else baseUri.resolve(URI(reference))
        } catch (e: URISyntaxException) {
            throw IllegalArgumentException("Invalid HLS resource URI", e)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid HLS resource URI", e)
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
