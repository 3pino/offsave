package dev.offsave.enforcer

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock

/**
 * 一時停止中のアラーム。プロセスが終わって常駐サービスも再開しないと、Accessibility を戻すものが無くなる。
 * 一時停止を見ている間は、少し先の時刻に予約し直し続け、届いたときに見ているものが無ければ、戻す。
 */
class PauseAlarm : BroadcastReceiver() {
  companion object {
    const val AFTER_MS = 60_000L

    fun set(context: Context) {
      val am = context.getSystemService(AlarmManager::class.java)
      val at = SystemClock.elapsedRealtime() + AFTER_MS
      val pi = pending(context)
      try {
        // 正確なアラームは、電池の最適化から除外していれば使える。使えなければ、遅れることがある
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
          am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        } else {
          am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        }
      } catch (e: Exception) {
        logDiagWarning("pause", "cannot set the alarm", e)
      }
    }

    fun cancel(context: Context) {
      context.getSystemService(AlarmManager::class.java).cancel(pending(context))
    }

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
      context,
      0,
      Intent(context, PauseAlarm::class.java),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }

  override fun onReceive(context: Context, intent: Intent) {
    Diag.init(context)
    if (Prefs(context).pausePackage == null) return
    val agent = Agent.get(context)
    if (agent.pause.watching) return
    dev.threepino.diag.NativeLog.w("pause", "nobody was watching the pause, so accessibility is restored")
    agent.pause.restoreNow("nobody watching")
    agent.start()
    agent.syncKeepAlive()
  }
}
