package dev.offsave.enforcer

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import app.tauri.annotation.Command
import app.tauri.annotation.InvokeArg
import app.tauri.annotation.TauriPlugin
import app.tauri.plugin.Invoke
import app.tauri.plugin.JSArray
import app.tauri.plugin.JSObject
import app.tauri.plugin.Plugin
import java.util.concurrent.Executors
import org.json.JSONObject

// 命令の引数。Tauri が JSON から組み立てる
@InvokeArg
class ConfigureArgs {
  lateinit var serverUrl: String
  lateinit var deviceId: String
  lateinit var token: String
  lateinit var userId: String
  var guardSettings: Boolean = true
}

@InvokeArg
class AndroidSettingArgs {
  lateinit var kind: String
}

@InvokeArg
class AppIconArgs {
  lateinit var pkg: String
}

@InvokeArg
class SwitchArgs {
  var on: Boolean = false
}

@InvokeArg
class GrayscaleAppArgs {
  lateinit var pkg: String
  var color: Boolean = false
}

/**
 * WebView（Svelte の画面）から、Android の強制の仕組みを操作するインターフェース。
 * 命令の名前と権限は build.rs と permissions/default.toml に対応する。
 */
@TauriPlugin
class EnforcerPlugin(private val activity: Activity) : Plugin(activity) {
  private val agent get() = Agent.get(activity)

