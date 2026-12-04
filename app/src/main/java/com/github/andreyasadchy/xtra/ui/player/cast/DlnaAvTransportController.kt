package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Minimal synchronous AVTransport client. Invoke on Dispatchers.IO.
 * All requests are limited to the renderer's validated LAN control endpoint.
 */
internal class DlnaAvTransportController(
    private val device: DlnaDeviceDescriptionFetcher.Device,
    private val relayBaseUrl: java.net.URI,
    private val openConnection: (URI) -> HttpURLConnection = { uri ->
        uri.toURL().openConnection() as? HttpURLConnection
            ?: throw IllegalArgumentException("Renderer endpoint is not HTTP")
    }
) {

    fun setUriAndPlay(mediaUrl: String, title: String = "Xtra stream"): Boolean {
        val endpoint = device.avTransportControlUrl ?: return false
        if (!isRendererEndpoint(endpoint, device.descriptionUrl)) return false
        if (!HlsRelayMediaUrlPolicy.isAllowed(mediaUrl, relayBaseUrl)) return false
        val mediaUri = try { URI(mediaUrl) } catch (_: Exception) { return false }

        val setUri = DlnaSoapMessageBuilder.setUri(mediaUri.toString(), title)
        if (!send(endpoint, "SetAVTransportURI", setUri)) return false

        val play = DlnaSoapMessageBuilder.play()
        return send(endpoint, "Play", play)
    }

    fun pause(): Boolean = sendAction("Pause", "<InstanceID>0</InstanceID>")
    fun stop(): Boolean = sendAction("Stop", "<InstanceID>0</InstanceID>")
    fun play(): Boolean = sendAction("Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")

    fun seekToSeconds(seconds: Long): Boolean {
        if (seconds < 0) return false
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val remainder = seconds % 60
        val target = "%02d:%02d:%02d".format(hours, minutes, remainder)
        return sendAction(
            "Seek",
            "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>$target</Target>"
        )
    }

    private fun sendAction(action: String, arguments: String): Boolean {
        val endpoint = device.avTransportControlUrl ?: return false
        if (!isRendererEndpoint(endpoint, device.descriptionUrl)) return false
        return send(endpoint, action, DlnaSoapMessageBuilder.action(action, arguments))
    }

    private fun send(endpoint: URI, action: String, body: String): Boolean {
        val connection = try {
            openConnection(endpoint)
        } catch (_: Exception) {
            return false
        }
        return try {
            connection.instanceFollowRedirects = false
            connection.requestMethod = "POST"
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            connection.setRequestProperty(
                "SOAPAction",
                "\"urn:schemas-upnp-org:service:AVTransport:1#$action\""
            )
            val bytes = body.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            if (status in 200..299) {
                connection.inputStream?.use { input ->
                    val buffer = ByteArray(1024)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_RESPONSE_BYTES) return false
                    }
                }
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        } finally {
            connection.disconnect()
        }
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
        if (!host.matches(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))) return false
        val address = try { InetAddress.getByName(host) } catch (_: Exception) { return false }
        return address is Inet4Address && address.isSiteLocalAddress &&
            !address.isLoopbackAddress && !address.isLinkLocalAddress &&
            !address.isAnyLocalAddress && address.hostAddress == host
    }

    private fun isPrivateIpv4(host: String): Boolean {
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
