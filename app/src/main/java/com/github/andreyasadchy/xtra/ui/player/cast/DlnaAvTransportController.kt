package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder

/**
 * Minimal synchronous AVTransport client. Invoke on Dispatchers.IO.
 * All requests are limited to the renderer's validated LAN control endpoint.
 */
internal class DlnaAvTransportController(
    private val device: DlnaDeviceDescriptionFetcher.Device
) {

    fun setUriAndPlay(mediaUrl: String, title: String = "Xtra stream"): Boolean {
        val endpoint = device.avTransportControlUrl ?: return false
        if (!isRendererEndpoint(endpoint, device.descriptionUrl)) return false
        val mediaUri = try { URI(mediaUrl) } catch (_: Exception) { return false }
        if (!mediaUri.scheme.equals("http", true) && !mediaUri.scheme.equals("https", true)) return false
        if (mediaUri.userInfo != null || mediaUri.fragment != null) return false

        val metadata = didlMetadata(mediaUri.toString(), title)
        val setUri = soapEnvelope(
            "SetAVTransportURI",
            """
                <InstanceID>0</InstanceID>
                <CurrentURI>${xmlEscape(mediaUri.toString())}</CurrentURI>
                <CurrentURIMetaData>${xmlEscape(metadata)}</CurrentURIMetaData>
            """.trimIndent()
        )
        if (!send(endpoint, "SetAVTransportURI", setUri)) return false

        val play = soapEnvelope(
            "Play",
            "<InstanceID>0</InstanceID><Speed>1</Speed>"
        )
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
        return send(endpoint, action, soapEnvelope(action, arguments))
    }

    private fun send(endpoint: URI, action: String, body: String): Boolean {
        val connection = try {
            (endpoint.toURL().openConnection() as? HttpURLConnection) ?: return false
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

    private fun didlMetadata(uri: String, title: String): String {
        val safeTitle = xmlEscape(title.take(256))
        val safeUri = xmlEscape(uri)
        return """
            <DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"
                xmlns:dc="http://purl.org/dc/elements/1.1/"
                xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
              <item id="0" parentID="-1" restricted="1">
                <dc:title>$safeTitle</dc:title>
                <upnp:class>object.item.videoItem</upnp:class>
                <res protocolInfo="http-get:*:application/vnd.apple.mpegurl:*">$safeUri</res>
              </item>
            </DIDL-Lite>
        """.trimIndent()
    }

    private fun soapEnvelope(action: String, arguments: String): String =
        """<?xml version="1.0" encoding="utf-8"?>
           <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"
             s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
             <s:Body><u:$action xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
               $arguments
             </u:$action></s:Body>
           </s:Envelope>""".trimIndent()

    private fun xmlEscape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    companion object {
        private const val TIMEOUT_MS = 3_000
        private const val MAX_RESPONSE_BYTES = 16 * 1024
    }
}
