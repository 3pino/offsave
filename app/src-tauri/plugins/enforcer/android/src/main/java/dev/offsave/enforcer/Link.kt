package dev.offsave.enforcer

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import dev.threepino.pinohub.PinohubLink
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * サーバーとのやり取り。pinohub がこのアプリと同じサーバーにつながっていれば、pinohub の `up` で送り、
 * 返事は pinohub の push で受ける（[onPinohub]）。そうでなければ、自分の WebSocket（`/api/ws/device`）。
 *
 * 60 秒ごとにハートビートを送る。ハートビートには監視の状態と前面のアプリを載せ、
 * 続いている利用区間はここで区切って送る。返事の方針で、制限を更新する。
 * 切れたら間隔を空けて再接続する。接続できなくても、最後に受け取った方針で制限は続く。
 * pinohub 経由の返事が 2 回続けて来なければ、しばらく自分の WebSocket に戻る。
 */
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

/** Logs a connect failure without exception message text and returns the safe error label. */
internal fun recordConnectFailure(error: Throwable): String {
  val kind = exceptionType(error)
  dev.threepino.diag.NativeLog.w("link", "connect failed: $kind")
  return kind
}

/** Logs a policy apply failure without exception message text and returns the safe error label. */
internal fun recordPolicyFailure(error: Throwable): String {
  val kind = exceptionType(error)
  dev.threepino.diag.NativeLog.w("link", "failed to apply policy: $kind")
  return "方針を読めません: $kind"
}

class Link(private val agent: Agent) {
  companion object {
    const val HEARTBEAT_MS = 60_000L
    private const val MAX_BACKOFF_MS = 30_000L
    /** pinohub 経由のハートビートの返事を待つ時間。 */
    private const val UP_ANSWER_MS = 45_000L
    /** pinohub 経由をやめたあと、もう一度試すまで。 */
    private const val UP_OFF_MS = 10 * 60_000L
    /** 電源オフの通知が送り出されるのを待つ上限と、送り出したあとに待つ時間。 */
    private const val SHUTDOWN_FLUSH_MS = 3_000L
    private const val SHUTDOWN_LINGER_MS = 1_000L
    /** 電源オフの通知からこの時間生きていたら、電源は切れていない。 */
    private const val SHUTDOWN_ABORTED_MS = 2 * 60_000L
  }

  private enum class Via { NONE, SOCKET, PINOHUB }

  private val client: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .pingInterval(HEARTBEAT_MS, TimeUnit.MILLISECONDS)
    .build()

  private val thread = HandlerThread("offsave-link").also { it.start() }
  private val handler = Handler(thread.looper)

  @Volatile private var socket: WebSocket? = null
  /** 自分の WebSocket が開いている。 */
  @Volatile private var socketOpen = false
  @Volatile private var via = Via.NONE
  /** サーバーとやり取りできている（自分の WebSocket か、pinohub 経由）。 */
  val connected: Boolean get() = via == Via.PINOHUB || socketOpen
  val viaName: String get() = via.name.lowercase()
  @Volatile var lastError: String? = null
    private set
  @Volatile var lastPolicyAt = 0L
    private set

  private var running = false
  private var backoff = 2_000L
  private var connecting = false
  private val disconnectLogGate = DisconnectLogGate()
  private val pendingReports = ArrayList<JSONObject>()
  private val sentLabels = HashSet<String>()

  // pinohub 経由（handler のスレッドだけが触る）
  private var upRef = 0L
  /** 返事を待っているハートビートの ref（-1: 待っていない）。 */
  private var upWaiting = -1L
  private var upWaitingSince = 0L
  private var upMisses = 0
  private var pinohubOffUntil = 0L
  /** 直前のハートビートで送った、電源を切った時刻（無ければ 0）。 */
  private var sentShutdownAt = 0L

  private val tick = object : Runnable {
    override fun run() {
      if (!running) return
      // 開始できなかったときなどのために、常駐サービスの状態を定期的にも合わせる
      agent.syncKeepAlive()
      step()
      handler.postDelayed(this, HEARTBEAT_MS)
    }
  }

  fun start() {
    handler.post {
      if (running) return@post
      running = true
      dev.threepino.diag.NativeLog.i("link", "started")
      step()
      handler.postDelayed(tick, HEARTBEAT_MS)
    }
  }

