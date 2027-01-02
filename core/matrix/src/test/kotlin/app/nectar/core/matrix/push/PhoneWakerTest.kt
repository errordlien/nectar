package app.nectar.core.matrix.push

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneWakerTest {
    // As Synapse sends it.
    private val pushers = ServerPusher.parseList(
        """
        {"pushers":[
          {"app_id":"app.nectar.android.fcm","pushkey":"phone","device_display_name":"Nectar on Pixel","org.matrix.msc3881.device_id":"PHONE",
           "data":{"url":"https://hs.example/_matrix/push/v1/notify","format":"event_id_only","default_payload":{"nectar_account":"main"}}},
          {"app_id":"app.nectar.android","pushkey":"here","org.matrix.msc3881.device_id":"HERE","data":{"url":"https://ntfy.example/_matrix/push/v1/notify"}},
          {"app_id":"io.element.android","pushkey":"element","data":{"url":"https://matrix.org/_matrix/push/v1/notify"}},
          {"app_id":"app.nectar.android","pushkey":"mail","data":{}}
        ]}
        """,
    )

    @Test
    fun `only wakes Nectar on other phones`() {
        assertEquals(listOf("phone"), pushers.filter { PhoneWaker.wants(it, "HERE") }.map { it.pushkey })
    }

    @Test
    fun `the phone can read it and knows whose it is`() {
        val payload = PushPayload.parse(PhoneWaker.body(pushers.first()))!!
        assertTrue(payload.wakesToVerify)
        assertTrue(payload.isBadgeOnly)
        assertEquals("main", payload.slotId)
    }

    @Test
    fun `it gets through Sygnal, which drops pushes that are about nothing`() {
        // What Sygnal gives Google: the pusher's payload, with the fields of the notification that are there.
        val payload = JSONObject(PhoneWaker.body(pushers.first())).getJSONObject("notification")
            .getJSONArray("devices").getJSONObject(0).getJSONObject("data").getJSONObject("default_payload")
        val data = payload.keys().asSequence().associateWith { payload.getString(it) }
        assertTrue(data.getValue("room_id").isNotEmpty())
        assertTrue(PushPayload.fromData(data)!!.wakesToVerify)
    }

    @Test
    fun `a gateway can turn it down`() {
        assertTrue(PhoneWaker.took("""{"rejected":[]}""", "phone"))
        assertTrue(PhoneWaker.took("", "phone"))
        assertFalse(PhoneWaker.took("""{"rejected":["phone"]}""", "phone"))
    }
}
