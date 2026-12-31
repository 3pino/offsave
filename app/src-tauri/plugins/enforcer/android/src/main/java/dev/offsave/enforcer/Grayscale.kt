package dev.offsave.enforcer

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import dev.threepino.diag.NativeLog

/**
 * OS の色補正（`Settings.Secure`）。書くには `WRITE_SECURE_SETTINGS` が要る。
 * 記録も同じ設定に置くので、Offsave のデータを消されても、戻し方が分かる。
 */
private class SecureColorSettings(private val cr: ContentResolver) : ColorSettings {
  private companion object {
    const val ENABLED = "accessibility_display_daltonizer_enabled"
    const val MODE = "accessibility_display_daltonizer"
    const val RECORD = "offsave_color_correction"
  }

  override fun read() = Correction(
    Settings.Secure.getInt(cr, ENABLED, 0) != 0,
    Settings.Secure.getString(cr, MODE)?.toIntOrNull(),
  )

  override fun write(value: Correction) {
    // 掛けるときは種類を先に、外すときはオン・オフを先に書く（途中で別の色にならないように）
    if (value.enabled) {
      put(MODE, value.mode?.toString())
      put(ENABLED, "1")
    } else {
      put(ENABLED, "0")
      put(MODE, value.mode?.toString())
    }
  }

  override fun readRecord() = CorrectionRecord.decode(Settings.Secure.getString(cr, RECORD))

  override fun writeRecord(record: CorrectionRecord?) = put(RECORD, record?.encode())

  private fun put(name: String, value: String?) {
    Settings.Secure.putString(cr, name, value)
  }
}

/**
 * 白黒表示。前面のアプリに合わせて、OS の色補正を「白黒」にし、選んだアプリでは利用者の色に戻す。
 *
 * 白黒のまま残さないために、前面が分からなくなる所（ユーザー補助の切断・更新や再起動の直後・電源を切るとき・
 * クラッシュ）では、利用者の色に戻す。プロセスが終了して戻るものが無いときは、アラーム（[GrayscaleAlarm]）で戻す。
 * 書く値の決め方は [GrayscalePlan]。
 */
class Grayscale(private val agent: Agent) {
  companion object {
    const val BREAK_MS = 5 * 60_000L

    /** アンインストール・インストールの確認を閉じてから、白黒に戻すまでの時間。Offsave の削除なら、この間に終了する。 */
    private const val AFTER_INSTALLER_MS = 5_000L

    /** 前面と見なさないもの（通知パネル・権限の確認・共有先の選択）。直前の色のままにする。 */
    private val IGNORED = setOf(
      "com.android.systemui",
      "android",
      "com.google.android.permissioncontroller",
      "com.android.permissioncontroller",
      "com.google.android.intentresolver",
      "com.android.intentresolver",
    )

    private val INSTALLERS = setOf(
      "com.google.android.packageinstaller",
      "com.android.packageinstaller",
      "com.samsung.android.packageinstaller",
      "com.miui.packageinstaller",
    )
  }

  private val context: Context = agent.context
  private val main = Handler(Looper.getMainLooper())
  private val prefs = context.getSharedPreferences("offsave_grayscale", Context.MODE_PRIVATE)
  private val colors = SecureColorSettings(context.contentResolver)

  private var front: String? = null
  private var afterInstallerUntil = 0L
  private var shuttingDown = false
  private var alarmArmed = false
  private var failing = false

  private val recheck = Runnable { sync() }
  private val breakEnd = Runnable { sync() }

  private val installers: Set<String> by lazy {
    val uninstall = Intent(Intent.ACTION_DELETE, Uri.fromParts("package", context.packageName, null))
    INSTALLERS + context.packageManager
      .queryIntentActivities(uninstall, PackageManager.MATCH_SYSTEM_ONLY)
      .map { it.activityInfo.packageName }
  }

