package com.github.andreyasadchy.xtra.ui.player.cast

import java.io.ByteArrayInputStream
import java.net.URI
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Fetches a small UPnP device description with strict LAN-only and time/size limits. */
internal object DlnaDeviceDescriptionFetcher {

    /** Last bounded fetch failure, intended for the user-facing discovery diagnostic. */
    @Volatile
    var lastFailure: String = "No description fetch attempted"
        private set

    data class Device(
        val friendlyName: String,
        val udn: String,
        val descriptionUrl: URI,
        val avTransportControlUrl: URI?,
        val connectionManagerControlUrl: URI? = null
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
        lastFailure = ""
        return try {
            val result = DlnaLanHttpClient.get(
                descriptionUrl,
                connectTimeoutMs,
                readTimeoutMs,
                MAX_DESCRIPTION_BYTES
            )
            if (result.statusCode != 200) {
                lastFailure = "Device description returned HTTP ${result.statusCode}"
                return null
            }
            val contentType = result.header("content-type").orEmpty().lowercase()
            if (contentType.isNotEmpty() &&
                !contentType.contains("xml") &&
                !contentType.contains("text/plain")
            ) {
                lastFailure = "Device description returned an unsupported content type"
                return null
            }
            val device = parse(result.body, descriptionUrl)
            if (device == null) lastFailure = "Device description XML did not contain a valid device"
            device
        } catch (error: Exception) {
            lastFailure = "Device description request or XML parsing failed (${error.javaClass.simpleName})"
            null
        }
    }

    internal fun parse(xml: ByteArray, baseUrl: URI): Device? {
        if (xml.isEmpty() || xml.size > MAX_DESCRIPTION_BYTES) return null
        var friendlyName: String? = null
        var udn: String? = null
        var avTransportPath: String? = null
        var connectionManagerPath: String? = null
        var inService = false
        var serviceDepth = -1
        var serviceType: String? = null
        var controlPath: String? = null
        var depth = 0
        var elementCount = 0
        var totalTextLength = 0L
        var captureTag: String? = null
        var captureDepth = -1
        val captureText = StringBuilder()

        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            // XInclude is disabled by default. Do not call setXIncludeAware(false):
            // Android's SAXParserFactory may throw UnsupportedOperationException.
            setFeatureIfSupported(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeatureIfSupported("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeatureIfSupported("http://xml.org/sax/features/external-general-entities", false)
            setFeatureIfSupported("http://xml.org/sax/features/external-parameter-entities", false)
            setFeatureIfSupported("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        val reader = factory.newSAXParser().xmlReader
        reader.setFeatureIfSupported("http://xml.org/sax/features/external-general-entities", false)
        reader.setFeatureIfSupported("http://xml.org/sax/features/external-parameter-entities", false)
        reader.setFeatureIfSupported("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        // Never resolve an external entity, even when a platform parser lacks a feature above.
        reader.entityResolver = org.xml.sax.EntityResolver { _, _ ->
            InputSource(StringReader(""))
        }
        try {
            reader.setProperty("http://javax.xml.XMLConstants/property/accessExternalDTD", "")
            reader.setProperty("http://javax.xml.XMLConstants/property/accessExternalSchema", "")
        } catch (_: Exception) {
            // The explicit entity/DOCTYPE features above remain the required protection.
        }

        reader.contentHandler = object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                depth++
                elementCount++
                if (depth > MAX_XML_DEPTH || elementCount > MAX_XML_ELEMENTS) {
                    throw SAXException("Device description structure limit exceeded")
                }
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
                totalTextLength += length
                if (totalTextLength > MAX_XML_TEXT_CHARS) {
                    throw SAXException("Device description text limit exceeded")
                }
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
                    val serviceVersion = serviceType
                        ?.takeIf { it.startsWith(AV_TRANSPORT_SERVICE_PREFIX, ignoreCase = true) }
                        ?.substringAfterLast(":")?.toIntOrNull()
                    if (serviceVersion != null && serviceVersion >= 1) {
                        when {
                            serviceType?.startsWith(AV_TRANSPORT_SERVICE_PREFIX, ignoreCase = true) == true && avTransportPath == null -> avTransportPath = controlPath
                            serviceType?.startsWith(CONNECTION_MANAGER_SERVICE_PREFIX, ignoreCase = true) == true && connectionManagerPath == null -> connectionManagerPath = controlPath
                        }
                    }
                    inService = false
                    serviceDepth = -1
                }
                depth--
            }
        }
        reader.parse(InputSource(ByteArrayInputStream(xml)))

        val controlUri = avTransportPath?.takeIf { it.isNotBlank() }
            ?.let { resolveSameHost(baseUrl, it) }
        val connectionManagerUri = connectionManagerPath?.takeIf { it.isNotBlank() }
            ?.let { resolveSameHost(baseUrl, it) }
        return Device(
            friendlyName?.takeIf { it.isNotBlank() } ?: "DLNA renderer",
            udn.orEmpty(),
            baseUrl,
            controlUri,
            connectionManagerUri
        )
    }

    private fun SAXParserFactory.setFeatureIfSupported(name: String, value: Boolean) {
        try {
            setFeature(name, value)
        } catch (_: Exception) {
            // Android parser implementations differ; entity resolution is independently blocked.
        }
    }

    private fun org.xml.sax.XMLReader.setFeatureIfSupported(name: String, value: Boolean) {
        try {
            setFeature(name, value)
        } catch (_: Exception) {
            // Android parser implementations differ; entity resolution is independently blocked.
        }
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

    private const val AV_TRANSPORT_SERVICE_PREFIX =
        "urn:schemas-upnp-org:service:AVTransport:"
    private const val CONNECTION_MANAGER_SERVICE_PREFIX =
        "urn:schemas-upnp-org:service:ConnectionManager:"
    private const val CONNECT_TIMEOUT_MS = 2_000
    private const val READ_TIMEOUT_MS = 2_000
    private const val MAX_DESCRIPTION_BYTES = 512 * 1024
    private const val MAX_FETCH_TIMEOUT_MS = 5_000
    private const val MAX_FIELD_LENGTH = 2048
    private const val MAX_XML_DEPTH = 64
    private const val MAX_XML_ELEMENTS = 4096
    private const val MAX_XML_TEXT_CHARS = 64 * 1024
}
