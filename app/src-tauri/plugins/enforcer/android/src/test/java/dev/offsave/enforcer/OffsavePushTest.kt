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

  @Test fun sameServerAddress() {
    assertEquals("http://h:8100/offsave", OffsavePush.address("http://h:8100/"))
    assertTrue(OffsavePush.sameAddress("http://H:8100/offsave/", "http://h:8100/offsave"))
    assertFalse(OffsavePush.sameAddress("http://other:8100/offsave", "http://h:8100/offsave"))
    assertFalse(OffsavePush.sameAddress("http://h:8090", "http://h:8100/offsave"))
    assertFalse(OffsavePush.sameAddress(null, "http://h:8100/offsave"))
    assertFalse(OffsavePush.sameAddress("", "/offsave"))
  }

  @Test fun readsServerErrors() {
    // The messages of the server's up.rs
    for (m in listOf(
      "デバイスが登録されていません（削除されたかもしれません）",
      "このデバイスは別のユーザーのものです",
      "Offsave のユーザーではありません",
    )) {
      assertEquals(UpError.UNREGISTERED, OffsavePush.errorKind(m))
    }
    assertEquals(UpError.SERVER, OffsavePush.errorKind("サーバーの内部エラーです"))
    assertEquals(UpError.SERVER, OffsavePush.errorKind("サーバー内部でエラーが発生しました"))
    assertEquals(UpError.MESSAGE, OffsavePush.errorKind("区間が多すぎます"))
  }

  @Test fun saysWhyAMessageWasNotSent() {
    assertEquals("Pinohub が必要", OffsavePush.unsent("absent", "off"))
    assertEquals("Pinohub が停止中", OffsavePush.unsent("not_connected", "off"))
    assertEquals("Pinohub がサーバーに未接続", OffsavePush.unsent("not_connected", "connecting"))
    assertEquals("Pinohub の更新が必要", OffsavePush.unsent("old_pinohub", "connected"))
  }

  @Test fun splitsIntoBatches() {
    val chars = { s: String -> s.length }
    assertEquals(emptyList<List<String>>(), OffsavePush.batches(emptyList<String>(), 2, 10, chars))
    assertEquals(
      listOf(listOf("a", "b"), listOf("c")),
      OffsavePush.batches(listOf("a", "b", "c"), 2, 10, chars),
    )
    assertEquals(
      listOf(listOf("aaaa", "bbbb"), listOf("cccc"), listOf("ddddddddddddd")),
      OffsavePush.batches(listOf("aaaa", "bbbb", "cccc", "ddddddddddddd"), 10, 10, chars),
    )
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
