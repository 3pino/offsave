package dev.offsave.enforcer

/**
 * 通知したイベントの ID（新しいものから `limit` 個）。友達のイベントは、デバイスの WebSocket と pinohub の push の
 * 両方から届くことがあるので、2 回目は通知しない。保存の形は、改行で区切った ID の並び（新しい順）。
 */
class SeenEvents(saved: String?, private val limit: Int = 64) {
  private val ids = ArrayDeque((saved ?: "").split('\n').filter { it.isNotEmpty() }.take(limit))

  /** 初めてなら覚えて true。覚えていれば false。 */
  fun add(id: String): Boolean {
    if (id in ids) return false
    ids.addFirst(id)
    while (ids.size > limit) ids.removeLast()
    return true
  }

  fun save(): String = ids.joinToString("\n")
}
