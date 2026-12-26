package dev.offsave.enforcer

/**
 * What became of the heartbeats sent through pinohub. No Android in it (tested on the JVM); only the link's thread
 * uses it.
 *
 * @param ref refs count up from here. Start it from the clock, so that an answer to an earlier process's heartbeat
 *   does not confirm one of this process's.
 */
internal class UpState(private var ref: Long) {
  companion object {
    /** Two heartbeats without an answer. */
    const val UNANSWERED_MS = 100_000L
  }

  /**
   * What an answered heartbeat means: [ack] the uploads that went with it arrived, [address] the server that took it,
   * [sendRest] it went without the uploads, which can follow now.
   */
  data class Answer(val ack: Boolean, val address: String?, val sendRest: Boolean)

  private var waiting = -1L
  private var waitingSince = 0L
  private var waitingAddress = ""
  private var waitingFull = false
  /** Refs up to this one were sent for an earlier registration. */
  private var registeredAt = 0L

  fun next(): Long = ++ref

  /** A heartbeat went out to [address]; [full]: with the uploads. */
  fun sent(ref: Long, address: String, full: Boolean, now: Long) {
    if (waiting < 0) waitingSince = now
    waiting = ref
    waitingAddress = address
    waitingFull = full
  }

  fun unanswered(now: Long): Boolean = waiting >= 0 && now - waitingSince > UNANSWERED_MS

  /** A policy came. [ref] is -1 for one sent because a rule changed. Null: it is about an earlier registration. */
  fun policy(ref: Long, now: Long): Answer? {
    if (ref < 0) return Answer(ack = false, address = null, sendRest = false)
    if (ref <= registeredAt) return null
    // The server answers, though not the latest one yet
    waitingSince = now
    if (ref != waiting) return Answer(ack = false, address = null, sendRest = false)
    waiting = -1
    return Answer(ack = waitingFull, address = waitingAddress, sendRest = !waitingFull)
  }

  /** An `error` answer. Null: it is about an earlier registration. */
  fun error(ref: Long, message: String): UpError? {
    if (ref >= 0 && ref <= registeredAt) return null
    val kind = OffsavePush.errorKind(message)
    // The heartbeat of the same batch must not confirm uploads the server did not keep
    if (kind != UpError.MESSAGE) waiting = -1
    return kind
  }

  /** The device was registered (again): what was sent before does not count. */
  fun registered() {
    registeredAt = ref
    waiting = -1
  }

  /** Nothing is on its way. */
  fun lost() {
    waiting = -1
  }
}
