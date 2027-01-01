package dev.offsave.enforcer

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import java.util.concurrent.atomic.AtomicBoolean

/**
 * プロセスに 1 つの本体。前面のアプリの追跡（[Tracker]）、サーバーとの通信（[Link]）、
 * 制限の表示（[Overlay]）をつなぐ。
 * 開始したあとは、連携の解除まで、Accessibility Service とフォアグラウンドサービスのどちらが停止しても、プロセスがある限り動き続ける。
 */
class Agent private constructor(context: Context) {
  companion object {
    @Volatile private var instance: Agent? = null

    fun get(context: Context): Agent =
      instance ?: synchronized(this) {
        instance ?: Agent(context.applicationContext).also { instance = it }
      }

    /** The window list may not be ready as the Accessibility Service connects. */
    private const val FRONT_AFTER_START_MS = 1_000L

    /** Android waits this long for a receiver of a foreground broadcast, then reports an ANR. */
    private const val BROADCAST_LIMIT_MS = 10_000L

    /** 前面として数えないパッケージ（通知シェード・キーボードなど）。 */
    private val IGNORED = setOf("com.android.systemui", "android")

    /**
     * URL を読めないブラウザを使ったときに、友達へ通知するか。`Browsers` の表にあるかだけで決めると、更新で URL バーの ID が変わったブラウザを見落とすので、false にしている。
     */
    const val REPORT_UNSUPPORTED_BROWSERS = false
  }

  val context: Context = context
  val prefs = Prefs(context)
  val stateStore = PrefsStore(context)
  val tracker = Tracker(stateStore)
  val link = Link(this)
  val pause = Pause(this)
  val grayscale = Grayscale(this)
  val watch = SettingsWatch(this)
  val appVersion = "0.1.0"

  private val main = Handler(Looper.getMainLooper())

  /** Accessibility Service がつながっている間だけ入る。 */
  @Volatile var guard: GuardService? = null
  private var overlay: Overlay? = null
  private var imePackages: Set<String>? = null

  val blocking: Boolean get() = overlay?.visible == true

  // サーバーの時刻を基準にし、デバイスを再起動しない限り経過時間（elapsedRealtime）で進める。
  // デバイスの時計を動かして日付をごまかすのを防ぎ、オフラインでも横ばいになる。
  @Volatile private var anchorServer = 0L
  @Volatile private var anchorElapsed = 0L
  private var lastSkewReport = 0L

  fun now(): Long {
    val e = SystemClock.elapsedRealtime()
    return if (anchorServer > 0 && e >= anchorElapsed) anchorServer + (e - anchorElapsed) else System.currentTimeMillis()
  }

  data class Flags(val accessibility: Boolean, val deviceAdmin: Boolean, val batteryUnrestricted: Boolean, val paused: Boolean)

  fun flags(): Flags {
    val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return Flags(
      accessibility = guard != null,
      deviceAdmin = dpm.isAdminActive(ComponentName(context, AdminReceiver::class.java)),
      batteryUnrestricted = pm.isIgnoringBatteryOptimizations(context.packageName),
      paused = pause.pausedFlag,
    )
  }

  private var started = false

