package dev.offsave.enforcer

/**
 * 常駐サービス（と、その通知）が要る理由。Accessibility が接続している間は、システムがプロセスを保持するので要らない。
 * 自分で外している間（一時停止）と、無効の間は、常駐サービスがプロセスを保持する。
 */
enum class KeepReason { PAUSED, DISABLED, NOT_CONNECTED }

object KeepAlive {
  /**
   * @param connected Accessibility がこのプロセスに接続している
   * @param enabled Android の設定で Accessibility が有効（接続の前でも true）
   * @param paused 一時停止中（接続が残っていても、外れるので要る）。戻して接続を待つ間も含む
   * @return 常駐サービスが要らなければ null
   */
  fun reason(configured: Boolean, connected: Boolean, enabled: Boolean, paused: Boolean): KeepReason? = when {
    !configured -> null
    paused -> KeepReason.PAUSED
    connected -> null
    enabled -> KeepReason.NOT_CONNECTED
    else -> KeepReason.DISABLED
  }
}

/** 常駐サービスが前景になるのを待つ。 */
class ForegroundGate {
  @Volatile var running = false
    private set
  private val waiting = ArrayList<(Boolean) -> Unit>()
  val hasWaiting: Boolean get() = waiting.isNotEmpty()

  /**
   * 前景になっていれば [ready] をすぐ呼ぶ。そうでなければ [start] で開始を頼み、[started] か [failed] で呼ぶ。
   * [start] は、頼めなければ false を返す。
   */
  fun whenRunning(start: () -> Boolean, ready: (Boolean) -> Unit) {
    if (running) return ready(true)
    waiting.add(ready)
    if (!start()) failed()
  }

  fun started() {
    running = true
    answer(true)
  }

  fun failed() = answer(false)

  fun stopped() {
    running = false
  }

  private fun answer(ok: Boolean) {
    val all = waiting.toList()
    waiting.clear()
    all.forEach { it(ok) }
  }
}

/**
 * 一時停止の始め方。順序は、常駐サービスを前景にしてから、Accessibility を外す。
 * 先に外すと、プロセスを保持するものが無くなり、Android がプロセスを凍結して、監視を戻せなくなる。
 * 前景にできないとき、時間内に前景にならないとき、対象のアプリから離れたときは、外さない。
 *
 * @param restricted Android が、このアプリのバックグラウンドの使用を制限している
 * @param whenRunning 常駐サービスを前景にしてから呼び返す（できなければ false）
 * @param held 常駐サービスが実際に前景で、プロセスを保持している（前景への切り替えは、例外なしで無視されることがある）
 * @param remove Accessibility を外す。外せなければ false
 * @param release 常駐サービスが要らなくなっていれば停止する
 */
class PauseBegin(
  private val restricted: () -> Boolean,
  private val whenRunning: ((Boolean) -> Unit) -> Unit,
  private val held: () -> Boolean,
  private val later: (Long, () -> Unit) -> Unit,
  private val stillFront: (String) -> Boolean,
  private val remove: (String) -> Boolean,
  private val release: () -> Unit,
  private val warn: (String) -> Unit,
) {
  companion object {
    const val TIMEOUT_MS = 5_000L
  }

  /** いま待っている開始（無ければ null）。 */
  private var pending: Any? = null
  private var target = ""

  fun begin(pkg: String) {
    // 待っている間に別の対象のアプリへ切り替えたら、そちらで始める
    target = pkg
    if (pending != null) return
    if (restricted()) {
      warn("not started: background use is restricted")
      return
    }
    val mine = Any()
    pending = mine
    later(TIMEOUT_MS) {
      if (pending === mine) {
        pending = null
        warn("not started: the foreground service did not start in time")
        release()
      }
    }
    whenRunning { running ->
      if (pending !== mine) return@whenRunning
      pending = null
      if (!running) {
        warn("not started: no foreground service")
      } else if (!held()) {
        warn("not started: the service is not in the foreground")
        release()
      } else if (!stillFront(target) || !remove(target)) {
        release()
      }
    }
  }
}
