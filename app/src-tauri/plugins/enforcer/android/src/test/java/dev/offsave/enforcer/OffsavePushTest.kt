package dev.offsave.enforcer

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OffsavePushTest {
  private val event = JSONObject(
    """{"id":"e1","user":{"id":"u1","login_name":"alice@t","display_name":"alice"},
       "device_id":null,"device_name":null,"kind":"temp_unlock","message":"調べもの","at":1}""",
  )

  @Test fun readsAnEvent() {
    val got = OffsavePush.event(JSONObject().put("type", "event").put("event", event))
    assertEquals("e1", got!!.getString("id"))
  }

  @Test fun ignoresOtherShapes() {
    assertNull(OffsavePush.event(JSONObject().put("type", "policy")))
    assertNull(OffsavePush.event(JSONObject().put("type", "event")))
    assertNull(OffsavePush.event(JSONObject().put("type", "event").put("event", JSONObject().put("id", "x"))))
  }

  @Test fun ownEvents() {
    assertTrue(OffsavePush.isOwn(event, "u1"))
    assertFalse(OffsavePush.isOwn(event, "u2"))
    assertFalse(OffsavePush.isOwn(event, null))
  }
}
