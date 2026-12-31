package dev.offsave.enforcer

import dev.offsave.enforcer.GrayscalePlan.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GrayscalePlanTest {
  private val gray = GrayscalePlan.GRAY
  private val off = Correction(false, null)

  private class Fake(var current: Correction, var record: CorrectionRecord? = null) : ColorSettings {
    var writes = 0
    override fun read() = current
    override fun write(value: Correction) {
      current = value
      writes++
    }
    override fun readRecord() = record
    override fun writeRecord(record: CorrectionRecord?) {
      this.record = record
    }
  }

  private val state = GrayscalePlan.State(
    tracking = true,
    shuttingDown = false,
    allColor = false,
    blocked = false,
    screenOn = true,
    locked = false,
    front = "game",
    installers = setOf("installer"),
    colorApps = setOf("camera"),
  )

  private fun target(s: GrayscalePlan.State) = GrayscalePlan.target(s)

  @Test
  fun appsAreGrayUnlessSelected() {
    assertEquals(Target.GRAY, target(state))
    assertEquals(Target.COLOR, target(state.copy(front = "camera")))
    assertEquals(Target.COLOR, target(state.copy(front = "installer")))
    assertEquals(Target.GRAY, target(state.copy(front = "camera", blocked = true)))
    assertEquals(Target.GRAY, target(state.copy(front = null, screenOn = false)))
    assertEquals(Target.GRAY, target(state.copy(front = null, locked = true)))
    assertEquals(Target.KEEP, target(state.copy(front = null)))
  }

  @Test
  fun breakAndLostTrackingUseTheUsersColors() {
    assertEquals(Target.COLOR, target(state.copy(allColor = true, screenOn = false)))
    assertEquals(Target.RESTORE, target(state.copy(tracking = false, allColor = true)))
    assertEquals(Target.RESTORE, target(state.copy(shuttingDown = true)))
  }

  @Test
  fun staysColorOnTheScreenReturnedToFromTheInstaller() {
    val installers = setOf("installer")
    fun held(previous: String?, front: String?, held: String?) = GrayscalePlan.held(previous, front, held, installers)
    assertNull(held("home", "installer", null))
    assertEquals("home", held("installer", "home", null))
    assertEquals("home", held("home", "home", "home"))
    assertNull(held("home", "game", "home"))
    assertNull(held("home", null, "home"))
    assertNull(held(null, "home", null))
  }

  @Test
  fun graysAndRestores() {
    val s = Fake(off)
    GrayscalePlan.apply(s, Target.GRAY)
    assertEquals(gray, s.current)
    GrayscalePlan.apply(s, Target.GRAY)
    assertEquals(1, s.writes)
    GrayscalePlan.apply(s, Target.COLOR)
    assertEquals(off, s.current)
    GrayscalePlan.apply(s, Target.GRAY)
    GrayscalePlan.apply(s, Target.OFF)
    assertEquals(off, s.current)
    assertNull(s.record)
  }

  @Test
  fun writesNothingWithoutARecord() {
    val s = Fake(gray)
    GrayscalePlan.apply(s, Target.RESTORE)
    GrayscalePlan.apply(s, Target.OFF)
    GrayscalePlan.apply(s, Target.KEEP)
    assertEquals(0, s.writes)
    assertNull(s.record)
  }

  @Test
  fun keepsTheUsersColorCorrection() {
    val mine = Correction(true, 12)
    val s = Fake(mine)
    GrayscalePlan.apply(s, Target.GRAY)
    assertEquals(gray, s.current)
    GrayscalePlan.apply(s, Target.COLOR)
    assertEquals(mine, s.current)
    GrayscalePlan.apply(s, Target.GRAY)
    GrayscalePlan.apply(s, Target.OFF)
    assertEquals(mine, s.current)
  }

  @Test
  fun colorAppsAreColorEvenWhenTheUserUsesGrayscale() {
    val s = Fake(gray)
    GrayscalePlan.apply(s, Target.COLOR)
    assertEquals(Correction(false, 0), s.current)
    GrayscalePlan.apply(s, Target.GRAY)
    assertEquals(gray, s.current)
    GrayscalePlan.apply(s, Target.RESTORE)
    assertEquals(gray, s.current)
  }

  @Test
  fun takesInChangesMadeByTheUser() {
    val s = Fake(off)
    GrayscalePlan.apply(s, Target.GRAY)
    // 利用者が、白黒の間に色覚の種類を選んだ
    s.current = Correction(true, 11)
    GrayscalePlan.apply(s, Target.GRAY)
    assertEquals(gray, s.current)
    GrayscalePlan.apply(s, Target.OFF)
    assertEquals(Correction(true, 11), s.current)

    GrayscalePlan.apply(s, Target.GRAY)
    // 利用者が色補正をオフにした
    s.current = Correction(false, 0)
    GrayscalePlan.apply(s, Target.RESTORE)
    assertEquals(false, s.current.enabled)
  }

  @Test
  fun survivesAProcessThatDiesWhileWriting() {
    val mine = Correction(true, 12)
    // 書く前に記録して、色補正は半分（種類のみ）書いたところで終了した
    val s = Fake(Correction(true, 0), CorrectionRecord(mine, mine, gray))
    GrayscalePlan.apply(s, Target.OFF)
    assertEquals(mine, s.current)
  }

  @Test
  fun recordRoundTrips() {
    val record = CorrectionRecord(off, gray, Correction(true, 12))
    assertEquals(record, CorrectionRecord.decode(record.encode()))
    assertEquals(record.copy(pending = null), CorrectionRecord.decode(record.copy(pending = null).encode()))
    assertNull(CorrectionRecord.decode(null))
    assertNull(CorrectionRecord.decode("broken"))
  }
}
