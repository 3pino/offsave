package dev.offsave.enforcer

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import dev.threepino.diag.NativeLog
import dev.threepino.pinohub.PinohubLink
import dev.threepino.pinohub.Server
import org.json.JSONArray
import org.json.JSONObject

/** Emits disconnect logs only when leaving a connected state or when the failure reason kind changes. */
internal class DisconnectLogGate {
  private var lastReason: String? = null

  fun shouldLog(wasConnected: Boolean, reasonKind: String): Boolean {
    val emit = wasConnected || lastReason != reasonKind
    lastReason = reasonKind
    return emit
  }

  fun onConnected() {
    lastReason = null
  }
}

/** Logs a policy apply failure without exception message text and returns the safe error label. */
internal fun recordPolicyFailure(error: Throwable): String {
  val kind = exceptionType(error)
  NativeLog.w("link", "failed to apply policy: $kind")
  return "方針を読めません: $kind"
}

/**
 * サーバーとのやり取り。すべて pinohub の接続に乗せる: pinohub の `up` で送り、返事は pinohub の push で受ける
 * （[onPinohub]）。このアプリは、サーバーへの接続を持たない。
 *
 * 60 秒ごとにハートビートを送る。ハートビートには監視の状態と前面のアプリを載せ、続いている利用区間はここで区切る。
 * 返事の方針で、制限を更新する。送れない間も、区間は保存し、最後に受け取った方針で制限は続く。
 *
 * 利用の記録は、このデバイスの登録を受け付けたサーバーのみに送る。pinohub のアドレスが変わった場合と、登録が
 * 拒まれた場合は、ハートビートのみを送り、受け付けられてから残りを送る（[UpState]）。
 */
class Link(private val agent: Agent) {
  companion object {
    const val HEARTBEAT_MS = 60_000L
    /** 電源オフの通知を送ったあとに待つ時間。 */
    private const val SHUTDOWN_LINGER_MS = 1_000L
    /** 電源オフの通知からこの時間生きていたら、電源は切れていない。 */
    private const val SHUTDOWN_ABORTED_MS = 2 * 60_000L
    private const val MAX_PENDING_REPORTS = 20
  }

  private val thread = HandlerThread("offsave-link").also { it.start() }
  private val handler = Handler(thread.looper)

  /** 最後のハートビートに、サーバーが応答した。 */
  @Volatile var connected = false
    private set
  @Volatile var lastError: String? = null
    private set
  @Volatile var lastPolicyAt = 0L
    private set

  // ここから下は、handler のスレッドだけが触る
  private var running = false
  private val state = UpState(System.currentTimeMillis())
  private val disconnectLogGate = DisconnectLogGate()
  private val pendingReports = ArrayList<JSONObject>()
  private val sentLabels = HashSet<String>()
  /** 直前のハートビートで送った、電源を切った時刻（無ければ 0）。 */
  private var sentShutdownAt = 0L

  private val tick = object : Runnable {
    override fun run() {
      if (!running) return
      safely {
        // 開始できなかったときなどのために、常駐サービスの状態を定期的にも合わせる
        agent.syncKeepAlive()
        step()
      }
      handler.postDelayed(this, HEARTBEAT_MS)
    }
  }

  fun start() = post {
    if (running) return@post
    running = true
    NativeLog.i("link", "started")
    handler.postDelayed(tick, HEARTBEAT_MS)
    step()
  }

  /** 止める。`bye` を送るのは、利用者が意図して止めるときだけ。 */
  fun stop(bye: Boolean) {
    // 呼んだ側がこのあと設定を消すので、先に読む
    val token = agent.prefs.token
    post {
      if (running) NativeLog.i("link", "stopped bye=$bye")
      running = false
      handler.removeCallbacksAndMessages(null)
      if (bye && !token.isNullOrEmpty()) send(token, JSONObject().put("type", "bye"), state.next())
      state.lost()
      pendingReports.clear()
      sentLabels.clear()
      connected = false
    }
  }

  /**
   * 電源を切ることを通知する。このあとハートビートを送ると「接続中」に戻ってしまうので、止める。
   * 送り出したら（送れないときも）[done] を呼ぶ。
   */
  fun powerOff(done: () -> Unit) = post {
    running = false
    handler.removeCallbacksAndMessages(null)
    // シャットダウンが取りやめられたときは、再開する
    handler.postDelayed({
      agent.prefs.shutdownAt = 0
      start()
    }, SHUTDOWN_ABORTED_MS)
    try {
      val token = agent.prefs.token
      val msg = JSONObject().put("type", "bye").put("reason", "shutdown")
      if (!token.isNullOrEmpty() && send(token, msg, state.next()) == null) SystemClock.sleep(SHUTDOWN_LINGER_MS)
    } finally {
      done()
    }
  }

