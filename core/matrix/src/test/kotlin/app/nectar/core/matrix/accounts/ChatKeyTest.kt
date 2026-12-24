package app.nectar.core.matrix.accounts

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatKeyTest {
    @Test
    fun `a tag reads back as the same chat`() {
        val chat = ChatKey("@errol:example.org", "!room:example.org")
        assertEquals(chat, ChatKey.parse(chat.tag))
        assertEquals(chat.anyAccount, ChatKey.parse(chat.anyAccount.tag))
    }

    @Test
    fun `a tag from before accounts is just the room`() {
        assertEquals(ChatKey("", "!room:example.org"), ChatKey.parse("!room:example.org"))
        assertEquals("!room:example.org", ChatKey("", "!room:example.org").tag)
    }
}
