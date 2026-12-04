package com.github.andreyasadchy.xtra.ui.player.cast

import okhttp3.Call
import okhttp3.Request
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import java.io.IOException
import java.net.URI
import java.net.Proxy

/**
 * Executes registered HLS resource requests with an injected OkHttp Call.Factory.
 *
 * The caller must inject an OkHttp client whose direct route is permitted for relay use.
 * Proxy routes are deliberately rejected until proxy-side destination validation exists.
 * Do not pass Xtra's BODY-logging client in debug builds.
 */
internal class OkHttpHlsRelayUpstreamFetcher(
    callFactory: Call.Factory,
    playbackRoute: HlsRelayPlaybackRoute,
    private val userAgent: String? = null
) : HlsRelayHttpServer.UpstreamFetcher {

    init {
        HlsRelayNetworkRoutePolicy.requireRelayCompatible(playbackRoute)
    }

    private val sourceClient: OkHttpClient = callFactory as? OkHttpClient
        ?: throw IllegalArgumentException("Relay requires an OkHttpClient with enforceable DNS policy")

    // Clone the source client to retain its timeouts and connection settings while
    // installing connection-time DNS validation. Remove BODY loggers so signed HLS
    // URLs and media payloads are never copied into debug logs by this relay.
    // Proxy routes are rejected below. Unknown Call.Factory implementations fail closed.
    private val safeCallFactory: Call.Factory = sourceClient.newBuilder().apply {
        interceptors().removeAll { it is HttpLoggingInterceptor }
        networkInterceptors().removeAll { it is HttpLoggingInterceptor }
        // Pin the relay's cloned client to direct sockets after the source route has
        // been checked; do not let a mutable system ProxySelector change it later.
        proxy(Proxy.NO_PROXY)
        dns(HlsRelayPublicHostDns())
    }.build()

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
            HlsRelayNetworkRoutePolicy.requireDirectRoute(sourceClient.proxy, selected)
        } catch (e: IllegalArgumentException) {
            throw IOException("HLS relay currently requires a direct network route", e)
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
        val effectiveUri = try {
            URI(response.request.url.toString()).also(HlsRelayPublicHostPolicy::requirePublicHttpTarget)
        } catch (e: Exception) {
            response.close()
            throw IOException("Redirected relay target rejected by host policy", e)
        }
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
            body = body.byteStream(),
            effectiveUri = effectiveUri
        )
    }
}
