package dev.offsave.enforcer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.threepino.diag.CrashHandler
import dev.threepino.diag.DeviceState
import dev.threepino.diag.DiagSections
import dev.threepino.diag.NativeLog
import java.io.File

/** Returns the root exception class name without its message, so user data cannot leak into logs. */
internal fun exceptionType(error: Throwable): String {
  val root = error.cause ?: error
  return root.javaClass.simpleName.ifEmpty { error.javaClass.simpleName }.ifEmpty { "Exception" }
}

/** Logs a warning to NativeLog with only the exception class name (never its message or stack). */
internal fun logDiagWarning(scope: String, message: String, error: Throwable) {
  NativeLog.w(scope, "$message: ${exceptionType(error)}")
}

/** Logs an error to NativeLog with only the exception class name (never its message or stack). */
internal fun logDiagError(scope: String, message: String, error: Throwable) {
  NativeLog.e(scope, "$message: ${exceptionType(error)}")
}

/**
 * Shared initialization and native diagnostic section registration for Offsave.
 * Safe to invoke from the Tauri plugin and from background services/receivers.
 */
object Diag {
  private const val APP_ID = "offsave"

  @Volatile private var initialized = false

  fun init(context: Context) {
    if (initialized) return
    val appCtx = context.applicationContext ?: context
    runCatching {
      initWith(
        initNativeLog = { NativeLog.init(appCtx, APP_ID) },
        filesDir = appCtx.filesDir,
        appVersion = DeviceState.appVersion(appCtx),
      )
    }
  }

  internal fun initWith(
    initNativeLog: () -> Unit,
    filesDir: File,
    appVersion: String,
    sectionProvider: (Context) -> String? = ::describeState,
  ): Boolean {
    if (initialized) return false
    synchronized(this) {
      if (initialized) return false
      runCatching {
        initNativeLog()
        CrashHandler.install(filesDir, APP_ID, appVersion)
        DiagSections.register(APP_ID, sectionProvider)
      }
      initialized = true
      return true
    }
  }

  internal fun resetForTest() {
    synchronized(this) {
      initialized = false
    }
  }

  internal fun formatState(
    configured: Boolean,
    serviceRunning: Boolean,
    accessibility: Boolean,
    deviceAdmin: Boolean,
    batteryUnrestricted: Boolean,
    notifications: Boolean,
    canWriteSecure: Boolean,
    usageAccess: Boolean,
    paused: Boolean,
    pauseAppsCount: Int,
    connected: Boolean,
    rejected: Boolean,
    ruleCount: Int,
    policyAgeSec: Long,
    lastError: String?,
  ): String {
    val lines = mutableListOf(
      "configured=$configured",
      "service_running=$serviceRunning",
      "accessibility=$accessibility",
      "device_admin=$deviceAdmin",
      "battery_unrestricted=$batteryUnrestricted",
      "notifications=$notifications",
      "can_write_secure=$canWriteSecure",
      "usage_access=$usageAccess",
      "paused=$paused",
      "pause_apps_count=$pauseAppsCount",
      "connected=$connected",
      "rejected=$rejected",
      "rule_count=$ruleCount",
    )
    if (policyAgeSec >= 0L) lines.add("last_policy_age_s=$policyAgeSec")
    lastError?.takeIf { it.isNotBlank() }?.let { lines.add("last_error=$it") }
    return lines.joinToString("\n")
  }

  private fun describeState(context: Context): String {
    val agent = Agent.get(context)
    val f = agent.flags()
    val notifications = Build.VERSION.SDK_INT < 33 ||
      context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val lastPolicyAt = agent.link.lastPolicyAt
    val policyAgeSec = if (lastPolicyAt > 0L) (System.currentTimeMillis() - lastPolicyAt) / 1000L else -1L
    return formatState(
      configured = agent.prefs.configured,
      serviceRunning = AgentService.running,
      accessibility = f.accessibility,
      deviceAdmin = f.deviceAdmin,
      batteryUnrestricted = f.batteryUnrestricted,
      notifications = notifications,
      canWriteSecure = agent.pause.canWriteSecure,
      usageAccess = agent.pause.hasUsageAccess,
      paused = f.paused,
      pauseAppsCount = agent.tracker.policy?.pauseApps?.size ?: 0,
      connected = agent.link.connected,
      rejected = agent.prefs.rejected,
      ruleCount = agent.tracker.policy?.rules?.size ?: 0,
      policyAgeSec = policyAgeSec,
      lastError = agent.link.lastError,
    )
  }
}
