package dev.offsave.enforcer

import dev.threepino.diag.CrashHandler
import dev.threepino.diag.NativeLog
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiagTest {
  @get:Rule
  val folder = TemporaryFolder()

  private val filesDir: File get() = folder.root
  private val logsDir: File get() = File(filesDir, "3pino-works/offsave/logs")

  @Test
  fun policyAndConnectFailuresDoNotLeakExceptionMessage() {
    NativeLog.initDir(logsDir)
    NativeLog.clear()
    val secretRule = "RULE_SECRET_NAME_DO_NOT_LOG"
    val secretToken = "TOKEN_SECRET_VALUE_DO_NOT_LOG"

    val policyErr = recordPolicyFailure(JSONException("invalid value for rule=$secretRule"))
    val connectErr = recordConnectFailure(IllegalArgumentException("Unexpected char in header x-device-token=$secretToken"))

    val log = NativeLog.read()
    assertTrue(log.contains("failed to apply policy: JSONException"))
    assertTrue(log.contains("connect failed: IllegalArgumentException"))
    assertFalse(log.contains(secretRule))
    assertFalse(log.contains(secretToken))
    assertFalse(policyErr.contains(secretRule))
    assertFalse(connectErr.contains(secretToken))
    assertEquals("方針を読めません: JSONException", policyErr)
    assertEquals("IllegalArgumentException", connectErr)
  }

  @Test
  fun logHelpersOmitExceptionMessageBody() {
    NativeLog.initDir(logsDir)
    NativeLog.clear()
    val secret = "SECRET_BODY_SHOULD_NOT_APPEAR"
    logDiagWarning("pause", "cannot write secure setting", SecurityException(secret))
    logDiagError("boot", "failed to start AgentService", IllegalStateException(secret))

    val log = NativeLog.read()
    assertTrue(log.contains("cannot write secure setting: SecurityException"))
    assertTrue(log.contains("failed to start AgentService: IllegalStateException"))
    assertFalse(log.contains(secret))
  }

  @Test
  fun disconnectLogGatePreventsRepeatedLogsWhileOffline() {
    val gate = DisconnectLogGate()
    assertTrue(gate.shouldLog(wasConnected = true, reasonKind = "UnknownHostException"))
    repeat(100) {
      assertFalse(gate.shouldLog(wasConnected = false, reasonKind = "UnknownHostException"))
    }
    assertTrue(gate.shouldLog(wasConnected = false, reasonKind = "SocketTimeoutException"))
    assertFalse(gate.shouldLog(wasConnected = false, reasonKind = "SocketTimeoutException"))

    gate.onConnected()
    assertTrue(gate.shouldLog(wasConnected = true, reasonKind = "SocketTimeoutException"))
  }

  @Test
  fun formatStateIncludesConnectionVia() {
    val state = Diag.formatState(
      configured = true,
      serviceRunning = true,
      accessibility = true,
      deviceAdmin = true,
      batteryUnrestricted = true,
      notifications = true,
      canWriteSecure = false,
      usageAccess = false,
      paused = false,
      pauseAppsCount = 2,
      connected = true,
      via = "pinohub",
      ruleCount = 4,
      policyAgeSec = 12L,
      lastError = null,
    )
    assertTrue(state.contains("via=pinohub"))
  }

  @Test
  fun initWithRunsOnceForServiceOnlyStartup() {
    Diag.resetForTest()
    var initCalls = 0
    val first = Diag.initWith(
      initNativeLog = {
        initCalls++
        NativeLog.initDir(logsDir)
      },
      filesDir = filesDir,
      appVersion = "0.3.20-test",
    )
    val second = Diag.initWith(
      initNativeLog = { initCalls++ },
      filesDir = filesDir,
      appVersion = "0.3.20-test",
    )
    assertTrue(first)
    assertFalse(second)
    assertEquals(1, initCalls)
    assertEquals(CrashHandler.logsDirFor(filesDir, "offsave"), NativeLog.dir())
  }
}