  /** [done] は、送り出したあと（送れないときも）に呼ぶ。 */
  fun heartbeatNow(done: () -> Unit = {}) = post {
    try {
      if (running) step()
    } finally {
      done()
    }
  }

  /** 一時解除をすぐ通知する。送れなければ、次のハートビートで送る。 */
  fun unlockNow() = heartbeatNow()

  /** このデバイスを（もう一度）登録した。サーバーとのやり取りを、始めから行う。 */
  fun registered() = post {
    state.registered()
    pendingReports.clear()
    sentLabels.clear()
    connected = false
    lastError = null
    if (running) step()
  }

  /**
   * 友達に通知するイベント。送れなければ、次のハートビートで送る。
   * サーバーは、[key] が同じ報告を、デバイスが違っても 1 回だけ通知する。
   */
  fun report(kind: String, message: String, key: String? = null) {
    val msg = JSONObject().put("type", "report").put("kind", kind).put("message", message).putOpt("key", key)
    post {
      val token = agent.prefs.token
      val sent = !token.isNullOrEmpty() && accepts(addressOf(PinohubLink.server(agent.context))) &&
        send(token, msg, state.next()) == null
      if (!sent && pendingReports.size < MAX_PENDING_REPORTS) pendingReports.add(msg)
    }
  }

  private fun step() {
    val token = agent.prefs.token
    if (token.isNullOrEmpty()) return
    val tracker = agent.tracker
    // 区間は、送れない間も区切って保存する
    tracker.cut(agent.now())
    // off にされた設定があれば通知する（プロセスが再起動したときもここで気づく）
    agent.watch.check()

    val server = PinohubLink.server(agent.context)
    if (state.unanswered(SystemClock.elapsedRealtime())) fail("サーバーの応答がありません", "no_answer")
    // v が 0: pinohub が答えない（更新中など）。最後に受け取ったアドレスのまま送ってみる
    if (!server.installed || (server.v > 0 && server.url.isEmpty())) {
      state.lost()
      tracker.onDisconnected()
      if (server.installed) fail("サーバーが未設定", "unset") else fail("Pinohub が必要", "absent")
      tracker.persist()
      return
    }

    val address = addressOf(server)
    val full = accepts(address)
    val ref = state.next()
    val why = heartbeat(token, ref, full)
    tracker.persist()
    if (why != null) {
      state.lost()
      tracker.onDisconnected()
      fail(if (server.v == 0) "Pinohub が停止中" else OffsavePush.unsent(why, server.state), why)
      return
    }
    state.sent(ref, address, full, SystemClock.elapsedRealtime())
  }

  /** ハートビートを送る。[full] なら、たまっているものも先に送る。送れなければ、pinohub の理由を返す。 */
  private fun heartbeat(token: String, ref: Long, full: Boolean): String? {
    var why: String? = null
    // 1 件でも送れなければ、残りは送らない
    val put = { msg: JSONObject ->
      if (why == null) why = send(token, msg, ref)
      why == null
    }
    val tracker = agent.tracker

    if (full) {
      for (u in tracker.beginUploadUnlocks()) {
        put(
          JSONObject().put("type", "unlock").put("reason", u.reason)
            .put("started_at", u.startedAt).put("until", u.until),
        )
      }
      usage(tracker.beginUploadSegments(), put)
      val pages = tracker.beginUploadPages().map(Wire::pageJson)
      for (batch in OffsavePush.batches(pages, OffsavePush.MAX_SEGMENTS) { it.toString().length }) {
        put(JSONObject().put("type", "pages").put("pages", JSONArray(batch)))
      }
      for (r in pendingReports) put(r)
      if (why == null) pendingReports.clear()
    }

    val flags = agent.flags()
    sentShutdownAt = agent.prefs.shutdownAt
    put(
      JSONObject().put("type", "heartbeat")
        // 電源が切れていた期間をサーバーが知るため
        .put("uptime_ms", SystemClock.elapsedRealtime())
        .apply { if (sentShutdownAt > 0) put("off_at", sentShutdownAt) }
        .put(
          "flags",
          JSONObject().put("accessibility", flags.accessibility)
            .put("device_admin", flags.deviceAdmin)
            .put("battery_unrestricted", flags.batteryUnrestricted)
            .put("paused", flags.paused),
        )
        .put("foreground", tracker.foregroundKey?.takeIf { full } ?: JSONObject.NULL)
        .put("app_version", agent.appVersion),
    )
    return why
  }

