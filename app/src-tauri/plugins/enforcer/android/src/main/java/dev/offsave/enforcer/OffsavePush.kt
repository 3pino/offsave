package dev.offsave.enforcer

import org.json.JSONObject

/**
 * pinohub の push で届く、offsave のメッセージ（サーバーの `crates/offsave/src/push.rs`）と、
 * pinohub の `up` で送るメッセージ（サーバーの `crates/offsave/src/up.rs`）。
 */
object OffsavePush {
  /**
   * pinohub の `up` で送るか: このアプリのサーバーが pinohub のサーバーの offsave（`<pinohub のアドレス>/offsave`）で、
   * 開発用のユーザーを使っていないとき。違うサーバーなら、これまでどおり自分の WebSocket でつなぐ。
   */
  fun usesPinohub(appServer: String?, pinohubServer: String, devUser: String?): Boolean {
    if (!devUser.isNullOrEmpty() || appServer.isNullOrEmpty() || pinohubServer.isEmpty()) return false
    return appServer.trimEnd('/').equals(pinohubServer.trimEnd('/') + "/offsave", ignoreCase = true)
  }

  /** `up` の中身: デバイスのトークンと、WebSocket と同じメッセージ。返事に同じ [ref] が付く。 */
  fun up(token: String, msg: JSONObject, ref: Long): JSONObject =
    JSONObject().put("token", token).put("msg", msg).put("ref", ref)

  /** `up` への返事（`policy`・`error`）なら、その種類と `ref`（無ければ -1）。ほかは null。 */
  fun reply(data: JSONObject): Pair<String, Long>? {
    val type = data.optString("type")
    if (type != "policy" && type != "error") return null
    return type to data.optLong("ref", -1)
  }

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
