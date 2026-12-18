package app.nectar.core.matrix.calls

import app.nectar.core.matrix.contacts.Network
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NativeLinksTest {

    @Test
    fun nativeIdsComeFromGhostsThatUseThemVerbatim() {
        assertEquals("123456", NativeLinks.nativeId("@telegram_123456:hs", Network.Telegram))
        assertEquals("100012345", NativeLinks.nativeId("@meta_100012345:hs", Network.Messenger))
        assertEquals("61400000000", NativeLinks.nativeId("@whatsapp_61400000000:hs", Network.WhatsApp))
        // Bridges configured with their own username template.
        assertEquals("516329695", NativeLinks.nativeId("@fbmessenger_516329695:hs", Network.Messenger))
        assertEquals("777", NativeLinks.nativeId("@mybridge_777:hs", Network.Messenger))
        // Opaque ids address nobody.
        assertNull(NativeLinks.nativeId("@whatsapp_lid-98765:hs", Network.WhatsApp))
        assertNull(NativeLinks.nativeId("@signal_0b2c7e9a-1111-2222-3333-444455556666:hs", Network.Signal))
        assertNull(NativeLinks.nativeId("@alex:matrix.org", Network.Matrix))
    }

    @Test
    fun phoneNumberPrefersBridgeIdentifiersThenWhatsAppGhostId() {
        assertEquals("+61411111111", NativeLinks.phoneNumber("@whatsapp_lid-1:hs", Network.WhatsApp, setOf("tel:+61411111111")))
        assertEquals("+61400000000", NativeLinks.phoneNumber("@whatsapp_61400000000:hs", Network.WhatsApp, emptySet()))
        assertNull(NativeLinks.phoneNumber("@whatsapp_lid-1:hs", Network.WhatsApp, emptySet()))
        assertNull(NativeLinks.phoneNumber("@telegram_123:hs", Network.Telegram, emptySet()))
    }

    @Test
    fun chatLinksOpenTheContactNotTheAppHome() {
        assertEquals("https://wa.me/61400000000", NativeLinks.chatLink(Network.WhatsApp, "@whatsapp_lid-1:hs", "+61400000000"))
        assertEquals("https://wa.me/61400000000", NativeLinks.chatLink(Network.WhatsApp, "@whatsapp_61400000000:hs", null))
        assertNull(NativeLinks.chatLink(Network.WhatsApp, "@whatsapp_lid-1:hs", null))
        assertEquals("https://signal.me/#p/+61400000000", NativeLinks.chatLink(Network.Signal, "@signal_x:hs", "+61400000000"))
        assertNull(NativeLinks.chatLink(Network.Signal, "@signal_x:hs", null))
        assertEquals("tg://user?id=123", NativeLinks.chatLink(Network.Telegram, "@telegram_123:hs", "+61400000000"))
        assertEquals("tg://resolve?phone=61400000000", NativeLinks.chatLink(Network.Telegram, "@telegram_bob:hs", "+61400000000"))
        assertEquals("fb-messenger://user/100012345", NativeLinks.chatLink(Network.Messenger, "@meta_100012345:hs", null))
        assertEquals("https://matrix.to/#/!room:hs", NativeLinks.chatLink(Network.Matrix, "@a:b", null, "!room:hs"))
    }

    @Test
    fun messengerFallsBackToMmeAndNeedsTheirId() {
        assertEquals(
            listOf("fb-messenger://user/100012345", "https://m.me/100012345"),
            NativeLinks.chatLinks(Network.Messenger, "@meta_100012345:hs", null),
        )
        assertEquals(emptyList<String>(), NativeLinks.chatLinks(Network.Messenger, "@meta_someone:hs", "+61400000000"))
    }

    @Test
    fun telegramOffersBothItsLinks() {
        assertEquals(
            listOf("tg://user?id=123", "tg://resolve?phone=61400000000"),
            NativeLinks.chatLinks(Network.Telegram, "@telegram_123:hs", "+61400000000"),
        )
    }
}
