package com.github.andreyasadchy.xtra.ui.player.cast

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaSoapMessageBuilderTest {

    @Test
    fun setUriContainsEscapedMediaUriAndNestedDidlMetadata() {
        val request = DlnaSoapMessageBuilder.setUri(
            "http://192.168.1.10:4321/session/abc?sig=a&part=1",
            "Live <stream> & more"
        )

        assertTrue(request.contains("<u:SetAVTransportURI"))
        assertTrue(request.contains("<CurrentURI>http://192.168.1.10:4321/session/abc?sig=a&amp;part=1</CurrentURI>"))
        assertTrue(request.contains("CurrentURIMetaData>") && request.contains("sig=a&amp;amp;part=1"))
        assertTrue(request.contains("Live &amp;lt;stream&amp;gt; &amp;amp; more"))
        assertTrue(request.contains("object.item.videoItem"))
        assertTrue(request.contains("application/vnd.apple.mpegurl"))
        assertFalse(request.contains("Live <stream>"))
    }

    @Test
    fun playAndTransportActionsUseExpectedSoapActionNames() {
        assertTrue(DlnaSoapMessageBuilder.play().contains("<u:Play"))
        assertTrue(
            DlnaSoapMessageBuilder.action("Pause", "<InstanceID>0</InstanceID>")
                .contains("<u:Pause")
        )
    }

    @Test
    fun removesXml10ControlCharactersButPreservesSupplementaryUnicode() {
        val request = DlnaSoapMessageBuilder.setUri(
            "http://192.168.1.10:4321/session/abc",
            "Live\u0000 stream 🎮"
        )

        assertFalse(request.contains('\u0000'))
        assertTrue(request.contains("Live stream 🎮"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsActionNameThatCouldInjectXml() {
        DlnaSoapMessageBuilder.action("Play><evil", "")
    }
}
