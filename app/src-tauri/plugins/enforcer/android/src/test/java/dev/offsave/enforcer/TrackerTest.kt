package dev.offsave.enforcer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerTest {
  private val t0 = 1_795_575_600_000L // 2026-11-25 12:00 JST

  private fun policyJson(
    seconds: Long = 120,
    others: String = "[]",
    unlockUntil: Long = 0,
    serverTime: Long = t0,
    lastUnlockEnd: Long = 0,
  ) = """
    {"server_time": $serverTime, "clock": {"utc_offset_min": 540, "day_boundary_min": 240},
     "rules": [{"id": "r", "name": "ゲーム", "targets": [{"label": "g", "keys": ["android:g"]}],
                "limits": [{"type": "daily_total", "seconds": $seconds}], "enabled": true}],
     "overrides": [], "unlock_until": $unlockUntil, "last_unlock_end": $lastUnlockEnd, "unlock_minutes": 15,
     "others": $others}
  """.trimIndent()

  @Test
  fun sessionsBecomeSegmentsAndPendingUntilAcked() {
    val tr = Tracker(MemoryStore())
    tr.onForeground("android:g", t0)
    tr.onForeground("android:other", t0 + 30_000)
    tr.cut(t0 + 50_000)
    val sent = tr.beginUploadSegments()
    assertEquals(
      listOf(Segment("android:g", t0, t0 + 30_000), Segment("android:other", t0 + 30_000, t0 + 50_000)),
      sent,
    )
    // 返事が来る前は消えない（再送できる）
    assertEquals(2, tr.beginUploadSegments().size)
    // ルールの変更で届いた方針は、返事ではない
    tr.applyPolicy(policyJson(), ack = false)
    assertEquals(2, tr.beginUploadSegments().size)
    tr.applyPolicy(policyJson())
    assertTrue(tr.beginUploadSegments().isEmpty())
  }

  @Test
  fun usageOnOtherDevicesCountsTowardTheLimit() {
    val tr = Tracker(MemoryStore())
    val others = """[{"key": "android:g", "start": ${t0 - 100_000}, "end": ${t0 - 10_000}}]"""
    tr.applyPolicy(policyJson(seconds = 120, others = others))
    tr.onForeground("android:g", t0)
    // 他のデバイス 90 秒 + 今 20 秒 = 110 秒 < 120 秒
    assertEquals(Verdict.Allow, tr.decide(t0 + 20_000).verdict)
    // 130 秒 → 猶予 → 猶予のあとにブロック
    val d = tr.decide(t0 + 40_000)
    assertTrue(d.verdict is Verdict.Grace)
    // 猶予は、本人が押すまで始まらない
    tr.startPendingGraces(t0 + 40_000)
    assertTrue(tr.decide(t0 + 110_000).verdict is Verdict.Block)
  }

  @Test
  fun devicesNameTheSameReachedLimitAlike() {
    // サーバーは、同じキーの「制限に達しました」を 1 回だけ通知する
    val key = { d: Decision -> d.newGraces.single().first }
    val a = Tracker(MemoryStore())
    a.applyPolicy(policyJson(seconds = 120))
    a.onForeground("android:g", t0)
    val first = key(a.decide(t0 + 130_000))

    val used = """[{"key": "android:g", "start": $t0, "end": ${t0 + 130_000}}]"""
    val b = Tracker(MemoryStore())
    b.applyPolicy(policyJson(seconds = 120, others = used))
    b.onForeground("android:g", t0 + 140_000)
    assertEquals(first, key(b.decide(t0 + 140_000)))

    // A で一時解除して、終わったあと。A は自分の記録、B はサーバーの方針から知る
    val until = a.startUnlock("調べもの", t0 + 150_000)
    b.applyPolicy(policyJson(seconds = 120, others = used, lastUnlockEnd = until))
    val again = key(a.decide(until + 1_000))
    assertNotEquals(first, again)
    assertEquals(again, key(b.decide(until + 1_000)))
  }

  @Test
  fun graceDoesNotStartUntilAccepted() {
    val tr = Tracker(MemoryStore())
    tr.applyPolicy(policyJson(seconds = 0))
    tr.onForeground("android:g", t0)
    // 画面を開いたまま何分でも、ブロックにはならない（いつでも「新しく制限に達した」と出る）
    for (min in listOf(0L, 1L, 10L, 60L)) {
      val d = tr.decide(t0 + min * 60_000)
      assertTrue(d.verdict is Verdict.Grace)
      assertEquals(1, d.newGraces.size)
      assertEquals(t0 + min * 60_000 + 60_000, (d.verdict as Verdict.Grace).until)
    }
    // 押すと、ここから 60 秒
    val at = t0 + 60 * 60_000
    assertEquals(1, tr.startPendingGraces(at).size)
    val g = tr.decide(at + 30_000)
    assertTrue(g.verdict is Verdict.Grace)
    assertTrue(g.newGraces.isEmpty())
    assertTrue(tr.decide(at + 61_000).verdict is Verdict.Block)
    // 押す前に別のアプリに行ったときは、何も記録されない
    val other = Tracker(MemoryStore())
    other.applyPolicy(policyJson(seconds = 0))
    other.onForeground("android:g", t0)
    other.decide(t0)
    other.onForeground("android:other", t0 + 1_000)
    assertEquals(Verdict.Allow, other.decide(t0 + 1_000).verdict)
    assertTrue(other.startPendingGraces(t0 + 1_000).isEmpty())
  }

  @Test
  fun graceSurvivesRestart() {
    val store = MemoryStore()
    val tr = Tracker(store)
    tr.applyPolicy(policyJson(seconds = 0))
    tr.onForeground("android:g", t0)
    assertTrue(tr.decide(t0).verdict is Verdict.Grace)
    tr.startPendingGraces(t0)
    // 再起動（猶予の開始が保存されていて、アプリを起動し直しても戻らない）
    val tr2 = Tracker(store)
    tr2.onForeground("android:g", t0 + 120_000)
    assertTrue(tr2.decide(t0 + 120_000).verdict is Verdict.Block)
  }

  @Test
  fun unlockAllowsAndIsQueuedForTheServer() {
    val tr = Tracker(MemoryStore())
    tr.applyPolicy(policyJson(seconds = 0))
    tr.onForeground("android:g", t0)
    val until = tr.startUnlock("調べ物のため", t0)
    assertEquals(t0 + 15 * 60_000, until)
    assertEquals(Verdict.Allow, tr.decide(t0 + 1000).verdict)
    val unlocks = tr.beginUploadUnlocks()
    assertEquals(listOf(PendingUnlock("調べ物のため", t0, until)), unlocks)
    // 解除が終わると、新しいイベントとして猶予がもう一度つく
    assertTrue(tr.decide(until + 1).verdict is Verdict.Grace)
    tr.applyPolicy(policyJson(seconds = 0, serverTime = until + 2))
    assertTrue(tr.beginUploadUnlocks().isEmpty())
  }

  private fun domainPolicy(seconds: Long) = """
    {"server_time": $t0, "clock": {"utc_offset_min": 540, "day_boundary_min": 240},
     "rules": [{"id": "d", "name": "動画", "targets": [{"label": "yt", "keys": ["domain:example.com"]}],
                "limits": [{"type": "daily_total", "seconds": $seconds}], "enabled": true}],
     "overrides": [], "unlock_until": 0, "last_unlock_end": 0, "unlock_minutes": 15, "others": []}
  """.trimIndent()

  @Test
  fun siteInBrowserIsTrackedAndLimitedSeparatelyFromTheApp() {
    val tr = Tracker(MemoryStore())
    tr.applyPolicy(domainPolicy(seconds = 30))
    tr.onForeground("android:browser", t0)
    assertEquals(Verdict.Allow, tr.decide(t0 + 1000).verdict)
    tr.onDomain("example.com", t0 + 1000)
    assertEquals("domain:example.com", tr.foregroundKey)
    assertEquals(Verdict.Allow, tr.decide(t0 + 20_000).verdict)
    val d = tr.decide(t0 + 40_000)
    assertTrue(d.verdict is Verdict.Grace)
    // 猶予の対象はサイト（友達への通知で「どのサイトか」を伝える）
    assertEquals(listOf("domain:example.com"), tr.graceSubjects.values.toList())
    // サイトを離れれば、区間が記録され、判定は Allow に戻る
    tr.onDomain(null, t0 + 50_000)
    assertEquals(Verdict.Allow, tr.decide(t0 + 51_000).verdict)
    assertTrue(tr.beginUploadSegments().any { it.key == "domain:example.com" })
  }

  @Test
  fun pagesAreRecordedByTitleWhileOnTheSite() {
    val tr = Tracker(MemoryStore())
    tr.onForeground("android:browser", t0)
    tr.onDomain("youtube.com", t0, "猫の動画  - YouTube")
    // 同じ題名のあいだは続く。1 つ目を今区切る
    tr.onDomain("youtube.com", t0 + 20_000, "猫の動画 - YouTube")
    assertTrue(tr.beginUploadPages().isEmpty())
    // 題名が変わった（空白はそろえる）
    tr.onDomain("youtube.com", t0 + 60_000, "犬の動画 - YouTube")
    // 読み込み中の短いものは捨てる
    tr.onDomain("youtube.com", t0 + 61_000, "読み込み中")
    tr.onDomain("youtube.com", t0 + 90_000, "犬の動画 - YouTube")
    // サイトを離れると、ページも閉じる
    tr.onDomain(null, t0 + 100_000)
    assertEquals(
      listOf(
        PageSegment("domain:youtube.com", "猫の動画 - YouTube", t0, t0 + 60_000),
        PageSegment("domain:youtube.com", "犬の動画 - YouTube", t0 + 90_000, t0 + 100_000),
      ),
      tr.beginUploadPages().filter { it.title != "読み込み中" },
    )
    // 返事が来るまで消えない
    assertEquals(3, tr.beginUploadPages().size)
    tr.applyPolicy(policyJson())
    assertTrue(tr.beginUploadPages().isEmpty())
  }

  @Test
  fun noTitleMeansNoPageButTheSiteIsStillCounted() {
    val tr = Tracker(MemoryStore())
    tr.onForeground("android:browser", t0)
    tr.onDomain("example.com", t0, null)
    tr.onDomain(null, t0 + 30_000)
    assertTrue(tr.beginUploadPages().isEmpty())
    assertTrue(tr.beginUploadSegments().any { it.key == "domain:example.com" })
  }

  @Test
  fun leavingTheBrowserClosesTheSiteToo() {
    val tr = Tracker(MemoryStore())
    tr.applyPolicy(domainPolicy(seconds = 600))
    tr.onForeground("android:browser", t0)
    tr.onDomain("example.com", t0)
    tr.onForeground("android:other", t0 + 10_000)
    assertEquals("android:other", tr.foregroundKey)
    val keys = tr.beginUploadSegments().map { it.key }
    assertTrue(keys.contains("domain:example.com") && keys.contains("android:browser"))
  }

  @Test
  fun screenOffStopsCounting() {
    val tr = Tracker(MemoryStore())
    tr.applyPolicy(policyJson(seconds = 100))
    tr.onForeground("android:g", t0)
    tr.onForeground(null, t0 + 50_000)
    assertEquals(Verdict.Allow, tr.decide(t0 + 1_000_000).verdict)
    assertEquals(null, tr.currentKey)
  }
}
