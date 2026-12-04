package com.github.andreyasadchy.xtra.ui.player.cast

import okhttp3.Call
import okhttp3.Request
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.URI
import java.net.Proxy

/**
 * Executes registered HLS resource requests with an injected OkHttp Call.Factory.
 *
 * The caller must inject a client configured for the same network/proxy route that Xtra
 * selected for this playback session. Do not pass Xtra's BODY-logging client in debug builds.
 */
internal class OkHttpHlsRelayUpstreamFetcher(
    callFactory: Call.Factory,
    private val userAgent: String? = null
) : HlsRelayHttpServer.UpstreamFetcher {

    private val sourceClient: OkHttpClient = callFactory as? OkHttpClient
        ?: throw IllegalArgumentException("Relay requires an OkHttpClient with enforceable DNS policy")

    // Clone the selected OkHttp client so its proxy, authentication, timeouts, and
    // connection settings remain intact while validated DNS answers are pinned.
    // Unknown Call.Factory implementations fail closed until they provide equivalent
    // connection-time DNS validation.
    private val safeCallFactory: Call.Factory = sourceClient.newBuilder()
        .dns(HlsRelayPublicHostDns())
        .build()

    @Throws(IOException::class)
    override fun fetch(
        uri: URI,
        requestHeaders: Map<String, String>
    ): HlsRelayHttpServer.UpstreamResponse {
        // A proxy may resolve the destination outside this device, bypassing the
        // validated DNS answers. Until a proxy-side destination policy is available,
        // reject proxied routes rather than silently bypassing or weakening Xtra's route.
        try {
            val selected = sourceClient.proxySelector.select(uri)
            if (selected.isEmpty() ||
                (sourceClient.proxy != null && sourceClient.proxy != Proxy.NO_PROXY) ||
                selected.any { it != Proxy.NO_PROXY }
            ) {
                throw IOException("HLS relay currently requires a direct network route")
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Unable to verify relay network route", e)
        }

        try {
            HlsRelayPublicHostPolicy.requirePublicHttpTarget(uri)
        } catch (e: IllegalArgumentException) {
            throw IOException("Relay target rejected by host policy", e)
        }

        val request = Request.Builder()
            .url(uri.toASCIIString())
            .apply {
                userAgent?.takeIf { it.isNotBlank() }?.let { header("User-Agent", it) }
                requestHeaders.forEach { (name, value) ->
                    // The request header map is already allowlisted; retain a second
                    // defensive boundary at the network adapter.
                    when (name.lowercase()) {
                        "range", "if-range", "accept", "accept-encoding" -> header(name, value)
                    }
                }
            }
            .get()
            .build()

        val response = safeCallFactory.newCall(request).execute()
        val body = response.body
        if (body == null) {
            response.close()
            throw IOException("Upstream response has no body")
        }

        val responseHeaders = linkedMapOf<String, String>()
        for (name in listOf("Content-Range", "Accept-Ranges", "ETag", "Last-Modified", "Expires")) {
            response.header(name)?.let { responseHeaders[name] = it }
        }

        return HlsRelayHttpServer.UpstreamResponse(
            statusCode = response.code,
            reason = response.message,
            contentType = body.contentType()?.toString(),
            contentLength = body.contentLength(),
            headers = responseHeaders,
            body = body.byteStream()
        )
    }
}
