package dev.offsave.enforcer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepAliveTest {
  @Test
  fun theServiceIsNotNeededWhileAccessibilityIsConnected() {
    assertNull(KeepAlive.reason(configured = true, connected = true, enabled = true, paused = false))
    assertNull(KeepAlive.reason(configured = false, connected = false, enabled = false, paused = false))
  }

  @Test
  fun theServiceIsNeededWhilePausedOrNotConnected() {
    // 一時停止は、Accessibility の接続がまだ残っている間も要る
    assertEquals(KeepReason.PAUSED, KeepAlive.reason(true, connected = true, enabled = false, paused = true))
    assertEquals(KeepReason.PAUSED, KeepAlive.reason(true, connected = false, enabled = false, paused = true))
    assertEquals(KeepReason.DISABLED, KeepAlive.reason(true, connected = false, enabled = false, paused = false))
    assertEquals(KeepReason.NOT_CONNECTED, KeepAlive.reason(true, connected = false, enabled = true, paused = false))
  }

  /** 常駐サービスと一時停止の始め方を、実物と同じ組み合わせで動かす。 */
  private class Rig {
    val events = ArrayList<String>()
    val gate = ForegroundGate()
    val timers = ArrayList<() -> Unit>()
    var canStart = true
    var front = "pay.app"
    var canRemove = true
    var restricted = false
    var held = true
    var removedFor: String? = null

    val starter = PauseBegin(
      restricted = { restricted },
      whenRunning = { ready ->
        gate.whenRunning({
          events.add("start service")
          canStart
        }, ready)
      },
      held = { held },
      later = { _, run -> timers.add(run) },
      stillFront = { it == front },
      remove = {
        events.add("remove accessibility")
        removedFor = it
        canRemove
      },
      release = { events.add("release") },
      warn = { events.add("warn") },
    )

    val removed: Boolean get() = "remove accessibility" in events
  }

  @Test
  fun accessibilityIsRemovedOnlyAfterTheServiceIsInTheForeground() {
    val p = Rig()
    p.starter.begin("pay.app")
    assertEquals(listOf("start service"), p.events)
    p.gate.started()
    assertEquals(listOf("start service", "remove accessibility"), p.events)
    // 時間切れの確認は、始めたあとには何もしない
    p.timers.forEach { it() }
    assertEquals(listOf("start service", "remove accessibility"), p.events)
  }

  @Test
  fun aServiceThatIsAlreadyRunningIsNotStartedAgain() {
    val p = Rig()
    p.gate.started()
    p.starter.begin("pay.app")
    assertEquals(listOf("remove accessibility"), p.events)
  }

  @Test
  fun accessibilityStaysWhenTheServiceCannotBeStarted() {
    val p = Rig()
    p.canStart = false
    p.starter.begin("pay.app")
    assertFalse(p.removed)
    // 後から常駐サービスが動いても、外さない
    p.gate.started()
    assertFalse(p.removed)
    assertFalse(p.gate.hasWaiting)
  }

  @Test
  fun accessibilityStaysWhenTheServiceCannotRunInTheForeground() {
    val p = Rig()
    p.starter.begin("pay.app")
    p.gate.failed()
    assertFalse(p.removed)
    // 次に前面に来たときは、もう一度試す
    p.starter.begin("pay.app")
    p.gate.started()
    assertTrue(p.removed)
  }

  @Test
  fun accessibilityStaysWhenTheServiceDoesNotAnswerInTime() {
    val p = Rig()
    p.starter.begin("pay.app")
    p.timers.forEach { it() }
    p.gate.started()
    assertFalse(p.removed)
    assertEquals(listOf("start service", "warn", "release"), p.events)
  }

  @Test
  fun accessibilityStaysWhenTheAppIsNoLongerInFront() {
    val p = Rig()
    p.starter.begin("pay.app")
    p.front = "home"
    p.gate.started()
    assertFalse(p.removed)
    assertEquals(listOf("start service", "release"), p.events)
  }

  @Test
  fun accessibilityStaysWhileBackgroundUseIsRestricted() {
    val p = Rig()
    p.restricted = true
    p.starter.begin("pay.app")
    p.gate.started()
    assertFalse(p.removed)
    assertEquals(listOf("warn"), p.events)
  }

  @Test
  fun accessibilityStaysWhenTheServiceIsNotActuallyInTheForeground() {
    // startForeground が、例外なしで無視された場合
    val p = Rig()
    p.held = false
    p.starter.begin("pay.app")
    p.gate.started()
    assertFalse(p.removed)
    assertEquals(listOf("start service", "warn", "release"), p.events)

    // すでに動いているサービスでも、外す前に確かめる
    p.events.clear()
    p.starter.begin("pay.app")
    assertEquals(listOf("warn", "release"), p.events)
  }

  @Test
  fun switchingToAnotherPauseAppWhileWaitingStartsForThatApp() {
    val p = Rig()
    p.starter.begin("pay.app")
    p.front = "wallet.app"
    p.starter.begin("wallet.app")
    p.gate.started()
    assertEquals("wallet.app", p.removedFor)
    assertEquals(listOf("start service", "remove accessibility"), p.events)
  }

  @Test
  fun theServiceIsReleasedWhenAccessibilityCannotBeRemoved() {
    val p = Rig()
    p.canRemove = false
    p.starter.begin("pay.app")
    p.gate.started()
    assertEquals(listOf("start service", "remove accessibility", "release"), p.events)
  }

  @Test
  fun aSecondWindowEventWhileWaitingDoesNotStartTwice() {
    val p = Rig()
    p.starter.begin("pay.app")
    p.starter.begin("pay.app")
    p.gate.started()
    assertEquals(listOf("start service", "remove accessibility"), p.events)
  }

  @Test
  fun theNotificationSaysWhyTheServiceRuns() {
    assertEquals("監視を一時停止中", Notices.serviceText(KeepReason.PAUSED).first)
    assertEquals("Accessibility が無効", Notices.serviceText(KeepReason.DISABLED).first)
    assertEquals("Accessibility が未接続", Notices.serviceText(KeepReason.NOT_CONNECTED).first)
  }
}
