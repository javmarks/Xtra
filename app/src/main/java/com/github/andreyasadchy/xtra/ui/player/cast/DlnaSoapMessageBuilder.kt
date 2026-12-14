package com.github.andreyasadchy.xtra.ui.player.cast

/** Pure SOAP/DIDL serialization so request construction can be tested without a TV. */
internal object DlnaSoapMessageBuilder {

    fun setUri(mediaUri: String, title: String): String {
        val metadata = didlMetadata(mediaUri, title)
        return envelope(
            "SetAVTransportURI",
            """
                <InstanceID>0</InstanceID>
                <CurrentURI>${xmlEscape(mediaUri)}</CurrentURI>
                <CurrentURIMetaData>${xmlEscape(metadata)}</CurrentURIMetaData>
            """.trimIndent()
        )
    }

    fun connectionManagerGetProtocolInfo(): String = envelope(
        "GetProtocolInfo",
        "<Source></Source><Sink></Sink>",
        "urn:schemas-upnp-org:service:ConnectionManager:1"
    )

    fun play(): String = envelope(
        "Play",
        "<InstanceID>0</InstanceID><Speed>1</Speed>"
    )

    fun action(action: String, arguments: String): String {
        require(action.matches(Regex("[A-Za-z]{1,40}"))) { "Invalid AVTransport action" }
        return envelope(action, arguments)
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

    private fun envelope(
        action: String,
        arguments: String,
        serviceType: String = "urn:schemas-upnp-org:service:AVTransport:1"
    ): String =
        """<?xml version="1.0" encoding="utf-8"?>
           <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"
             s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
             <s:Body><u:$action xmlns:u="$serviceType">
               $arguments
             </u:$action></s:Body>
           </s:Envelope>""".trimIndent()

    private fun xmlEscape(value: String): String {
        val validXml = StringBuilder(value.length)
        val codePoints = value.codePoints().iterator()
        while (codePoints.hasNext()) {
            val codePoint = codePoints.nextInt()
            val isXml10Character = codePoint == 0x9 ||
                codePoint == 0xA ||
                codePoint == 0xD ||
                codePoint in 0x20..0xD7FF ||
                codePoint in 0xE000..0xFFFD ||
                codePoint in 0x10000..0x10FFFF
            if (isXml10Character) validXml.appendCodePoint(codePoint)
        }
        return validXml.toString()
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }
}
