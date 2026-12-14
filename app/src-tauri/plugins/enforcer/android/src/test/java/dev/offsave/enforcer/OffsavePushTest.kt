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

  @Test fun usesPinohubOnlyForTheSameServer() {
    assertTrue(OffsavePush.usesPinohub("http://h:8100/offsave", "http://h:8100", null))
    assertTrue(OffsavePush.usesPinohub("http://H:8100/offsave/", "http://h:8100/", ""))
    assertFalse(OffsavePush.usesPinohub("http://other:8100/offsave", "http://h:8100", null))
    assertFalse(OffsavePush.usesPinohub("http://h:8090", "http://h:8100", null))
    assertFalse(OffsavePush.usesPinohub("http://h:8100/offsave", "", null))
    assertFalse(OffsavePush.usesPinohub(null, "http://h:8100", null))
    // 開発用のユーザーは、pinohub の接続の利用者と違うので使わない
    assertFalse(OffsavePush.usesPinohub("http://h:8100/offsave", "http://h:8100", "bob"))
  }

  @Test fun wrapsAMessageForUp() {
    val up = OffsavePush.up("tok", JSONObject().put("type", "heartbeat"), 7)
    assertEquals("tok", up.getString("token"))
    assertEquals("heartbeat", up.getJSONObject("msg").getString("type"))
    assertEquals(7L, up.getLong("ref"))
  }

  @Test fun readsRepliesToUp() {
    assertEquals("policy" to 7L, OffsavePush.reply(JSONObject().put("type", "policy").put("ref", 7)))
    assertEquals("policy" to -1L, OffsavePush.reply(JSONObject().put("type", "policy")))
    assertEquals("error" to 3L, OffsavePush.reply(JSONObject().put("type", "error").put("ref", 3)))
    assertNull(OffsavePush.reply(JSONObject().put("type", "event")))
  }
}
