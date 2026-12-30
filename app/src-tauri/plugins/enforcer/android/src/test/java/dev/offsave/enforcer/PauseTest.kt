package dev.offsave.enforcer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseTest {
  private val pkg = "dev.offsave.app"
  private val cls = "dev.offsave.enforcer.GuardService"

  @Test
  fun removesOnlyOurService() {
    val v = "com.bitwarden/com.bitwarden.A11y:dev.offsave.app/dev.offsave.enforcer.GuardService:net.dinglisch.android.taskerm/.Svc"
    assertEquals("com.bitwarden/com.bitwarden.A11y:net.dinglisch.android.taskerm/.Svc", ServiceList.without(v, pkg, cls))
  }

  @Test
  fun removingTheLastOneDeletesTheSettingInsteadOfWritingAnEmptyString() {
    assertNull(ServiceList.without("dev.offsave.app/dev.offsave.enforcer.GuardService", pkg, cls))
    assertNull(ServiceList.without(null, pkg, cls))
    assertNull(ServiceList.without("", pkg, cls))
  }

  @Test
  fun understandsTheShortClassName() {
    // 端末によっては `パッケージ/.クラス` の形で入っている
    assertTrue(ServiceList.isSame("dev.offsave.app/.Svc", "dev.offsave.app", "dev.offsave.app.Svc"))
    assertFalse(ServiceList.isSame("other.app/dev.offsave.enforcer.GuardService", pkg, cls))
    assertFalse(ServiceList.isSame("garbage", pkg, cls))
  }

  @Test
  fun addingBackKeepsTheOthersAndDoesNotDuplicate() {
    assertEquals(
      "com.bitwarden/com.bitwarden.A11y:dev.offsave.app/dev.offsave.enforcer.GuardService",
      ServiceList.with("com.bitwarden/com.bitwarden.A11y", pkg, cls),
    )
    val already = "dev.offsave.app/dev.offsave.enforcer.GuardService"
    assertEquals(already, ServiceList.with(already, pkg, cls))
    assertEquals(already, ServiceList.with(null, pkg, cls))
  }

  @Test
  fun roundTripKeepsEveryoneElse() {
    val v = "a/b.C:dev.offsave.app/dev.offsave.enforcer.GuardService:d/e.F"
    val off = ServiceList.without(v, pkg, cls)
    assertFalse(ServiceList.contains(off, pkg, cls))
    assertTrue(ServiceList.contains(ServiceList.with(off, pkg, cls), pkg, cls))
    assertEquals(setOf("a/b.C", "d/e.F"), off!!.split(':').toSet())
  }

  // ---- 一時停止を終える判定 ----

  private val pay = setOf("jp.ne.paypay.android.app")
  private val ignored = setOf("com.android.systemui")

  private fun next(fg: String?, screenOn: Boolean = true, elapsed: Long = 10_000, unknown: Long = 0, held: Boolean = true) =
    PausePlan.next(fg, "jp.ne.paypay.android.app", pay, ignored, screenOn, elapsed, unknown, held)

  @Test
  fun keepsWhileTheAppIsInFront() {
    assertEquals(PausePlan.Step.Keep("jp.ne.paypay.android.app"), next("jp.ne.paypay.android.app"))
  }

  @Test
  fun endsWhenAnotherAppComesToFront() {
    assertEquals(PausePlan.Step.End, next("com.android.launcher3"))
  }

  @Test
  fun endsWhenTheScreenGoesOffOrTheTimeLimitPasses() {
    assertEquals(PausePlan.Step.End, next("jp.ne.paypay.android.app", screenOn = false))
    assertEquals(PausePlan.Step.End, next("jp.ne.paypay.android.app", elapsed = PausePlan.MAX_MS + 1))
  }

  @Test
  fun waitsBrieflyWhenTheForegroundIsUnknownThenEnds() {
    assertEquals(PausePlan.Step.Keep("jp.ne.paypay.android.app"), next(null, unknown = 1_000))
    assertEquals(PausePlan.Step.End, next(null, unknown = PausePlan.UNKNOWN_GRACE_MS + 1))
  }

  @Test
  fun ignoresSystemDialogsInTheMiddleOfAPayment() {
    assertEquals(PausePlan.Step.Keep("jp.ne.paypay.android.app"), next("com.android.systemui"))
  }

  @Test
  fun followsToAnotherPauseAppWithoutRestoring() {
    val both = pay + "jp.co.rakuten.pay"
    assertEquals(
      PausePlan.Step.Keep("jp.co.rakuten.pay"),
      PausePlan.next("jp.co.rakuten.pay", "jp.ne.paypay.android.app", both, ignored, true, 1_000, 0, true),
    )
  }

  // ---- 使用状況の出来事から、いまの前面を分かる ----

  private val app = "jp.ne.paypay.android.app"
  private val home = "com.android.launcher3"
  private fun front(pkg: String) = Moved(pkg, true)
  private fun gone(pkg: String) = Moved(pkg, false)

  @Test
  fun theAppThatStartedThePauseIsInFrontUntilAnEventSaysOtherwise() {
    assertEquals(app, FrontApp.after(emptyList(), app))
    assertEquals(app, FrontApp.after(listOf(gone(home), front(app)), app))
    assertEquals(home, FrontApp.after(listOf(front(app), gone(app), front(home)), app))
    assertNull(FrontApp.after(listOf(front(app), gone(app)), app))
  }

  @Test
  fun eventsFromBeforeTheAppCameToFrontDoNotCount() {
    // 読む範囲に入る、前のアプリの出来事は、そのアプリが前面になった出来事より前に並ぶ
    assertEquals(app, FrontApp.after(listOf(front(home), gone(home), front(app)), app))
  }

  @Test
  fun screensOfTheSameAppKeepItInFront() {
    assertEquals(app, FrontApp.after(listOf(front(app), gone(app), front(app)), app))
  }

  @Test
  fun leavingIsSeenEvenWithoutTheEventOfTheStart() {
    // 前面になった出来事が範囲より前でも、後の入れ替わりで分かる
    assertEquals(home, FrontApp.after(listOf(gone(app), front(home)), app))
  }

  @Test
  fun endsWhenTheServiceNoLongerHoldsTheProcess() {
    // 使用が制限されたときなど。対象のアプリが前面でも戻す
    assertEquals(PausePlan.Step.End, next("jp.ne.paypay.android.app", held = false))
    assertEquals(PausePlan.Step.End, next("com.android.systemui", held = false))
  }
}
