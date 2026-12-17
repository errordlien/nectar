package app.nectar.core.matrix.calls

import app.nectar.core.matrix.contacts.Identity
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallPlannerTest {

    private val wa = Identity("@whatsapp_61400000000:hs", Network.WhatsApp, "Alex", null, setOf("tel:+61400000000"), listOf("!wa:hs"))
    private val signal = Identity("@signal_abc:hs", Network.Signal, "Alex", null, setOf("tel:+61400000000"), listOf("!sig:hs"))
    private val matrix = Identity("@alex:matrix.org", Network.Matrix, "Alex", null, emptySet(), listOf("!mx:hs"))

    @Test
    fun linkedContactListsCurrentNetworkFirstThenOthersThenPhone() {
        val person = Person("@alex:matrix.org", "Alex", null, listOf(matrix, wa, signal))
        val routes = CallPlanner.routes("!sig:hs", person, null, Network.Signal)
        assertEquals(listOf(Network.Signal, Network.Matrix, Network.WhatsApp, null), routes.map { it.network })
        assertTrue(routes.first().isCurrentChat)
        assertEquals("!sig:hs", routes.first().roomId)
        // The shared number appears once.
        assertEquals(listOf("+61400000000"), routes.filter { it.kind == CallRoute.Kind.Phone }.map { it.phoneNumber })
    }

    @Test
    fun unlinkedDmGivesOneAppRoute() {
        val routes = CallPlanner.routes("!x:hs", null, "@telegram_1:hs", Network.Telegram)
        assertEquals(1, routes.size)
        assertEquals(Network.Telegram, routes.single().network)
        assertEquals("@telegram_1:hs", routes.single().userId)
    }

    @Test
    fun groupUsesTheChatsNetwork() {
        val routes = CallPlanner.routes("!g:hs", null, null, null)
        assertEquals(Network.Matrix, routes.single().network)
        assertEquals(null, routes.single().userId)
    }

    @Test
    fun twoAccountsOnOneNetworkGiveOneRoute() {
        val wa2 = wa.copy(userId = "@whatsapp_lid-9:hs", identifiers = emptySet(), roomIds = listOf("!wa2:hs"))
        val person = Person("k", "Alex", null, listOf(wa, wa2))
        val routes = CallPlanner.routes("!wa2:hs", person, null, Network.WhatsApp)
        assertEquals(1, routes.count { it.kind == CallRoute.Kind.App })
        assertEquals("@whatsapp_lid-9:hs", routes.first().userId)
    }

    @Test
    fun unlinkedWhatsAppDmStillGetsTheNumberFromTheGhostId() {
        val routes = CallPlanner.routes("!x:hs", null, "@whatsapp_61400000000:hs", Network.WhatsApp, partnerName = "Sam")
        assertEquals("+61400000000", routes.first().phoneNumber)
        assertEquals("Sam", routes.first().displayName)
    }

    @Test
    fun signalRouteBorrowsTheWhatsAppNumberAndNamesAsHints() {
        // Signal ghosts are UUIDs and usually carry no number.
        val bareSignal = Identity("@signal_abc:hs", Network.Signal, "Alex S", null, emptySet(), listOf("!sig:hs"))
        val person = Person("k", "Alex Smith", null, listOf(bareSignal, wa))
        val signalRoute = CallPlanner.routes("!sig:hs", person, null, Network.Signal).first()
        assertEquals(null, signalRoute.phoneNumber)
        assertEquals(listOf("+61400000000"), signalRoute.otherNumbers)
        assertEquals("Alex S", signalRoute.displayName)
        assertEquals(listOf("Alex Smith", "Alex"), signalRoute.otherNames)
        // The WhatsApp route has the number itself, so nothing extra.
        val waRoute = CallPlanner.routes("!sig:hs", person, null, Network.Signal).first { it.network == Network.WhatsApp }
        assertEquals(emptyList<String>(), waRoute.otherNumbers)
    }
}
