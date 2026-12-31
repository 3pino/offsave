package dev.offsave.enforcer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 起動後とアプリの更新後に、監視を開始し直す。常駐サービスは、Accessibility が接続するまで動く（接続済みならすぐ停止する。
 * Android 12 以降は、開始から 10 秒以内に停止すれば通知は出ない）。
 */
class BootReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
    Diag.init(context)
    val configured = Prefs(context).configured
    dev.threepino.diag.NativeLog.i("boot", "received action=${intent.action} configured=$configured")
    // 更新・再起動の直後は、ユーザー補助がつながるまで、白黒を利用者の色に戻しておく（つながっていれば、いまの色に合わせる）
    Agent.get(context).grayscale.sync()
    if (configured) {
      try {
        AgentService.start(context)
      } catch (e: Exception) {
        logDiagError("boot", "failed to start AgentService", e)
        throw e
      }
    }
  }
}
