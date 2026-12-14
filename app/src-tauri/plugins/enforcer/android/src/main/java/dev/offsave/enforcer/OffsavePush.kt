package dev.offsave.enforcer

import org.json.JSONObject

/** pinohub の push で届く、offsave のメッセージ（サーバーの `crates/offsave/src/push.rs`）。 */
object OffsavePush {
  /** `{"type":"event","event":{…}}` の `event`（WebSocket の `ServerMsg::Event` と同じ形）。ほかの形は null。 */
  fun event(data: JSONObject): JSONObject? {
    if (data.optString("type") != "event") return null
    val event = data.optJSONObject("event") ?: return null
    if (event.optString("id").isEmpty() || event.optJSONObject("user") == null) return null
    return event
  }

  /** 自分のイベント（自分のことは通知しない）。 */
  fun isOwn(event: JSONObject, userId: String?): Boolean =
    event.getJSONObject("user").optString("id") == userId
}
