package app.nectar.core.matrix.push

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageRuleTest {

    @Test
    fun `default rule notifies quietly`() {
        val body = """{"rule_id":".m.rule.message","default":true,"enabled":true,"actions":["notify"],
            "conditions":[{"kind":"event_match","key":"type","pattern":"m.room.message"}]}"""
        assertEquals(MessageRule.QUIET, MessageRule.parse(body))
    }

    @Test
    fun `sound tweak is loud`() {
        val body = """{"enabled":true,"actions":["notify",{"set_tweak":"sound","value":"default"}]}"""
        assertEquals(MessageRule.LOUD, MessageRule.parse(body))
    }

    @Test
    fun `disabled or dont_notify is off`() {
        assertEquals(MessageRule.OFF, MessageRule.parse("""{"enabled":false,"actions":["notify"]}"""))
        assertEquals(MessageRule.OFF, MessageRule.parse("""{"enabled":true,"actions":["dont_notify"]}"""))
        assertEquals(MessageRule.OFF, MessageRule.parse("""{"enabled":true,"actions":[]}"""))
    }

    @Test
    fun `loud actions round trip`() {
        val actions = JSONObject(MessageRule.loudActions()).getJSONArray("actions")
        assertEquals(MessageRule.LOUD, MessageRule.parse(JSONObject().put("actions", actions).toString()))
    }
}