  /** 重い命令（アプリ一覧・アイコン）は画面のスレッドではやらず、ここで 1 つずつやる（入力やスクロールを止めない）。 */
  private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "offsave-worker").apply { isDaemon = true } }

  init {
    Diag.init(activity)
    // 強制停止などで白黒が残っていれば、アプリを開いた時点で戻す
    activity.runOnUiThread { agent.grayscale.sync() }
  }

  @Command
  fun configure(invoke: Invoke) {
    val args = invoke.parseArgs(ConfigureArgs::class.java)
    val prefs = agent.prefs
    prefs.serverUrl = args.serverUrl.trim()
    prefs.rejected = false
    prefs.deviceId = args.deviceId
    prefs.token = args.token
    prefs.userId = args.userId
    prefs.guardSettings = args.guardSettings
    dev.threepino.diag.NativeLog.i("enforcer", "configured")
    // 登録し直した場合は、サーバーとのやり取りを始めから行う（最後の制限は、次の方針が届くまで続く）
    agent.link.registered()
    agent.start()
    // Accessibility を有効にするまでは、常駐サービスがプロセスを保持する
    agent.syncKeepAlive()
    invoke.resolve(statusObject())
  }

  /** 連携を解除する（友達に「終了」を送ってから、設定と記録を消す）。 */
  @Command
  fun clear(invoke: Invoke) {
    dev.threepino.diag.NativeLog.i("enforcer", "cleared")
    agent.pause.restoreNow("cleared")
    activity.runOnUiThread { agent.grayscale.setEnabled(false) }
    agent.stop(bye = true)
    agent.prefs.clear()
    agent.stateStore.clear()
    agent.syncKeepAlive()
    invoke.resolve(statusObject())
  }

  @Command
  fun status(invoke: Invoke) {
    // 権限を付け直した直後にも、画面の色を合わせる
    agent.grayscale.sync()
    invoke.resolve(statusObject())
  }

  /** Returns the app's persistent `filesDir` path for unified 3pino-works storage. */
  @Command
  fun filesDir(invoke: Invoke) {
    invoke.resolve(JSObject().put("path", activity.filesDir.absolutePath))
  }

  private fun statusObject(): JSObject {
    val a = agent
    val f = a.flags()
    val now = a.now()
    val o = JSObject()
    o.put("configured", a.prefs.configured)
    o.put("accessibility", f.accessibility)
    o.put("deviceAdmin", f.deviceAdmin)
    o.put("paused", f.paused)
    o.put("canWriteSecure", a.pause.canWriteSecure)
    o.put("usageAccess", a.pause.hasUsageAccess)
    o.put("pauseApps", a.tracker.policy?.pauseApps?.size ?: 0)
    o.put("packageName", activity.packageName)
    o.put("grayscale", a.grayscale.enabled)
    o.put("batteryUnrestricted", f.batteryUnrestricted)
    o.put(
      "notifications",
      android.os.Build.VERSION.SDK_INT < 33 ||
        activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
    )
    o.put("serviceRunning", AgentService.running)
    o.put("connected", a.link.connected)
    o.put("rejected", a.prefs.rejected)
    o.put("lastError", a.link.lastError ?: JSONObject.NULL)
    o.put("lastPolicyAt", a.link.lastPolicyAt)
    o.put("unlockUntil", a.tracker.unlockUntil(now))
    o.put("foreground", a.tracker.foregroundKey ?: JSONObject.NULL)
    o.put("ruleCount", a.tracker.policy?.rules?.size ?: 0)
    return o
  }

  private fun grayscaleObject(): JSObject {
    val g = agent.grayscale
    val apps = JSArray()
    g.colorApps.forEach { apps.put(it) }
    val o = JSObject()
    o.put("enabled", g.enabled)
    o.put("breakLeftMs", g.breakLeftMs())
    o.put("colorApps", apps)
    return o
  }

  /** 白黒表示の設定と状態。 */
  @Command
  fun grayscale(invoke: Invoke) {
    invoke.resolve(grayscaleObject())
  }

  @Command
  fun setGrayscale(invoke: Invoke) {
    val on = invoke.parseArgs(SwitchArgs::class.java).on
    activity.runOnUiThread {
      agent.grayscale.setEnabled(on)
      if (on) GrayscaleTile.requestAdd(activity)
      invoke.resolve(grayscaleObject())
    }
  }

  /** カラーで表示するアプリの切り替え。 */
  @Command
  fun setGrayscaleApp(invoke: Invoke) {
    val args = invoke.parseArgs(GrayscaleAppArgs::class.java)
    activity.runOnUiThread {
      agent.grayscale.setColor(args.pkg, args.color)
      invoke.resolve(grayscaleObject())
    }
  }

  /** 5 分間カラーの開始と終了。 */
  @Command
  fun setGrayscaleBreak(invoke: Invoke) {
    val on = invoke.parseArgs(SwitchArgs::class.java).on
    activity.runOnUiThread {
      agent.grayscale.setBreak(on)
      invoke.resolve(grayscaleObject())
    }
  }

  /** 通知の設定（種類ごとのチャンネルをここで変えられる）。 */
  @Command
  fun openNotificationSettings(invoke: Invoke) {
    Notices.ensureChannels(activity)
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
      .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
    activity.startActivity(intent)
    invoke.resolve()
  }

  /**
   * このアプリの Android の設定の、項目に直接飛ぶ（「アプリ情報」は経由しない）。
   * 設定画面の監視は止めない（ここの画面には無効化のボタンが無い）。開けたかを `opened` で返す。
   */
  @Command
  fun openAndroidSetting(invoke: Invoke) {
    val args = invoke.parseArgs(AndroidSettingArgs::class.java)
    invoke.resolve(JSObject().put("opened", AndroidSettings.open(activity, args.kind)))
  }

  /** 「アプリ情報」を開いたときに、「Android の設定」へ案内したか。読むと、もう一度返すことはない。 */
  @Command
  fun takeSettingsRequest(invoke: Invoke) {
    val requested = agent.settingsRequested
    agent.settingsRequested = false
    invoke.resolve(JSObject().put("requested", requested))
  }

  /** アプリのアイコン（小さな PNG を base64 にしたもの）。取れなければ png は空。選択の一覧の行を見せるときに、必要な分だけ呼ぶ。 */
  @Command
  fun appIcon(invoke: Invoke) {
    val args = invoke.parseArgs(AppIconArgs::class.java)
    worker.execute {
      val png = try { Icons.pngBase64(activity, args.pkg) } catch (e: Exception) { null }
      invoke.resolve(JSObject().put("png", png ?: ""))
    }
  }

  /** このデバイスの起動できるアプリ（ルールの対象を選ぶのに使う）。 */
  @Command
  fun installedApps(invoke: Invoke) {
    worker.execute {
      val pm = activity.packageManager
      val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
      val apps = JSArray()
      // offsave 自身も含める（非表示の設定やルールの対象に選べるように）
      // ホーム画面のアプリ（launcher3 など）も含める
      val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
      (pm.queryIntentActivities(launcher, 0) + pm.queryIntentActivities(home, 0))
        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        .distinctBy { it.first }
        .sortedBy { it.second.lowercase() }
        .forEach { (pkg, label) ->
          apps.put(JSObject().put("package", pkg).put("label", label))
        }
      invoke.resolve(JSObject().put("apps", apps))
    }
  }
}
