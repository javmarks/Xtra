package com.github.andreyasadchy.xtra.ui.player.cast

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** Fetches a small UPnP device description with strict LAN-only and time/size limits. */
internal object DlnaDeviceDescriptionFetcher {

    data class Device(
        val friendlyName: String,
        val udn: String,
        val descriptionUrl: URI,
        val avTransportControlUrl: URI?
    )

    fun fetch(
        response: DlnaSsdp.Response,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS
    ): Device? {
        if (connectTimeoutMs !in 1..MAX_FETCH_TIMEOUT_MS ||
            readTimeoutMs !in 1..MAX_FETCH_TIMEOUT_MS
        ) return null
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
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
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
            parse(descriptionBytes, descriptionUrl)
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

    internal fun parse(xml: ByteArray, baseUrl: URI): Device? {
        var friendlyName: String? = null
        var udn: String? = null
        val services = mutableListOf<Pair<String?, String?>>()
        var inService = false
        var serviceDepth = -1
        var serviceType: String? = null
        var controlPath: String? = null
        var depth = 0
        var captureTag: String? = null
        var captureDepth = -1
        val captureText = StringBuilder()

        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            isXIncludeAware = false
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        val reader = factory.newSAXParser().xmlReader
        reader.setFeature("http://xml.org/sax/features/external-general-entities", false)
        reader.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        reader.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        try {
            reader.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            reader.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        } catch (_: Exception) {
            // The explicit entity/DOCTYPE features above remain the required protection.
        }

        reader.contentHandler = object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                depth++
                val name = localName?.takeIf { it.isNotEmpty() }
                    ?: qName.orEmpty().substringAfter(':')
                if (name == "service") {
                    inService = true
                    serviceDepth = depth
                    serviceType = null
                    controlPath = null
                }
                if (name == "friendlyName" && friendlyName == null ||
                    name == "UDN" && udn == null ||
                    inService && (name == "serviceType" || name == "controlURL")
                ) {
                    captureTag = name
                    captureDepth = depth
                    captureText.setLength(0)
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (captureTag != null && captureText.length < MAX_FIELD_LENGTH) {
                    val remaining = MAX_FIELD_LENGTH - captureText.length
                    captureText.append(ch, start, minOf(length, remaining))
                }
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val name = localName?.takeIf { it.isNotEmpty() }
                    ?: qName.orEmpty().substringAfter(':')
                if (captureTag == name && captureDepth == depth) {
                    val value = captureText.toString().trim().take(MAX_FIELD_LENGTH)
                    when (captureTag) {
                        "friendlyName" -> if (friendlyName == null) friendlyName = value
                        "UDN" -> if (udn == null) udn = value
                        "serviceType" -> if (inService) serviceType = value
                        "controlURL" -> if (inService) controlPath = value
                    }
                    captureTag = null
                    captureDepth = -1
                    captureText.setLength(0)
                }
                if (name == "service" && inService && depth == serviceDepth) {
                    services += serviceType to controlPath
                    inService = false
                    serviceDepth = -1
                }
                depth--
            }
        }
        reader.parse(InputSource(ByteArrayInputStream(xml)))

        val controlUri = services.firstNotNullOfOrNull { (type, path) ->
            if (type == AV_TRANSPORT_SERVICE && !path.isNullOrBlank()) {
                resolveSameHost(baseUrl, path)
            } else null
        }
        return Device(
            friendlyName?.takeIf { it.isNotBlank() } ?: "DLNA renderer",
            udn.orEmpty(),
            baseUrl,
            controlUri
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
    private const val MAX_FETCH_TIMEOUT_MS = 5_000
    private const val MAX_FIELD_LENGTH = 2048
}
