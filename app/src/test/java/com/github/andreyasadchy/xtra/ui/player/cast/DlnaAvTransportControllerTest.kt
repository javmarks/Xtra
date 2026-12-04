package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.URI
import org.junit.Assert.assertFalse
import org.junit.Test

class DlnaAvTransportControllerTest {

    @Test
    fun rejectsNonRelayMediaBeforeSendingAnySoapRequest() {
        val descriptionUrl = URI("http://192.168.1.50:8200/device.xml")
        val device = DlnaDeviceDescriptionFetcher.Device(
            friendlyName = "Test renderer",
            udn = "uuid:test",
            descriptionUrl = descriptionUrl,
            avTransportControlUrl = URI("http://192.168.1.50:8200/upnp/control/avtransport1")
        )
        val controller = DlnaAvTransportController(
            device,
            URI("http://192.168.1.20:49152")
        )

        assertFalse(
            controller.setUriAndPlay("https://cdn.example.test/live/master.m3u8")
        )
        assertFalse(
            controller.setUriAndPlay("http://192.168.1.51:49152/0123456789abcdef0123456789abcdef/0123456789abcdef0123456789abcdef")
        )
        assertFalse(
            controller.setUriAndPlay("http://192.168.1.20:49152/not-a-session/not-a-resource")
        )
    }
}