  // 画面のオン・オフは前面の記録に反映する（画面オフの間は使っていない）。電源オフ（`ACTION_SHUTDOWN`）は、実行中に登録した受信側にしか届かない
  private val screenReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      when (intent.action) {
        Intent.ACTION_SCREEN_OFF -> {
          onScreenOff()
          // 続けて他のデバイスを使ってもこの分が数えられるように、すぐ送る。pinohub に渡すまでは、眠らせない
          val pending = goAsync()
          val finished = AtomicBoolean()
          val finish = Runnable { if (finished.compareAndSet(false, true)) pending.finish() }
          // pinohub の呼び出しには時間切れが無いので、Android の上限の半分で終える。残りは、メインスレッドが混んでいる場合の余裕
          main.postDelayed(finish, BROADCAST_LIMIT_MS / 2)
          link.heartbeatNow(finish::run)
        }
        Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
          refreshForeground()
          grayscale.sync()
          // 他のデバイスで使った分を、次の定期の送信を待たずに取りに行く
          link.heartbeatNow()
        }
        Intent.ACTION_SHUTDOWN -> {
          // 通知を送り終えるまで、シャットダウンを待たせる（全体で 10 秒まで）
          val pending = goAsync()
          onShutdown { pending.finish() }
        }
      }
    }
  }

  fun start() {
    link.start()
    main.post {
      if (started) return@post
      started = true
      context.registerReceiver(
        screenReceiver,
        IntentFilter().apply {
          addAction(Intent.ACTION_SCREEN_OFF)
          addAction(Intent.ACTION_SCREEN_ON)
          addAction(Intent.ACTION_USER_PRESENT)
          addAction(Intent.ACTION_SHUTDOWN)
        },
      )
      // 一時停止の途中でプロセスが再開したときは、続き（戻すこと）を引き受ける
      pause.resume()
    }
    reevaluate()
  }

  fun stop(bye: Boolean) {
    link.stop(bye)
    main.post {
      if (started) {
        started = false
        runCatching { context.unregisterReceiver(screenReceiver) }
      }
      main.removeCallbacks(wake)
      overlay?.hideAll()
    }
  }

  /** 常駐サービスが要る理由（要らなければ null）。 */
  fun keepReason(): KeepReason? = KeepAlive.reason(
    configured = prefs.configured,
    connected = guard != null,
    enabled = accessibilityEnabled(),
    paused = pause.pausedFlag,
  )

  private fun accessibilityEnabled(): Boolean {
    val cr = context.contentResolver
    return Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1 &&
      ServiceList.contains(
        Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
        context.packageName,
        GuardService::class.java.name,
      )
  }

  /** 常駐サービスの開始・停止を、いまの状態に合わせる。 */
  fun syncKeepAlive() {
    main.post { AgentService.sync(context) }
  }

  fun attachGuard(service: GuardService) {
    guard = service
    main.post {
      overlay?.hideAll()
      overlay = Overlay(service, this)
      reevaluate()
    }
    main.postDelayed({
      readFrontAfterStart(service)
      if (guard === service) grayscale.readFront()
    }, FRONT_AFTER_START_MS)
    link.heartbeatNow()
    syncKeepAlive()
  }

  /**
   * In a new process (after an update, a crash or a reboot), no window change tells what is already in front, so the
   * service reads it once. Skipped while something is in front already (the service also connects again after a pause).
   */
  private fun readFrontAfterStart(service: GuardService) {
    val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    if (guard !== service || tracker.currentKey != null || !power.isInteractive) return
    refreshForeground()
  }

  fun detachGuard(service: GuardService) {
    if (guard !== service) return
    guard = null
    main.post {
      overlay?.hideAll()
      overlay = null
      // 前面が分からなくなるので、白黒を戻す（一時停止で外したときは、使用状況で追い続ける）
      grayscale.sync()
    }
    // 監視が外れると前面のアプリは分からないので、区間を閉じる（一時停止中は、使用状況で追い続ける）
    if (pause.activePackage == null) tracker.onForeground(null, now())
    // 監視が外れたことを、次のハートビートを待たずに伝える（サーバーが状態の変化から友達に通知する）
    link.heartbeatNow()
    // プロセスを保持していた接続が無くなるので、常駐サービスを開始する
    syncKeepAlive()
  }

  fun imes(): Set<String> =
    imePackages ?: run {
      val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
      imm.enabledInputMethodList.map { it.packageName }.toSet().also { imePackages = it }
    }

  /** このパッケージの画面の変化を、前面の変化として扱うか。 */
  fun countsAsForeground(pkg: String): Boolean {
    if (pkg in IGNORED || pkg in imes()) return false
    // オーバーレイを出し入れした直後の、自分の画面の変化は、オーバーレイ自身のものなので前面ではない。
    // それ以外の自分のアプリ（offsave の画面）への切り替えは、普通のアプリとして扱う。
    if (pkg == context.packageName && overlay?.changedRecently() == true) return false
    return true
  }

  /** 前面が変わった。画面オフは null。 */
  fun onForeground(pkg: String?) {
    // 決済アプリなどが前面に来たら、何より先に Accessibility を外す（アプリが確認するより前に）
    pause.onForeground(pkg)
    grayscale.onFront(pkg)
    tracker.onForeground(pkg?.let { "android:$it" }, now())
    guard?.watchBrowser(pkg?.takeIf { Browsers.supported(it) })
    if (pkg != null) checkUnsupportedBrowser(pkg)
    // 設定を触ってアプリに戻ってきたとき、off にされたものがあれば友達に通知する
    if (pkg == context.packageName) main.postDelayed({ watch.check() }, 1_000L)
    reevaluate()
  }

  /** アプリ内の「Android の設定」を開くよう、画面から読まれる。 */
  @Volatile var settingsRequested = false
  private var lastRedirectAt = 0L

  /**
   * 「アプリ情報」の画面（無効化・アンインストール・強制停止のボタンがある）が開かれた。
   * 友達には通知せず、ホームを経て、アプリ内の「Android の設定」（ボタンの無い、項目へ直接飛ぶリンク）に案内する。
   */
  fun redirectToAndroidSettings() {
    val t = SystemClock.elapsedRealtime()
    if (t - lastRedirectAt < 2_000L) return
    lastRedirectAt = t
    settingsRequested = true
    guard?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
    main.postDelayed({
      val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return@postDelayed
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
      runCatching { context.startActivity(intent) }
    }, 300L)
  }

  /** ブラウザで見ているサイト（ホスト名だけ）と、見ているページの題名。 */
  fun onDomain(host: String?, title: String? = null) {
    tracker.onDomain(host, now(), title)
    reevaluate()
  }

  private val browserPackages: Set<String> by lazy {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
    context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
      .map { it.activityInfo.packageName }.toSet()
  }
  private val unsupportedReportedAt = HashMap<String, Long>()

  /**
   * URL を読めないブラウザは、サイトの制限が効かないので、友達に通知する（同じブラウザは 1 時間に 1 回）。
   */
  private fun checkUnsupportedBrowser(pkg: String) {
    if (!REPORT_UNSUPPORTED_BROWSERS) return
    if (Browsers.supported(pkg) || pkg !in browserPackages || pkg == context.packageName) return
    val t = SystemClock.elapsedRealtime()
    if (t - (unsupportedReportedAt[pkg] ?: -3_600_000L) < 3_600_000L) return
    unsupportedReportedAt[pkg] = t
    link.report("unsupported_browser", "対応していないブラウザ「${appLabel(pkg)}」を使いました（サイトの制限は効きません）")
  }

  fun onScreenOff() {
    pause.onScreenOff()
    onForeground(null)
  }

  /**
   * 電源を切る・再起動するとき。時刻を残してから、サーバーに通知する。届かなくても（圏外・機内モード）、
   * 起動したあとのハートビートがこの時刻を送る。
   */
  fun onShutdown(done: () -> Unit) {
    grayscale.shutdown()
    val at = now()
    prefs.shutdownAt = at
    tracker.onForeground(null, at)
    tracker.persist()
    link.powerOff(done)
  }

  /** 画面が点いたとき、いまの前面を調べ直す。 */
  fun refreshForeground() {
    val pkg = guard?.rootInActiveWindow?.packageName?.toString()
    if (pkg != null && countsAsForeground(pkg)) onForeground(pkg)
  }

  private val wake = Runnable { doEvaluate() }

  fun reevaluate() {
    main.post { doEvaluate() }
  }

  private fun doEvaluate() {
    main.removeCallbacks(wake)
    val now = now()
    val d = tracker.decide(now)

    // 制限に達したとき、どのアプリ・サイトかを友達に伝える。使えない時間帯は、決まった時刻になるだけなので伝えない（合計時間だけ）。
    // 同じ制限は、本人がボタンを押すまで判定のたびに「新しい」と出るので、一度だけ伝える
    for ((graceKey, _) in d.newGraces) {
      if (tracker.limitKindOf(graceKey) == BlockKind.WINDOW) continue
      if (!reportedLimits.add(graceKey)) continue
      val ruleId = graceKey.substringBefore('|')
      val name = tracker.ruleName(ruleId) ?: "制限"
      val subject = tracker.graceSubjects[graceKey] ?: tracker.foregroundKey ?: ""
      val what = when {
        subject.startsWith("domain:") -> subject.removePrefix("domain:")
        subject.startsWith("android:") -> appLabel(subject.removePrefix("android:"))
        else -> subject
      }
      link.report("limit_reached", "「$name」の制限に達しました（$what）", key = graceKey)
    }

    val ruleName = when (val v = d.verdict) {
      is Verdict.Grace -> tracker.ruleName(v.ruleId)
      is Verdict.Block -> tracker.ruleName(v.ruleId)
      else -> null
    }
    // 新しく制限に達した（猶予をまだ始めていない）ときは、全画面で表示する。「+60秒」を押すまでは、何秒でも待つ
    val reached = d.newGraces.firstOrNull()?.first
    if (reached != null && d.verdict !is Verdict.Block) {
      val name = tracker.ruleName(reached.substringBefore('|')) ?: "制限"
      val daily = d.newGraces.any { tracker.limitKindOf(it.first) != BlockKind.WINDOW }
      Notices.cancelGraceCountdown(context)
      overlay?.showNotice(
        if (daily) "1日の制限に達しました" else "使えない時間帯になりました",
        if (daily) "「$name」の 1 日の上限に達しました。" else "「$name」の使えない時間帯です。",
      ) { acceptLimit() }
    } else {
      overlay?.apply(d.verdict, ruleName)
      // 猶予の間（60 秒）は、画面は占有せず、残り時間を通知で示す
      val v = d.verdict
      if (v is Verdict.Grace) {
        Notices.graceCountdown(context, "「${ruleName ?: "制限"}」。残り時間が 0 になると使えなくなります", maxOf(1_000L, v.until - now))
      } else {
        Notices.cancelGraceCountdown(context)
      }
    }
    d.nextWakeup?.let { main.postDelayed(wake, maxOf(500L, it - now + 50)) }
    // 制限の表示の出し入れで、画面の色も変わる
    grayscale.sync()
  }

  private val reportedLimits = HashSet<String>()

  /** 「+60秒」を押した。ここから 60 秒を数え始め、全画面を閉じて通知だけにする。 */
  private fun acceptLimit() {
    tracker.startPendingGraces(now())
    doEvaluate()
  }

  /** [latest]: the policy answers the latest heartbeat. */
  fun onPolicy(latest: Boolean) {
    // 遅れて届いた方針の server_time は古く、合わせると時計が戻る。起動してから合わせていなければ、使う
    tracker.policy?.serverTime?.takeIf { latest || anchorServer == 0L }?.let { server ->
      val skew = System.currentTimeMillis() - server
      anchorServer = server
      anchorElapsed = SystemClock.elapsedRealtime()
      val t = SystemClock.elapsedRealtime()
      if (kotlin.math.abs(skew) > 3 * MIN_MS && t - lastSkewReport > 30 * MIN_MS) {
        lastSkewReport = t
        val min = skew / MIN_MS
        link.report("clock_skew", "デバイスの時計がサーバーより ${if (min >= 0) "" else "-"}${kotlin.math.abs(min)} 分ずれています（制限はサーバーの時刻で数えています）")
      }
    }
    reevaluate()
  }

  fun appLabel(pkg: String): String = try {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
  } catch (_: Exception) {
    pkg
  }

  /** 本人が一時解除した。`reason` は友達への通知の本文になる。 */
  fun unlock(reason: String) {
    tracker.startUnlock(reason.trim(), now())
    link.unlockNow()
    reevaluate()
  }

  fun goHome() {
    guard?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
  }

}