  /** 利用区間を、サーバーが 1 件で受ける数と、pinohub が受ける大きさに分けて送る。 */
  private fun usage(segments: List<Segment>, put: (JSONObject) -> Boolean) {
    if (segments.isEmpty()) return
    // 初めて送るアプリの表示名を添える
    val fresh = segments.map { it.key }.distinct().filter { it.startsWith("android:") && sentLabels.add(it) }
    val labels = fresh.map { JSONObject().put("key", it).put("label", agent.appLabel(it.removePrefix("android:"))) }
    val chars = { o: JSONObject -> o.toString().length }
    val runs = OffsavePush.batches(segments.map(Wire::segmentJson), OffsavePush.MAX_SEGMENTS, chars = chars)
    val names = OffsavePush.batches(labels, OffsavePush.MAX_LABELS, chars = chars)
    for (i in 0 until maxOf(runs.size, names.size)) {
      val sent = put(
        JSONObject().put("type", "usage")
          .put("segments", JSONArray(runs.getOrElse(i) { emptyList() }))
          .put("labels", JSONArray(names.getOrElse(i) { emptyList() })),
      )
      // 送れないときは、アイコンを作らない
      if (!sent) return
    }
    // アイコンも、初めて送るアプリだけ
    val icons = fresh.mapNotNull { key ->
      Icons.pngBase64(agent.context, key.removePrefix("android:"))?.let { JSONObject().put("key", key).put("png", it) }
    }
    for (batch in OffsavePush.batches(icons, OffsavePush.MAX_ICONS, chars = chars)) {
      put(JSONObject().put("type", "icons").put("icons", JSONArray(batch)))
    }
  }

  /** いまの送信先。pinohub がアドレスを答えない間は、最後に受け付けられたアドレス。 */
  private fun addressOf(server: Server): String =
    if (server.url.isEmpty()) agent.prefs.serverUrl.orEmpty() else OffsavePush.address(server.url)

  /** pinohub に渡す。サーバーへ送り出せたら null、だめなら pinohub の理由。 */
  private fun send(token: String, msg: JSONObject, ref: Long): String? =
    PinohubLink.up(agent.context, OffsavePush.up(token, msg, ref))

  /** このアドレスのサーバーが、このデバイスの登録を受け付けている。 */
  private fun accepts(address: String): Boolean =
    !agent.prefs.rejected && OffsavePush.sameAddress(agent.prefs.serverUrl, address)

  /** pinohub の push で届いた、`up` への返事とルールの変更（`policy`・`error`）。 */
  fun onPinohub(data: JSONObject) = post {
    if (!agent.prefs.configured) return@post
    val (type, ref) = OffsavePush.reply(data) ?: return@post
    if (type == "error") {
      refused(ref, data.optString("message"))
      return@post
    }
    val answer = state.policy(ref, SystemClock.elapsedRealtime()) ?: return@post
    if (ref >= 0) accepted(answer.address)
    applyPolicy(data.toString(), answer.ack, arrived = answer.address != null)
    // 受け付けられたので、控えていた分を送る
    if (answer.sendRest && running) step()
  }

  private fun accepted(address: String?) {
    if (!connected) NativeLog.i("link", "connected")
    connected = true
    lastError = null
    disconnectLogGate.onConnected()
    agent.prefs.rejected = false
    address?.let { agent.prefs.serverUrl = it }
  }

  private fun refused(ref: Long, message: String) {
    when (state.error(ref, message) ?: return) {
      UpError.UNREGISTERED -> {
        agent.prefs.rejected = true
        agent.tracker.onDisconnected()
        fail("デバイスの登録が外れています", "unregistered")
      }
      UpError.SERVER -> {
        agent.tracker.onDisconnected()
        fail(message, "server_error")
      }
      UpError.MESSAGE -> {
        lastError = message
        NativeLog.w("link", "the server refused a message")
      }
    }
  }

  private fun fail(message: String, kind: String) {
    val wasConnected = connected
    connected = false
    lastError = message
    // 届いたか分からないので、次に送るときは、表示名とアイコンも送る
    sentLabels.clear()
    if (disconnectLogGate.shouldLog(wasConnected, kind)) NativeLog.w("link", "disconnected: $kind")
  }

  /** [arrived]: the answer to the latest heartbeat. */
  private fun applyPolicy(text: String, ack: Boolean, arrived: Boolean) {
    try {
      agent.tracker.applyPolicy(text, ack)
      // 電源を切った時刻が届いた
      if (arrived && running && sentShutdownAt > 0 && agent.prefs.shutdownAt == sentShutdownAt) agent.prefs.shutdownAt = 0
      lastPolicyAt = System.currentTimeMillis()
      agent.onPolicy(latest = arrived)
    } catch (e: Exception) {
      lastError = recordPolicyFailure(e)
    }
  }

  private fun post(block: () -> Unit) {
    handler.post { safely(block) }
  }

  // ここで例外が外へ出るとプロセスが終わり、監視も止まるので、記録して続ける
  private fun safely(block: () -> Unit) {
    try {
      block()
    } catch (e: Exception) {
      logDiagError("link", "failed", e)
    }
  }
}
