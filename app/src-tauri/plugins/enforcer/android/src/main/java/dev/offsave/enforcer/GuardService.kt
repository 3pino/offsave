package dev.offsave.enforcer

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 前面のアプリを見張る Accessibility Service。
 *
 * - 窓が切り替わるたびに前面のアプリを記録する（ポーリングしない。電池のため）。
 * - 設定画面で offsave の「アプリ情報」（無効化・アンインストール・強制停止のボタンがある画面）を開いたら、
 *   友達には通知せず、アプリ内の「Android の設定」に案内する。
 * - 制限の表示（オーバーレイ）は、この Service の窓として出す。
 */
class GuardService : AccessibilityService() {
  private val main = Handler(Looper.getMainLooper())
  private var watchedBrowser: String? = null

  /** ブラウザが前面にある間だけ、数秒おきに URL バーのホスト名を読む（イベントの買い込みを避けて電池を節約）。 */
  private val pollBrowser = object : Runnable {
    override fun run() {
      val pkg = watchedBrowser ?: return
      readUrlBar(pkg)
      main.postDelayed(this, BROWSER_POLL_MS)
    }
  }

  /** 読むブラウザを変える。前面がブラウザでないときは null。 */
  fun watchBrowser(pkg: String?) {
    if (pkg == watchedBrowser) return
    watchedBrowser = pkg
    main.removeCallbacks(pollBrowser)
    if (pkg != null) pollBrowser.run()
  }

  private fun readUrlBar(pkg: String) {
    val root = rootInActiveWindow ?: return
    // 自分のオーバーレイやキーボードがアクティブなときは読まない（直前のサイトをそのままにする）
    if (root.packageName?.toString() != pkg) return
    // 全画面動画などでバーが無い間は、直前のサイトを続ける
    val node = findUrlBar(root, pkg) ?: return
    if (node.isFocused) return // 入力中の文字は読まない
    Agent.get(this).onDomain(Browsers.hostOfBar(node.text?.toString(), node.contentDescription?.toString()), findPageTitle(root))
  }

  /**
   * 見ているページの題名。ブラウザのページ本体（`android.webkit.WebView`）のノードの文字が、題名になっている。
   * ツールバーなどの外側だけを、数を限ってたどる（ページの中身には入らない）。見つからなければ null。
   */
  private fun findPageTitle(root: AccessibilityNodeInfo): String? {
    var budget = PAGE_SEARCH_NODES
    fun walk(n: AccessibilityNodeInfo): String? {
      if (budget-- <= 0) return null
      if (n.className?.toString() == WEB_VIEW) return n.text?.toString()
      for (i in 0 until n.childCount) {
        val child = n.getChild(i) ?: continue
        walk(child)?.let { return it }
        if (budget <= 0) return null
      }
      return null
    }
    return walk(root)
  }

  /** URL バーのノード。View の ID で探し、無ければ Compose のツールバーの中をたどる。 */
  private fun findUrlBar(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
    Browsers.urlBarIds(pkg).firstNotNullOfOrNull { root.findAccessibilityNodeInfosByViewId(it).firstOrNull() }?.let { return it }
    val bar = Browsers.composeBar(pkg) ?: return null
    val container = root.findAccessibilityNodeInfosByViewId(bar.containerId).firstOrNull() ?: return null
    // Compose のノードは ID では見つからない。ツールバーの中だけを、数を限ってたどる（ページの中身には入らない）
    var budget = COMPOSE_SEARCH_NODES
    fun walk(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
      if (budget-- <= 0) return null
      if (n.viewIdResourceName == bar.tag) return n
      for (i in 0 until n.childCount) walk(n.getChild(i) ?: continue)?.let { return it }
      return null
    }
    return walk(container)
  }

  override fun onServiceConnected() {
    Diag.init(this)
    dev.threepino.diag.NativeLog.i("guard-service", "connected")
    val agent = Agent.get(this)
    agent.attachGuard(this)
    // 設定の済んだデバイスなら、通信も開始する（接続している間は、常駐サービスは要らない）
    if (agent.prefs.configured) agent.start()
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent) {
    if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
    val pkg = event.packageName?.toString() ?: return
    val agent = Agent.get(this)

    if (pkg in SETTINGS_PACKAGES) checkAppInfo(agent)

    if (agent.countsAsForeground(pkg)) agent.onForeground(pkg)
  }

  override fun onInterrupt() {}

  override fun onUnbind(intent: Intent?): Boolean {
    dev.threepino.diag.NativeLog.i("guard-service", "unbound")
    main.removeCallbacks(pollBrowser)
    Agent.get(this).detachGuard(this)
    return super.onUnbind(intent)
  }

  override fun onDestroy() {
    dev.threepino.diag.NativeLog.i("guard-service", "destroyed")
    Agent.get(this).detachGuard(this)
    super.onDestroy()
  }

  // ---- 設定画面の監視 ----

  private fun checkAppInfo(agent: Agent) {
    if (!agent.prefs.guardSettings) return
    val now = System.currentTimeMillis()
    if (now < agent.prefs.setupUntil) return // 権限の設定の案内の最中
    val root = rootInActiveWindow ?: return
    val texts = ArrayList<String>()
    collectTexts(root, texts, 400)
    if (!looksLikeOurAppInfo(texts, agent.appLabel(packageName))) return
    agent.redirectToAndroidSettings()
  }

  private fun collectTexts(node: AccessibilityNodeInfo, out: MutableList<String>, limit: Int) {
    if (out.size >= limit) return
    node.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
    node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
    for (i in 0 until node.childCount) {
      val child = node.getChild(i) ?: continue
      collectTexts(child, out, limit)
    }
  }

  companion object {
    private const val BROWSER_POLL_MS = 2_000L
    /** Compose のツールバーの中で、ノードをたどる数の上限（実際は 30 程度） */
    private const val COMPOSE_SEARCH_NODES = 200
    /** ページ本体のノードを探すときに、たどるノード数の上限 */
    private const val PAGE_SEARCH_NODES = 300
    private const val WEB_VIEW = "android.webkit.WebView"

    private val SETTINGS_PACKAGES = setOf(
      "com.android.settings",
      "com.google.android.packageinstaller",
      "com.android.packageinstaller",
      "com.samsung.android.settings",
    )

    /**
     * アプリ情報のボタンの文言。「一致」で見る（含むで見ると、通知チャンネル名「監視の一時停止・再開」など、
     * このアプリの他の設定画面を間違えて拾う）。
     */
    private val DANGEROUS = setOf(
      "アンインストール", "アプリをアンインストール", "uninstall",
      "強制停止", "アプリを強制停止", "force stop",
      "無効にする", "アプリを無効にする", "無効化", "disable", "deactivate",
      "停止",
    )

    /** アプリ名（offsave）を含み、無効化・アンインストール・強制停止のボタンもある「アプリ情報」か。 */
    fun looksLikeOurAppInfo(texts: List<String>, appLabel: String): Boolean {
      val lower = texts.map { it.trim().lowercase() }
      val name = appLabel.lowercase()
      val mentionsUs = lower.any { it.contains("offsave") || it.contains(name) }
      return mentionsUs && lower.any { it in DANGEROUS }
    }
  }
}