  /** 止める。`bye` を送るのは、利用者が意図して止めるときだけ。 */
  fun stop(bye: Boolean) {
    handler.post {
      if (running) dev.threepino.diag.NativeLog.i("link", "stopped bye=$bye")
      running = false
      handler.removeCallbacksAndMessages(null)
      val msg = JSONObject().put("type", "bye")
      if (bye) {
        if (via == Via.PINOHUB) sendUp(msg) else socket?.send(msg.toString())
      }
      socket?.close(1000, "bye")
      socket = null
      socketOpen = false
      connecting = false
      via = Via.NONE
      upWaiting = -1
    }
  }

  /**
   * 電源を切ることを通知する。このあとハートビートを送ると「接続中」に戻ってしまうので、止める。
   * 送り出したら（送れないときも）[done] を呼ぶ。
   */
  fun powerOff(done: () -> Unit) {
    handler.post {
      running = false
      handler.removeCallbacksAndMessages(null)
      // 前の版のサーバーは reason を読み飛ばして、「停止」にする
      val msg = JSONObject().put("type", "bye").put("reason", "shutdown")
      val ws = socket
      val sent = when {
        via == Via.PINOHUB -> sendUp(msg)
        socketOpen && ws != null -> ws.send(msg.toString())
        else -> false
      }
      if (sent) {
        val deadline = SystemClock.elapsedRealtime() + SHUTDOWN_FLUSH_MS
        while (ws != null && ws.queueSize() > 0 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        SystemClock.sleep(SHUTDOWN_LINGER_MS)
      }
      done()
      // シャットダウンが取りやめられたときは、再開する
      handler.postDelayed({
        agent.prefs.shutdownAt = 0
        start()
      }, SHUTDOWN_ABORTED_MS)
    }
  }

  /** ハートビートを送る。pinohub 経由で送れなければ、自分の WebSocket で。 */
  private fun step() {
    if (tryPinohub()) return
    val ws = socket
    if (socketOpen && ws != null) sendHeartbeat { ws.send(it) } else connect()
  }

  // ---- pinohub 経由 ----

  /** pinohub 経由でハートビートを送れたら true。使えないときは false（自分の WebSocket を使う）。 */
  private fun tryPinohub(): Boolean {
    val now = SystemClock.elapsedRealtime()
    if (now < pinohubOffUntil) return false
    val prefs = agent.prefs
    if (prefs.token.isNullOrEmpty()) return false
    val server = PinohubLink.server(agent.context)
    if (server.state != "connected" || !OffsavePush.usesPinohub(prefs.serverUrl, server.url, prefs.devUser)) {
      leavePinohub()
      return false
    }
    if (via == Via.PINOHUB && upWaiting >= 0 && now - upWaitingSince > UP_ANSWER_MS) {
      upMisses++
      if (upMisses >= 2) {
        offPinohub("Pinohub 経由の返事が来ません", "no_answer")
        return false
      }
    }
    val ref = ++upRef
    if (!sendHeartbeat { sendUp(JSONObject(it), ref) }) {
      offPinohub(lastError ?: "Pinohub に送れません", "send_failed")
      return false
    }
    if (via != Via.PINOHUB) {
      via = Via.PINOHUB
      lastError = null
      disconnectLogGate.onConnected()
      dev.threepino.diag.NativeLog.i("link", "connected via=pinohub")
      closeSocket()
    }
    if (upWaiting < 0) upWaitingSince = now
    upWaiting = ref
    return true
  }

  /** pinohub に渡す。だめなら false（理由は [lastError]）。 */
  private fun sendUp(msg: JSONObject, ref: Long = ++upRef): Boolean {
    val token = agent.prefs.token ?: return false
    val why = PinohubLink.up(agent.context, OffsavePush.up(token, msg, ref)) ?: return true
    lastError = "Pinohub に送れません（$why）"
    return false
  }

  /** pinohub が使えなくなった（サーバーが違う・つながっていない）。罰なしで自分の WebSocket に戻る。 */
  private fun leavePinohub() {
    if (via != Via.PINOHUB) return
    via = Via.NONE
    upWaiting = -1
    upMisses = 0
    sentLabels.clear()
    agent.tracker.onDisconnected()
  }

  /** pinohub 経由がうまくいかない。しばらく自分の WebSocket を使う。 */
  private fun offPinohub(why: String, logKind: String) {
    leavePinohub()
    upWaiting = -1
    upMisses = 0
    agent.tracker.onDisconnected()
    pinohubOffUntil = SystemClock.elapsedRealtime() + UP_OFF_MS
    lastError = why
    dev.threepino.diag.NativeLog.w("link", "pinohub fallback: $logKind")
    connect()
  }

  private fun closeSocket() {
    val ws = socket ?: return
    socket = null
    socketOpen = false
    connecting = false
    ws.close(1000, "pinohub")
  }

  /** pinohub の push で届いた、`up` への返事（`policy`・`error`）。 */
  fun onPinohub(data: JSONObject) {
    handler.post {
      val (type, ref) = OffsavePush.reply(data) ?: return@post
      if (ref >= 0) upMisses = 0
      when (type) {
        "policy" -> {
          // 待っていたハートビートへの返事なら、送った利用区間が届いた
          val ack = ref >= 0 && ref == upWaiting && via == Via.PINOHUB
          if (ack) upWaiting = -1
          applyPolicy(data.toString(), ack)
        }
        "error" -> {
          val message = data.optString("message")
          // 送ったものへのエラー（トークンが違う・別のユーザー）は、自分の WebSocket で確認し直す
          if (ref >= 0 && via == Via.PINOHUB) offPinohub(message, "server_error") else lastError = message
        }
      }
    }
  }

  private fun wsUrl(base: String): String {
    val lower = base.lowercase()
    val ws = when {
      lower.startsWith("https://") -> "wss://" + base.substring(8)
      lower.startsWith("http://") -> "ws://" + base.substring(7)
      else -> throw IllegalArgumentException("サーバーの URL の先頭は http:// か https:// にしてください")
    }
    return ws.trimEnd('/') + "/api/ws/device"
  }

  private fun connect() {
    if (connecting || socketOpen || via == Via.PINOHUB || !running) return
    val prefs = agent.prefs
    val base = prefs.serverUrl
    val token = prefs.token
    if (base.isNullOrEmpty() || token.isNullOrEmpty()) return
    connecting = true
    val request = try {
      Request.Builder()
        .url(wsUrl(base))
        .header("x-device-token", token)
        .apply { prefs.devUser?.takeIf { it.isNotEmpty() }?.let { header("x-dev-user", it) } }
        .build()
    } catch (e: Exception) {
      lastError = recordConnectFailure(e)
      connecting = false
      return
    }
    socket = client.newWebSocket(request, object : WebSocketListener() {
      override fun onOpen(webSocket: WebSocket, response: Response) {
        handler.post {
          // pinohub 経由に切り替えたあとに開いたもの
          if (webSocket !== socket) {
            webSocket.close(1000, "pinohub")
            return@post
          }
          connecting = false
          socketOpen = true
          via = Via.SOCKET
          lastError = null
          backoff = 2_000L
          disconnectLogGate.onConnected()
          dev.threepino.diag.NativeLog.i("link", "connected via=socket")
          sendHeartbeat { webSocket.send(it) }
        }
      }

      override fun onMessage(webSocket: WebSocket, text: String) {
        handler.post { if (webSocket === socket) handleMessage(text) }
      }

      override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        handler.post { onLost(webSocket, "閉じられました（$code）", "closed_$code") }
      }

      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        val reasonKind: String
        val why = when (response?.code) {
          401 -> {
            reasonKind = "http_401"
            "このデバイスの登録が外れています（削除された可能性があります。設定の「連携を解除する」のあと、もう一度接続してください）"
          }
          null -> {
            reasonKind = exceptionType(t)
            t.message ?: reasonKind
          }
          else -> {
            reasonKind = "http_${response.code}"
            "HTTP ${response.code}"
          }
        }
        handler.post { onLost(webSocket, why, reasonKind) }
      }
    })
  }

  private fun onLost(ws: WebSocket, why: String, reasonKind: String) {
    if (ws !== socket) return
    val wasConnected = socketOpen || via == Via.SOCKET
    socket = null
    socketOpen = false
    if (via == Via.SOCKET) via = Via.NONE
    connecting = false
    lastError = why
    if (disconnectLogGate.shouldLog(wasConnected, reasonKind)) {
      dev.threepino.diag.NativeLog.w("link", "disconnected: $reasonKind")
    }
    sentLabels.clear() // 届いたか分からないので、つながったときにもう一度送る
    agent.tracker.onDisconnected()
    if (!running) return
    // 次のハートビートを待たずに、間隔を空けて送り直す（pinohub が使えれば、そちらで）
    handler.postDelayed({ step() }, backoff)
    backoff = minOf(backoff * 2, MAX_BACKOFF_MS)
  }

  // ---- 送信 ----

  /** すぐにハートビートを送る（監視が外れたときなど）。つながっていなければ、つなぎにいく。 */
  fun heartbeatNow() {
    handler.post { if (running) step() }
  }

  /** ハートビートと、たまっているものを [send] で送る。どれかが送れなければ false。 */
  private fun sendHeartbeat(out: (String) -> Boolean): Boolean {
    var ok = true
    val ws = object {
      fun send(text: String) {
        if (ok && !out(text)) ok = false
      }
    }
    val now = agent.now()
    val tracker = agent.tracker
    tracker.cut(now)

    val unlocks = tracker.beginUploadUnlocks()
    for (u in unlocks) {
      ws.send(
        JSONObject().put("type", "unlock").put("reason", u.reason)
          .put("started_at", u.startedAt).put("until", u.until).toString(),
      )
    }
    val segments = tracker.beginUploadSegments()
    if (segments.isNotEmpty()) {
      // 初めて送るアプリの表示名を添える（友達の画面でパッケージ名の代わりに出す）
      val fresh = segments.map { it.key }.distinct().filter { it.startsWith("android:") && sentLabels.add(it) }
      val labels = fresh.map { JSONObject().put("key", it).put("label", agent.appLabel(it.removePrefix("android:"))) }
      ws.send(
        JSONObject().put("type", "usage")
          .put("segments", JSONArray(segments.map(Wire::segmentJson)))
          .put("labels", JSONArray(labels)).toString(),
      )
      // アイコンも、初めて送るアプリだけ（友達の画面で、アプリ名の横に出す）
      val icons = fresh.mapNotNull { key ->
        Icons.pngBase64(agent.context, key.removePrefix("android:"))?.let { JSONObject().put("key", key).put("png", it) }
      }
      if (icons.isNotEmpty()) ws.send(JSONObject().put("type", "icons").put("icons", JSONArray(icons)).toString())
    }
    val pages = tracker.beginUploadPages()
    if (pages.isNotEmpty()) {
      ws.send(JSONObject().put("type", "pages").put("pages", JSONArray(pages.map(Wire::pageJson))).toString())
    }
    for (r in pendingReports.toList()) ws.send(r.toString())
    if (ok) pendingReports.clear()

    // off にされた設定があれば通知する（プロセスが再起動したときもここで気づく。送るのはこの直後）
    agent.watch.check()

    val flags = agent.flags()
    sentShutdownAt = agent.prefs.shutdownAt
    ws.send(
      JSONObject().put("type", "heartbeat")
        // 電源が切れていた期間をサーバーが知るため（前の版のサーバーは読み飛ばす）
        .put("uptime_ms", SystemClock.elapsedRealtime())
        .apply { if (sentShutdownAt > 0) put("off_at", sentShutdownAt) }
        .put(
          "flags",
          JSONObject().put("accessibility", flags.accessibility)
            .put("device_admin", flags.deviceAdmin)
            .put("battery_unrestricted", flags.batteryUnrestricted)
            .put("paused", flags.paused),
        )
        .put("foreground", tracker.foregroundKey ?: JSONObject.NULL)
        .put("app_version", agent.appVersion)
        .put("last_event_id", tracker.lastEventId ?: JSONObject.NULL)
        .toString(),
    )
    tracker.persist()
    return ok
  }

  /** 友達に通知するイベント。つながっていなければ、つながったときに送る。 */
  fun report(kind: String, message: String) {
    val msg = JSONObject().put("type", "report").put("kind", kind).put("message", message)
    handler.post {
      val ws = socket
      val sent = when {
        via == Via.PINOHUB -> sendUp(msg)
        socketOpen && ws != null -> ws.send(msg.toString())
        else -> false
      }
      if (!sent && pendingReports.size < 20) pendingReports.add(msg)
    }
  }

  /** 一時解除をすぐ通知する。つながっていなければ、次のハートビートで送る。 */
  fun unlockNow() = heartbeatNow()

  // ---- 受信 ----

  private fun handleMessage(text: String) {
    val o = try {
      JSONObject(text)
    } catch (_: Exception) {
      return
    }
    when (o.optString("type")) {
      "policy" -> applyPolicy(text, ack = true)
      "event" -> agent.onEvent(o.getJSONObject("event"))
      "error" -> lastError = o.optString("message")
    }
  }

  private fun applyPolicy(text: String, ack: Boolean) {
    try {
      agent.tracker.applyPolicy(text, ack)
      // 電源を切った時刻が届いた
      if (ack && running && sentShutdownAt > 0 && agent.prefs.shutdownAt == sentShutdownAt) agent.prefs.shutdownAt = 0
      lastPolicyAt = System.currentTimeMillis()
      agent.onPolicy()
    } catch (e: Exception) {
      lastError = recordPolicyFailure(e)
    }
  }
}
