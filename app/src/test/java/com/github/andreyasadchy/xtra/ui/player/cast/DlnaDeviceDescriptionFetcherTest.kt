package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class DlnaDeviceDescriptionFetcherTest {

    private val baseUrl = URI("http://192.168.1.40:8200/rootDesc.xml")

    @Test
    fun parsesNamespacedDescriptionAndResolvesAvTransportControlUrl() {
        val xml = """
            <?xml version="1.0"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <friendlyName>Cast Receiver</friendlyName>
                <UDN>uuid:renderer-123</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>/upnp/control/avtransport</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>
                    <controlURL>/upnp/control/connectionmanager</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent().toByteArray()

        val device = DlnaDeviceDescriptionFetcher.parse(xml, baseUrl)
        assertNotNull(device)
        assertEquals("Cast Receiver", device?.friendlyName)
        assertEquals("uuid:renderer-123", device?.udn)
        assertEquals(
            URI("http://192.168.1.40:8200/upnp/control/avtransport"),
            device?.avTransportControlUrl
        )
        assertEquals(
            URI("http://192.168.1.40:8200/upnp/control/connectionmanager"),
            device?.connectionManagerControlUrl
        )
    }

    @Test
    fun refusesControlUrlThatChangesRendererHost() {
        val xml = """
            <root><device><friendlyName>Renderer</friendlyName>
              <serviceList><service>
                <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                <controlURL>http://192.168.1.99:8200/control</controlURL>
              </service></serviceList>
            </device></root>
        """.trimIndent().toByteArray()

        val device = DlnaDeviceDescriptionFetcher.parse(xml, baseUrl)
        assertNull(device?.avTransportControlUrl)
    }

    @Test
    fun acceptsDeviceWithoutAvTransportButDoesNotInventControlEndpoint() {
        val xml = """
            <root><device><friendlyName>Audio only</friendlyName><UDN>uuid:audio</UDN></device></root>
        """.trimIndent().toByteArray()

        val device = DlnaDeviceDescriptionFetcher.parse(xml, baseUrl)
        assertEquals("Audio only", device?.friendlyName)
        assertNull(device?.avTransportControlUrl)
    }

    @Test
    fun rejectsOversizedDescriptionBeforeParsing() {
        val xml = ByteArray(512 * 1024 + 1) { 32 }
        assertNull(DlnaDeviceDescriptionFetcher.parse(xml, baseUrl))
    }

    @Test(expected = Exception::class)
    fun rejectsExcessiveXmlText() {
        val xml = ("<root>" + "x".repeat(64 * 1024 + 1) + "</root>").toByteArray()
        DlnaDeviceDescriptionFetcher.parse(xml, baseUrl)
    }

    @Test(expected = Exception::class)
    fun rejectsExcessivelyDeepXml() {
        val xml = ("<a>".repeat(65) + "x" + "</a>".repeat(65)).toByteArray()
        DlnaDeviceDescriptionFetcher.parse(xml, baseUrl)
    }

    @Test(expected = Exception::class)
    fun rejectsDoctypeAndEntityDeclarations() {
        val xml = """
            <!DOCTYPE root [<!ENTITY x SYSTEM "file:///etc/passwd">]>
            <root><device><friendlyName>&x;</friendlyName></device></root>
        """.trimIndent().toByteArray()

        DlnaDeviceDescriptionFetcher.parse(xml, baseUrl)
    }
}
