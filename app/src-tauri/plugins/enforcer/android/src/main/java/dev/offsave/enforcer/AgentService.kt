package dev.offsave.enforcer

import android.app.ActivityManager
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat

/**
 * Accessibility が接続していない間（一時停止中と無効の間など）、プロセスを保持するフォアグラウンドサービス。
 * 接続している間は、システムがプロセスを保持するので動かさず、通知も出ない（[KeepAlive]）。
 *
 * 停止は、サービス自身が前景になったあとにのみ行う。前景になる前に停止すると、Android がアプリを終了する。
 */
class AgentService : Service() {
  companion object {
    private val gate = ForegroundGate()
    private var instance: AgentService? = null
    private var startFailed = false

    val running: Boolean get() = gate.running

    /** 開始する（起動・更新の直後）。要らなければ、前景になった直後に停止する。 */
    fun start(context: Context) {
      ContextCompat.startForegroundService(context, Intent(context, AgentService::class.java))
    }

    /** 要るかどうかに合わせて、開始・停止・通知の更新をする。何度呼んでもよい。メインのスレッドで呼ぶ。 */
    fun sync(context: Context) {
      val current = instance
      if (current != null) {
        current.update()
      } else if (Agent.get(context).keepReason() != null) {
        tryStart(context)
      }
    }

    /** 前景になってから [ready] を呼ぶ。できなければ false。メインのスレッドで呼ぶ。 */
    fun whenRunning(context: Context, ready: (Boolean) -> Unit) = gate.whenRunning({ tryStart(context) }, ready)

    /** Android の設定で、電池の使用が「制限」になっている。 */
    fun restricted(context: Context): Boolean =
      Build.VERSION.SDK_INT >= 28 && context.getSystemService(ActivityManager::class.java).isBackgroundRestricted

    /**
     * 常駐サービスが前景で、プロセスを保持している。制限の間の `startForeground` は例外なしで無視されるので、
     * システムが持つサービスの状態で確認する。
     */
    fun holds(context: Context): Boolean {
      if (restricted(context)) return false
      // 非推奨だが、自分のアプリのサービスは返る
      @Suppress("DEPRECATION")
      val services = context.getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
      return services.any { it.service.className == AgentService::class.java.name && it.foreground }
    }

    /** Android 12 以降は、Accessibility が接続していないと、電池の最適化から除外していないアプリはバックグラウンドから開始できない。 */
    private fun tryStart(context: Context): Boolean = try {
      start(context)
      startFailed = false
      true
    } catch (e: Exception) {
      // 定期的にも呼ぶので、記録は失敗し始めたときのみ
      if (!startFailed) logDiagWarning("agent-service", "cannot start", e)
      startFailed = true
      false
    }
  }

  private var lastStartId = 0
  private var shown: KeepReason? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    Diag.init(this)
    lastStartId = startId
    val agent = Agent.get(this)
    // 一時停止の開始を待っている間は、まだ paused ではない
    val reason = agent.keepReason() ?: KeepReason.PAUSED.takeIf { gate.hasWaiting }
    try {
      val notification = Notices.serviceNotification(this, reason)
      if (Build.VERSION.SDK_INT >= 34) {
        startForeground(Notices.SERVICE_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
      } else {
        startForeground(Notices.SERVICE_ID, notification)
      }
    } catch (e: Exception) {
      logDiagError("agent-service", "cannot run in the foreground", e)
      gate.failed()
      // 常駐できないまま一時停止が残ると監視が戻らなくなるので、すぐ戻す
      if (agent.prefs.configured) {
        agent.start()
        agent.pause.restoreNow("no foreground service")
      }
      stopSelf()
      return START_NOT_STICKY
    }
    shown = reason
    if (instance !== this) {
      instance = this
      dev.threepino.diag.NativeLog.i("agent-service", "started")
    }
    if (!agent.prefs.configured) {
      dev.threepino.diag.NativeLog.i("agent-service", "stopped: not configured")
      gate.failed()
      finish()
      return START_NOT_STICKY
    }
    // 制限の間は、例外なしで前景にならない。そのまま一時停止が残ると監視が戻らなくなるので、すぐ戻す
    val held = holds(this)
    if (!held) {
      dev.threepino.diag.NativeLog.w("agent-service", "not in the foreground")
      gate.stopped()
      gate.failed()
      agent.pause.restoreNow("not in the foreground")
    }
    agent.start()
    // 一時停止の開始を待っていれば、ここで Accessibility を外す
    if (held) gate.started()
    update()
    return START_STICKY
  }

  /** 要らなくなっていれば停止し、要るままなら通知の文を合わせる。 */
  private fun update() {
    val reason = Agent.get(this).keepReason()
    if (reason == null) {
      finish()
    } else if (reason != shown && gate.running) {
      // 前景でないときに通知を出すと、サービスが終わっても残る
      shown = reason
      getSystemService(NotificationManager::class.java)
        .notify(Notices.SERVICE_ID, Notices.serviceNotification(this, reason))
    }
  }

  /** 停止する。開始の要求が後ろに残っていれば停止せず、その [onStartCommand] で決める。 */
  private fun finish() {
    if (!stopSelfResult(lastStartId)) return
    instance = null
    gate.stopped()
  }

  override fun onDestroy() {
    if (instance === this) {
      instance = null
      gate.stopped()
    }
    dev.threepino.diag.NativeLog.i("agent-service", "stopped")
    super.onDestroy()
  }
}
