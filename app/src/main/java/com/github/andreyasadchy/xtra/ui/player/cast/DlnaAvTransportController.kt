package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

/**
 * Minimal synchronous AVTransport client. Invoke on Dispatchers.IO.
 * Requests are limited to the renderer's validated private-LAN endpoint.
 */
internal class DlnaAvTransportController(
    private val device: DlnaDeviceDescriptionFetcher.Device,
    private val relayBaseUrl: URI,
    private val post: (URI, Map<String, String>, ByteArray) -> DlnaLanHttpClient.Response = { uri, headers, body ->
        DlnaLanHttpClient.post(uri, headers, body, TIMEOUT_MS, TIMEOUT_MS, MAX_RESPONSE_BYTES)
    }
) {
    @Synchronized
    fun setUriAndPlay(mediaUrl: String, title: String = "Xtra stream"): Boolean {
        val endpoint = device.avTransportControlUrl ?: return false
        if (!isRendererEndpoint(endpoint, device.descriptionUrl)) return false
        if (!HlsRelayMediaUrlPolicy.isAllowed(mediaUrl, relayBaseUrl)) return false
        val mediaUri = try { URI(mediaUrl) } catch (_: Exception) { return false }
        if (send(endpoint, "SetAVTransportURI", DlnaSoapMessageBuilder.setUri(mediaUri.toString(), title)) == null) {
            return false
        }
        val started = send(endpoint, "Play", DlnaSoapMessageBuilder.play()) != null
        if (!started) {
            // SetAVTransportURI may already have switched the receiver into its
            // playback screen. Undo that partial handoff when Play is rejected.
            runCatching { sendAction("Stop", "<InstanceID>0</InstanceID>") }
        }
        return started
    }

    /** Queries the renderer's advertised sink formats without changing playback state. */
    @Synchronized
    fun getSinkProtocolInfo(): List<String>? {
        val endpoint = device.connectionManagerControlUrl ?: return null
        if (!isRendererEndpoint(endpoint, device.descriptionUrl)) return null
        val response = try {
            val result = post(
                endpoint,
                mapOf(
                                        "Content-Type" to "text/xml; charset=\\\"utf-8\\\"",
                    "SOAPAction" to "\\\"urn:schemas-upnp-org:service:ConnectionManager:1#GetProtocolInfo\\\""
                ),
                DlnaSoapMessageBuilder.connectionManagerGetProtocolInfo().toByteArray(Charsets.UTF_8)
            )
            if (result.statusCode !in 200..299) return emptyList()
            result
        } catch (_: Exception) {
            return emptyList()
        }
        return DlnaAvTransportStatusParser.sinkContentFormats(response.body)
    }

    /** Bounded reason the most recent AVTransport status request could not be read. */
    @Volatile
    var lastStatusDiagnostic: String = "No status request attempted"
        private set

    @Volatile
    private var lastRequestDiagnostic: String = "No request attempted"

    @Synchronized
    fun getTransportState(): String? {
        val response = sendActionForResponse("GetTransportInfo", "<InstanceID>0</InstanceID>")
        if (response == null) {
            lastStatusDiagnostic = lastRequestDiagnostic
            return null
        }
        val state = DlnaAvTransportStatusParser.transportState(response.body)
        lastStatusDiagnostic = if (state == null) {
            val contentType = response.header("content-type")
                ?.substringBefore(';')?.take(64)?.filter { it.isLetterOrDigit() || it in "/.+-_" }
                ?: "missing"
            "HTTP " + response.statusCode +
                "; no CurrentTransportState; bytes=" + response.body.size +
                "; contentType=" + contentType +
                "; " + DlnaAvTransportStatusParser.responseShape(response.body)
        } else {
            "HTTP " + response.statusCode + "; state=" + state
        }
        return state
    }

    @Synchronized
    fun getPositionInfo(): DlnaPlaybackPosition? {
        val response = sendActionForResponse("GetPositionInfo", "<InstanceID>0</InstanceID>") ?: return null
        return DlnaAvTransportStatusParser.position(response.body)
    }

    @Synchronized
    fun pause(): Boolean = sendAction("Pause", "<InstanceID>0</InstanceID>")
    @Synchronized
    fun stop(): Boolean = sendAction("Stop", "<InstanceID>0</InstanceID>")
    @Synchronized
    fun play(): Boolean = sendAction("Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")

    @Synchronized
    fun seekToSeconds(seconds: Long): Boolean {
        if (seconds < 0) return false
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val remainder = seconds % 60
        val target = "%02d:%02d:%02d".format(hours, minutes, remainder)
        return sendAction("Seek", "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>$target</Target>")
    }

    private fun sendAction(action: String, arguments: String): Boolean =
        sendActionForResponse(action, arguments) != null

    private fun sendActionForResponse(action: String, arguments: String): DlnaLanHttpClient.Response? {
        val endpoint = device.avTransportControlUrl ?: return null
        if (!isRendererEndpoint(endpoint, device.descriptionUrl)) return null
        return send(endpoint, action, DlnaSoapMessageBuilder.action(action, arguments))
    }

    private fun send(endpoint: URI, action: String, body: String): DlnaLanHttpClient.Response? = try {
        val response = post(
            endpoint,
            mapOf(
                "Content-Type" to "text/xml; charset=\"utf-8\"",
                "SOAPAction" to "\"urn:schemas-upnp-org:service:AVTransport:1#$action\""
            ),
            body.toByteArray(Charsets.UTF_8)
        )
        lastRequestDiagnostic = if (response.statusCode in 200..299) {
            "HTTP " + response.statusCode
        } else {
            "HTTP " + response.statusCode + " (SOAP action rejected)"
        }
        response.takeIf { it.statusCode in 200..299 }
    } catch (error: Exception) {
        lastRequestDiagnostic = "Request failed (" + error.javaClass.simpleName + ")"
        null
    }

    private fun isRendererEndpoint(endpoint: URI, description: URI): Boolean {
        if (!endpoint.scheme.equals("http", true) ||
            endpoint.host != description.host ||
            endpoint.port != description.port ||
            endpoint.userInfo != null ||
            endpoint.query != null ||
            endpoint.fragment != null
        ) return false
        val host = endpoint.host ?: return false
        if (!host.matches(Regex("""(?:[0-9]{1,3}\.){3}[0-9]{1,3}"""))) return false
        val address = try { InetAddress.getByName(host) } catch (_: Exception) { return false }
        return address is Inet4Address && address.isSiteLocalAddress &&
            !address.isLoopbackAddress && !address.isLinkLocalAddress &&
            !address.isAnyLocalAddress && address.hostAddress == host
    }

    companion object {
        private const val TIMEOUT_MS = 3_000
        private const val MAX_RESPONSE_BYTES = 16 * 1024
    }
}