  init {
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
      runCatching { apply(GrayscalePlan.Target.RESTORE) }
      previous?.uncaughtException(thread, error)
    }
    scheduleBreakEnd()
  }

  val enabled: Boolean get() = prefs.getBoolean("enabled", false)

  /** カラーで表示するアプリのパッケージ名。 */
  val colorApps: Set<String> get() = prefs.getStringSet("color_apps", null).orEmpty().toSet()

  /** 5 分間カラーの残り（していなければ 0）。再起動すると終わる。 */
  fun breakLeftMs(): Long {
    if (prefs.getInt("break_boot", -1) != bootCount()) return 0
    return (prefs.getLong("break_start", 0) + BREAK_MS - SystemClock.elapsedRealtime()).coerceIn(0, BREAK_MS)
  }

  fun setEnabled(on: Boolean) {
    prefs.edit().putBoolean("enabled", on).remove("break_boot").apply()
    NativeLog.i("grayscale", if (on) "enabled" else "disabled")
    scheduleBreakEnd()
    readFront()
    sync()
  }

  fun setColor(pkg: String, color: Boolean) {
    prefs.edit().putStringSet("color_apps", if (color) colorApps + pkg else colorApps - pkg).apply()
    sync()
  }

  fun setBreak(on: Boolean) {
    val edit = prefs.edit()
    if (on) {
      edit.putInt("break_boot", bootCount()).putLong("break_start", SystemClock.elapsedRealtime())
    } else {
      edit.remove("break_boot")
    }
    edit.apply()
    scheduleBreakEnd()
    sync()
  }

  /** 前面のアプリが変わった。画面オフは null。 */
  fun onFront(pkg: String?) {
    if (pkg != null && (pkg in IGNORED || pkg in agent.imes())) return
    if (pkg != null && pkg !in installers && front in installers) {
      afterInstallerUntil = SystemClock.elapsedRealtime() + AFTER_INSTALLER_MS
      main.removeCallbacks(recheck)
      main.postDelayed(recheck, AFTER_INSTALLER_MS)
    }
    front = pkg
    sync()
  }

  /** 電源を切る・再起動する。白黒のまま起動しないように戻す。 */
  fun shutdown() {
    shuttingDown = true
    sync()
  }

  /** 接続の直後や、オンにしたときは、窓の変化が無くても、いまの前面を読む。 */
  fun readFront() {
    val pkg = agent.guard?.rootInActiveWindow?.packageName?.toString() ?: return
    if (agent.countsAsForeground(pkg)) onFront(pkg)
  }

  fun onAlarm() {
    alarmArmed = false
    sync()
  }

  /** 色を、いまの状態に合わせる。何度呼んでもよい。 */
  fun sync() {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      main.post { sync() }
      return
    }
    apply(if (enabled) GrayscalePlan.target(state()) else GrayscalePlan.Target.OFF)
  }

  private fun state(): GrayscalePlan.State {
    val power = context.getSystemService(PowerManager::class.java)
    val keyguard = context.getSystemService(KeyguardManager::class.java)
    return GrayscalePlan.State(
      tracking = agent.guard != null || agent.pause.followingFront,
      shuttingDown = shuttingDown,
      allColor = breakLeftMs() > 0 || SystemClock.elapsedRealtime() < afterInstallerUntil,
      blocked = agent.blocking,
      screenOn = power.isInteractive,
      locked = keyguard.isKeyguardLocked,
      front = front,
      installers = installers,
      colorApps = colorApps,
    )
  }

  @Synchronized
  private fun apply(target: GrayscalePlan.Target) {
    try {
      GrayscalePlan.apply(colors, target)
    } catch (e: Exception) {
      // 権限が無いと書けない（「このデバイスの監視」で直せる）。何度も呼ぶので、記録は失敗し始めたときのみ
      if (!failing) logDiagWarning("grayscale", "cannot write the color correction", e)
      failing = true
      return
    }
    failing = false
    when (target) {
      GrayscalePlan.Target.GRAY -> if (!alarmArmed) alarmArmed = GrayscaleAlarm.set(context)
      GrayscalePlan.Target.KEEP -> Unit
      else -> if (alarmArmed) {
        GrayscaleAlarm.cancel(context)
        alarmArmed = false
      }
    }
  }

  private fun scheduleBreakEnd() {
    main.removeCallbacks(breakEnd)
    val left = breakLeftMs()
    if (left > 0) main.postDelayed(breakEnd, left + 50)
  }

  private fun bootCount(): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
}

/**
 * 白黒にしている間のアラーム。タスクマネージャーでの停止などでプロセスが終了すると、ユーザー補助がつながり直さず、
 * 色を戻すものが無くなる。届いたときに前面が分からなければ、利用者の色に戻る。デバイスは起こさない。
 */
class GrayscaleAlarm : BroadcastReceiver() {
  companion object {
    private const val AFTER_MS = 60_000L

    fun set(context: Context): Boolean = try {
      val am = context.getSystemService(AlarmManager::class.java)
      val at = SystemClock.elapsedRealtime() + AFTER_MS
      if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
        am.setExact(AlarmManager.ELAPSED_REALTIME, at, pending(context))
      } else {
        am.set(AlarmManager.ELAPSED_REALTIME, at, pending(context))
      }
      true
    } catch (e: Exception) {
      logDiagWarning("grayscale", "cannot set the alarm", e)
      false
    }

    fun cancel(context: Context) {
      context.getSystemService(AlarmManager::class.java).cancel(pending(context))
    }

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
      context,
      0,
      Intent(context, GrayscaleAlarm::class.java),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }

  override fun onReceive(context: Context, intent: Intent) {
    Diag.init(context)
    Agent.get(context).grayscale.onAlarm()
  }
}
