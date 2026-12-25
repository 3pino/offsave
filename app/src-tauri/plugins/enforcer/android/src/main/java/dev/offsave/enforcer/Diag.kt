package dev.offsave.enforcer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.threepino.diag.CrashHandler
import dev.threepino.diag.DeviceState
import dev.threepino.diag.DiagSections
import dev.threepino.diag.NativeLog

/**
 * Shared initialization and native diagnostic section registration for Offsave.
 * Safe to invoke from the Tauri plugin and from background services/receivers.
 */
object Diag {
  private const val APP_ID = "offsave"

  @Volatile private var initialized = false

  fun init(context: Context) {
    if (initialized) return
    synchronized(this) {
      if (initialized) return
      val appCtx = context.applicationContext ?: context
      runCatching {
        NativeLog.init(appCtx, APP_ID)
        CrashHandler.install(appCtx.filesDir, APP_ID, DeviceState.appVersion(appCtx))
        DiagSections.register("offsave") { ctx -> describeState(ctx) }
      }
      initialized = true
    }
  }

  private fun describeState(context: Context): String {
    val agent = Agent.get(context)
    val f = agent.flags()
    val notifications = Build.VERSION.SDK_INT < 33 ||
      context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val lastPolicyAt = agent.link.lastPolicyAt
    val policyAgeSec = if (lastPolicyAt > 0L) (System.currentTimeMillis() - lastPolicyAt) / 1000L else -1L
    val lines = mutableListOf(
      "configured=${agent.prefs.configured}",
      "service_running=${AgentService.running}",
      "accessibility=${f.accessibility}",
      "device_admin=${f.deviceAdmin}",
      "battery_unrestricted=${f.batteryUnrestricted}",
      "notifications=$notifications",
      "can_write_secure=${agent.pause.canWriteSecure}",
      "usage_access=${agent.pause.hasUsageAccess}",
      "paused=${f.paused}",
      "pause_apps_count=${agent.tracker.policy?.pauseApps?.size ?: 0}",
      "connected=${agent.link.connected}",
      "rule_count=${agent.tracker.policy?.rules?.size ?: 0}",
    )
    if (policyAgeSec >= 0L) lines.add("last_policy_age_s=$policyAgeSec")
    agent.link.lastError?.takeIf { it.isNotBlank() }?.let { lines.add("last_error=$it") }
    return lines.joinToString("\n")
  }
}
