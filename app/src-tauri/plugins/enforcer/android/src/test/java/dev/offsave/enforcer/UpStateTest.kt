package dev.offsave.enforcer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpStateTest {
  private val address = "http://h:8100/offsave"

  private fun send(s: UpState, full: Boolean, now: Long): Long {
    val ref = s.next()
    s.sent(ref, address, full, now)
    return ref
  }

  @Test fun theAnswerToTheLatestHeartbeatConfirmsTheUploads() {
    val s = UpState(100)
    val first = send(s, full = true, now = 0)
    val second = send(s, full = true, now = 1_000)
    // An answer to an earlier one does not
    assertFalse(s.policy(first, 2_000)!!.ack)
    val answer = s.policy(second, 2_000)!!
    assertTrue(answer.ack)
    assertEquals(address, answer.address)
    assertFalse(answer.sendRest)
  }

  @Test fun aPolicyForARuleChangeConfirmsNothing() {
    val s = UpState(100)
    send(s, full = true, now = 0)
    assertEquals(UpState.Answer(ack = false, address = null, sendRest = false), s.policy(-1, 1_000))
  }

  @Test fun theUploadsFollowAnAcceptedHeartbeat() {
    val s = UpState(100)
    val ref = send(s, full = false, now = 0)
    val answer = s.policy(ref, 1_000)!!
    assertFalse(answer.ack)
    assertTrue(answer.sendRest)
    assertEquals(address, answer.address)
  }

  @Test fun twoHeartbeatsWithoutAnAnswer() {
    val s = UpState(100)
    assertFalse(s.unanswered(0))
    send(s, full = true, now = 0)
    assertFalse(s.unanswered(60_000))
    send(s, full = true, now = 60_000)
    assertTrue(s.unanswered(120_000))
    // Any answer to a heartbeat shows that the server answers
    s.policy(101, 120_000)
    assertFalse(s.unanswered(180_000))
  }

  @Test fun aRefusedHeartbeatConfirmsNothing() {
    val s = UpState(100)
    val ref = send(s, full = true, now = 0)
    assertEquals(UpError.SERVER, s.error(ref, "サーバーの内部エラーです"))
    assertFalse(s.policy(ref, 1_000)!!.ack)
  }

  @Test fun aRefusedMessageDoesNotHoldBackTheRest() {
    val s = UpState(100)
    val ref = send(s, full = true, now = 0)
    assertEquals(UpError.MESSAGE, s.error(ref, "区間が多すぎます"))
    assertTrue(s.policy(ref, 1_000)!!.ack)
  }

  @Test fun answersToAnEarlierRegistrationAreIgnored() {
    val s = UpState(100)
    val ref = send(s, full = true, now = 0)
    s.registered()
    assertNull(s.error(ref, "デバイスが登録されていません（削除されたかもしれません）"))
    assertNull(s.policy(ref, 1_000))
    val next = send(s, full = true, now = 2_000)
    assertTrue(s.policy(next, 3_000)!!.ack)
  }
}
