package com.github.andreyasadchy.xtra.ui.player.cast

import android.util.Xml
import java.io.BufferedInputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import org.xmlpull.v1.XmlPullParser

/** Fetches a small UPnP device description with strict LAN-only and time/size limits. */
internal object DlnaDeviceDescriptionFetcher {

    data class Device(
        val friendlyName: String,
        val udn: String,
        val descriptionUrl: URI,
        val avTransportControlUrl: URI?
    )

    fun fetch(response: DlnaSsdp.Response): Device? {
        val descriptionUrl = response.location
        val host = descriptionUrl.host ?: return null
        if (!isPrivateNumericIpv4(host)) return null

        val connection = try {
            (descriptionUrl.toURL().openConnection() as? HttpURLConnection) ?: return null
        } catch (_: Exception) {
            return null
        }

        return try {
            connection.instanceFollowRedirects = false
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("Accept", "text/xml, application/xml")
            connection.connect()

            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            val contentType = connection.contentType.orEmpty().lowercase()
            if (contentType.isNotEmpty() &&
                !contentType.contains("xml") &&
                !contentType.contains("text/plain")
            ) return null
            val length = connection.contentLengthLong
            if (length > MAX_DESCRIPTION_BYTES) return null

            val descriptionBytes = BufferedInputStream(connection.inputStream).use {
                readBounded(it, MAX_DESCRIPTION_BYTES) ?: return null
            }
            val parser = Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
                setInput(descriptionBytes.inputStream(), null)
            }
            parse(parser, descriptionUrl)
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun readBounded(input: java.io.InputStream, limit: Int): ByteArray? {
        val output = java.io.ByteArrayOutputStream(minOf(limit, 16 * 1024))
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) return output.toByteArray()
            if (output.size() + count > limit) return null
            output.write(buffer, 0, count)
        }
    }

    private fun parse(parser: XmlPullParser, baseUrl: URI): Device? {
        var friendlyName: String? = null
        var udn: String? = null
        var serviceType: String? = null
        var controlPath: String? = null
        var inService = false
        var serviceDepth = -1
        var depth = 0

        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    depth++
                    when (parser.name.substringAfter(':')) {
                        "service" -> {
                            inService = true
                            serviceDepth = depth
                            serviceType = null
                            controlPath = null
                        }
                        "friendlyName" -> if (friendlyName == null) {
                            friendlyName = parser.nextText().trim().take(MAX_FIELD_LENGTH)
                            depth--
                        }
                        "UDN" -> if (udn == null) {
                            udn = parser.nextText().trim().take(MAX_FIELD_LENGTH)
                            depth--
                        }
                        "serviceType" -> if (inService && serviceType == null) {
                            serviceType = parser.nextText().trim().take(MAX_FIELD_LENGTH)
                            depth--
                        }
                        "controlURL" -> if (inService && controlPath == null) {
                            controlPath = parser.nextText().trim().take(MAX_FIELD_LENGTH)
                            depth--
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (inService && parser.name.substringAfter(':') == "service" &&
                        depth == serviceDepth
                    ) {
                        inService = false
                        if (serviceType == AV_TRANSPORT_SERVICE && controlPath != null) {
                            val controlUri = resolveSameHost(baseUrl, controlPath!!)
                            if (controlUri != null) {
                                return Device(
                                    friendlyName?.takeIf { it.isNotBlank() } ?: "DLNA renderer",
                                    udn.orEmpty(),
                                    baseUrl,
                                    controlUri
                                )
                            }
                        }
                    }
                    depth--
                }
            }
            parser.next()
        }
        return Device(
            friendlyName?.takeIf { it.isNotBlank() } ?: "DLNA renderer",
            udn.orEmpty(),
            baseUrl,
            null
        )
    }

    private fun resolveSameHost(baseUrl: URI, path: String): URI? {
        val resolved = try { baseUrl.resolve(path) } catch (_: Exception) { return null }
        if (!resolved.scheme.equals("http", ignoreCase = true) ||
            resolved.host != baseUrl.host ||
            resolved.port != baseUrl.port ||
            resolved.userInfo != null ||
            resolved.query != null ||
            resolved.fragment != null
        ) return null
        return resolved
    }

    private fun isPrivateNumericIpv4(host: String): Boolean {
        if (!host.matches(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))) return false
        val address = try { InetAddress.getByName(host) } catch (_: Exception) { return false }
        return address is Inet4Address &&
            address.isSiteLocalAddress &&
            !address.isLoopbackAddress &&
            !address.isLinkLocalAddress &&
            !address.isAnyLocalAddress &&
            address.hostAddress == host
    }

    private const val AV_TRANSPORT_SERVICE =
        "urn:schemas-upnp-org:service:AVTransport:1"
    private const val CONNECT_TIMEOUT_MS = 2_000
    private const val READ_TIMEOUT_MS = 2_000
    private const val MAX_DESCRIPTION_BYTES = 512 * 1024
    private const val MAX_FIELD_LENGTH = 2048
}
