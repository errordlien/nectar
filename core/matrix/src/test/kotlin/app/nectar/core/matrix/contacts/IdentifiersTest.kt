package app.nectar.core.matrix.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentifiersTest {

    @Test fun `phone numbers normalise to E164`() {
        assertEquals("tel:+61400123456", Identifiers.phone("+61 400 123 456"))
        assertEquals("tel:+61400123456", Identifiers.phone("tel:+61400123456"))
        assertEquals("tel:+61400123456", Identifiers.phone("0061 (400) 123-456"))
        assertEquals("tel:+61400123456", Identifiers.phone("0400 123 456", defaultCountryCode = "61"))
        assertEquals("tel:+61733001234", Identifiers.phone("(07) 3300 1234", defaultCountryCode = "61"))
    }

    @Test fun `national numbers without a country are rejected`() {
        assertNull(Identifiers.phone("0400 123 456"))
        assertNull(Identifiers.phone("Alex"))
        assertNull(Identifiers.phone("+61 4OO"))
        assertNull(Identifiers.phone("+1"))
        assertNull(Identifiers.phone("6+1400123456"))
    }

    @Test fun `emails normalise to lowercase mailto`() {
        assertEquals("mailto:alex@example.org", Identifiers.email("Alex@Example.org"))
        assertNull(Identifiers.email("not an email"))
        assertNull(Identifiers.email("a@b"))
    }

    @Test fun `bridge identifiers keep only cross-network ones`() {
        assertEquals("tel:+61400123456", Identifiers.fromBridgeIdentifier("tel:+61400123456"))
        assertEquals("mailto:a@b.co", Identifiers.fromBridgeIdentifier("mailto:a@b.co"))
        assertNull(Identifiers.fromBridgeIdentifier("signal:8d3c…"))
        assertNull(Identifiers.fromBridgeIdentifier("telegram:alex"))
    }

    @Test fun `classic whatsapp ghosts carry the phone number`() {
        assertEquals(
            setOf("tel:+61400123456"),
            Identifiers.fromGhostUserId("@whatsapp_61400123456:example.org", Network.WhatsApp),
        )
        assertTrue(Identifiers.fromGhostUserId("@whatsapp_lid-1234:example.org", Network.WhatsApp).isEmpty())
        // Telegram ids are numbers but not phone numbers.
        assertTrue(Identifiers.fromGhostUserId("@telegram_61400123456:example.org", Network.Telegram).isEmpty())
    }

    @Test fun `whatsapp portal channel jid carries the phone number`() {
        assertEquals(
            setOf("tel:+61400123456"),
            Identifiers.fromBridgeChannel(Network.WhatsApp, "61400123456@s.whatsapp.net"),
        )
        assertTrue(Identifiers.fromBridgeChannel(Network.WhatsApp, "1234@lid").isEmpty())
        assertTrue(Identifiers.fromBridgeChannel(Network.Signal, "61400123456@s.whatsapp.net").isEmpty())
    }

    @Test fun `names fold case accents punctuation and network tags`() {
        assertEquals("zoe smith", Identifiers.name("Zoë  Smith"))
        assertEquals("zoe smith", Identifiers.name("zoe smith (WA)"))
        assertEquals("zoe smith", Identifiers.name("Zoe Smith [Signal]"))
        assertEquals("zoe smith", Identifiers.name("Zoe Smith (Telegram) (WA)"))
        // A parenthetical that isn't a network tag stays.
        assertEquals("zoe smith work", Identifiers.name("Zoe Smith (work)"))
        assertNull(Identifiers.name("+61 400 123 456"))
        assertNull(Identifiers.name("Al"))
        assertNull(Identifiers.name(null))
    }

    @Test fun `networks are detected from ghost ids on our own server only`() {
        assertEquals(Network.WhatsApp, Network.fromUserId("@whatsapp_614:example.org", "example.org"))
        assertEquals(Network.Signal, Network.fromUserId("@signal_abc:example.org", "example.org"))
        assertEquals(Network.Matrix, Network.fromUserId("@whatsapp_614:matrix.org", "example.org"))
        assertEquals(Network.Matrix, Network.fromUserId("@alex:example.org", "example.org"))
        assertEquals(Network.Messenger, Network.fromBridgeId("facebook"))
        assertEquals(Network.GoogleMessages, Network.fromBridgeId("gmessages"))
        assertNull(Network.fromBridgeId(""))
    }

    @Test fun `bridge bots are recognised`() {
        assertTrue(looksLikeBridgeBot("@whatsappbot:example.org"))
        assertTrue(looksLikeBridgeBot("@signalbot:example.org"))
        assertTrue(looksLikeBridgeBot("@telegram_bot:example.org"))
        assertFalse(looksLikeBridgeBot("@abbot:example.org"))
        assertFalse(looksLikeBridgeBot("@whatsapp_61400:example.org"))
    }

    @Test fun `mautrix-meta is recognised from ghost ids, profile and portal state`() {
        assertEquals(Network.Messenger, Network.fromUserId("@meta_100001:example.org", "example.org"))
        assertEquals(Network.Messenger, Network.fromBridgeId("facebookgo"))
        assertEquals(Network.Messenger, Network.fromBridgeId("facebook"))
        assertEquals(Network.Instagram, Network.fromUserId("@instagram_123:example.org", "example.org"))
        assertTrue(looksLikeBridgeBot("@metabot:example.org"))
        assertTrue(looksLikeBridgeBot("@facebookbot:example.org"))
        assertTrue(looksLikeBridgeBot("@instagrambot:example.org"))
    }

    @Test
    fun looseNamesMatchNicknamesAndMiddleNamesOnly() {
        assertTrue(Identifiers.namesLikelySame("Rob Langford", "Robert Langford"))
        assertTrue(Identifiers.namesLikelySame("Robert J Langford", "Robert Langford"))
        assertTrue(Identifiers.namesLikelySame("Robert Langford (Signal)", "robert langford"))
        assertFalse(Identifiers.namesLikelySame("Rachel Langford", "Robert Langford"))
        assertFalse(Identifiers.namesLikelySame("Robert", "Robert Langford"))
        assertFalse(Identifiers.namesLikelySame("_", "Robert Langford"))
    }
}
