package dev.offsave.enforcer

import org.json.JSONObject

/** What a server's `error` answer to an `up` means. */
enum class UpError {
  /** The server does not know this device for this account: it has to be registered again. */
  UNREGISTERED,
  /** The server failed: the same data is sent again. */
  SERVER,
  /** The server refused one message for what it holds: sending it again would not help. */
  MESSAGE,
}

/**
 * pinohub の push で届く、offsave のメッセージ（サーバーの `crates/offsave/src/push.rs`）と、
 * pinohub の `up` で送るメッセージ（サーバーの `crates/offsave/src/up.rs`）。
 */
object OffsavePush {
  /** Characters of data in one message. pinohub takes 256 Ki characters; one binder transaction holds about 1 MB. */
  const val BATCH_CHARS = 96_000

  /** How many the server takes in one message: segments and pages, names, icons. */
  const val MAX_SEGMENTS = 1_000
  const val MAX_LABELS = 200
  const val MAX_ICONS = 50

  /** The messages of the server's `up.rs` for a device it does not know. */
  private val UNREGISTERED = listOf("デバイスが登録されていません", "別のユーザーのもの", "Offsave のユーザーではありません")

  /** pinohub のサーバーの offsave のアドレス。 */
  fun address(pinohubServer: String): String = pinohubServer.trimEnd('/') + "/offsave"

  fun sameAddress(saved: String?, address: String): Boolean =
    !saved.isNullOrEmpty() && saved.trimEnd('/').equals(address.trimEnd('/'), ignoreCase = true)

  /** `up` の中身: デバイスのトークンと、サーバーの `DeviceMsg`。返事に同じ [ref] が付く。 */
  fun up(token: String, msg: JSONObject, ref: Long): JSONObject =
    JSONObject().put("token", token).put("msg", msg).put("ref", ref)

  /** `up` への返事（`policy`・`error`）なら、その種類と `ref`（無ければ -1）。他は null。 */
  fun reply(data: JSONObject): Pair<String, Long>? {
    val type = data.optString("type")
    if (type != "policy" && type != "error") return null
    return type to data.optLong("ref", -1)
  }

  fun errorKind(message: String): UpError = when {
    UNREGISTERED.any { message.contains(it) } -> UpError.UNREGISTERED
    // "サーバーの内部エラーです", "サーバー内部でエラーが発生しました"
    message.contains("内部") -> UpError.SERVER
    else -> UpError.MESSAGE
  }

  /** What to show when pinohub did not take a message ([why]: `PinohubLink.up`'s reason). */
  fun unsent(why: String, pinohubState: String): String = when (why) {
    "absent" -> "Pinohub が必要"
    "old_pinohub" -> "Pinohub の更新が必要"
    "denied" -> "Pinohub を利用できません"
    "not_connected" -> if (pinohubState == "off") "Pinohub が停止中" else "Pinohub がサーバーに未接続"
    "server_old" -> "サーバーの更新が必要"
    else -> "サーバーに送信できません"
  }

  /**
   * [items] in batches of at most [maxCount], each of at most [maxChars] characters in all. An item that is longer
   * than [maxChars] by itself is a batch of its own.
   */
  fun <T> batches(items: List<T>, maxCount: Int, maxChars: Int = BATCH_CHARS, chars: (T) -> Int): List<List<T>> {
    val out = ArrayList<List<T>>()
    var batch = ArrayList<T>()
    var size = 0
    for (item in items) {
      val n = chars(item)
      if (batch.isNotEmpty() && (batch.size >= maxCount || size + n > maxChars)) {
        out.add(batch)
        batch = ArrayList()
        size = 0
      }
      batch.add(item)
      size += n
    }
    if (batch.isNotEmpty()) out.add(batch)
    return out
  }

  /** `{"type":"event","event":{…}}` の `event`（サーバーの `ServerMsg::Event` と同じ形）。他の形は null。 */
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
