package dev.offsave.enforcer

import org.json.JSONArray
import org.json.JSONObject

/** 状態の保存先（Android では SharedPreferences、試験ではメモリ）。 */
interface StateStore {
  fun load(): String?
  fun save(json: String)
}

class MemoryStore : StateStore {
  var value: String? = null
  override fun load() = value
  override fun save(json: String) {
    value = json
  }
}

/** ページの題名の最大の文字数（サーバーも 200 文字までを受ける） */
private const val MAX_TITLE = 200

/** これより短く見ていたページは記録しない（読み込み中の古い題名など） */
private const val MIN_PAGE_MS = 3_000L

/** 送れていないページの保持数（オフラインが続いても無限に増やさない） */
private const val MAX_PENDING_PAGES = 2_000

data class PendingUnlock(val reason: String, val startedAt: Long, val until: Long)

/**
 * 前面のアプリの利用区間を記録し、制限を判定する。Android に依存しない（試験できる）。
 *
 * - 区間はこのデバイスの分だけを持つ。ほかのデバイスの分は、サーバーの方針（`others`）で受け取る。
 * - アップロードは「送ってから、次の方針の返事が来たら届いたとみなす」。サーバーは同じ区間の再送を受け付ける。
 * - 状態は保存し、再起動やオフラインのあとも、猶予・一時解除・未送信の区間を失わない。
 */
class Tracker(private val store: StateStore) {
  private class Open(val key: String, val start: Long)

  private var policyJson: String? = null
  var policy: Policy? = null
    private set
  private val segments = ArrayList<Segment>()
  private val pending = ArrayList<Segment>()
  private val graces = HashMap<String, Long>()
  private var localUnlockMax = 0L
  private val pendingUnlocks = ArrayList<PendingUnlock>()
  private var open: Open? = null

  /** ブラウザで見ているサイト（`domain:example.com`）。アプリの区間と並行して記録する。 */
  private var openDomain: Open? = null
  /** サイトの中で見ているページ（題名）。サイトの区間の中に入る。 */
  private class OpenPage(val key: String, val title: String, val start: Long)

  private var openPage: OpenPage? = null
  private val pendingPages = ArrayList<PageSegment>()
  private var inflightSegments = 0
  private var inflightPages = 0
  private var inflightUnlocks = 0
  var lastEventId: String? = null
    private set

  /** いま前面のアプリ（画面オフ・不明は null）。 */
  val currentKey: String? get() = open?.key

  /** 友達に見せる「いま」。ブラウザでサイトを見ていれば、サイト。 */
  val foregroundKey: String? get() = openDomain?.key ?: open?.key

  /** 直前の判定で新しく始まった猺予のキー → 制限に当たったもの（アプリかサイトのキー）。 */
  @Volatile var graceSubjects: Map<String, String> = emptyMap()
    private set

  init {
    load()
  }

  private fun load() {
    val text = store.load() ?: return
    try {
      val o = JSONObject(text)
      o.optString("policy", "").takeIf { it.isNotEmpty() }?.let {
        policyJson = it
        policy = Wire.policy(JSONObject(it))
      }
      with(Wire) {
        o.optJSONArray("segments")?.map(::segment)?.let { segments.addAll(it) }
        o.optJSONArray("pending")?.map(::segment)?.let { pending.addAll(it) }
        o.optJSONArray("pending_pages")?.map(::page)?.let { pendingPages.addAll(it) }
        o.optJSONArray("pending_unlocks")?.map {
          PendingUnlock(it.getString("reason"), it.getLong("started_at"), it.getLong("until"))
        }?.let { pendingUnlocks.addAll(it) }
      }
      o.optJSONObject("graces")?.let { g -> g.keys().forEach { graces[it] = g.getLong(it) } }
      localUnlockMax = o.optLong("local_unlock_max", 0)
      lastEventId = o.optString("last_event_id", "").takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
      // 壊れた保存は捨てる（制限は次の方針で戻る）
    }
  }

  @Synchronized
  fun persist() {
    val o = JSONObject()
    policyJson?.let { o.put("policy", it) }
    o.put("segments", JSONArray(segments.map(Wire::segmentJson)))
    o.put("pending", JSONArray(pending.map(Wire::segmentJson)))
    o.put("pending_pages", JSONArray(pendingPages.map(Wire::pageJson)))
    o.put("graces", JSONObject(graces as Map<*, *>))
    o.put("local_unlock_max", localUnlockMax)
    o.put(
      "pending_unlocks",
      JSONArray(pendingUnlocks.map {
        JSONObject().put("reason", it.reason).put("started_at", it.startedAt).put("until", it.until)
      }),
    )
    lastEventId?.let { o.put("last_event_id", it) }
    store.save(o.toString())
  }

  // ---- 方針 ----

  /** [ack]: この方針が、送った利用区間への返事（届いたものを消す）。ルールの変更で届いた方針は false。 */
  @Synchronized
  fun applyPolicy(json: String, ack: Boolean = true) {
    val p = Wire.policy(JSONObject(json))
    policyJson = json
    policy = p
    // 古い猶予の記録は捨てる（キーの先頭の日付が 3 日より前）
    val horizon = p.serverTime - 3 * DAY_MS
    graces.entries.removeAll { it.value < horizon }
    // サーバーに届いたものは消す
    if (ack) ackUpload()
    val dayStart = logicalDay(p.serverTime, p.clock).start - DAY_MS
    segments.removeAll { it.end < dayStart }
    persist()
  }

  @Synchronized
  fun noteEvent(id: String) {
    lastEventId = id
  }

  // ---- 前面のアプリ ----

  /** 前面が変わった。`key` は `android:<package>`、画面オフなどは null。 */
  @Synchronized
  fun onForeground(key: String?, now: Long) {
    if (open?.key == key) return
    closeOpen(now)
    closeDomain(now)
    open = key?.let { Open(it, now) }
  }

  /**
   * ブラウザで見ているサイトが変わった（ホスト名だけ。パスやクエリは渡さない）。サイトを見ていないときは null。
   * `title` は、見ているページの題名（わかれば）。変わったら、ページの区間を区切る。
   */
  @Synchronized
  fun onDomain(host: String?, now: Long, title: String? = null) {
    val key = host?.let { "domain:$it" }
    if (openDomain?.key != key) {
      closeDomain(now)
      // アプリが前面に無いときは記録しない
      openDomain = if (open != null) key?.let { Open(it, now) } else null
    }
    val d = openDomain
    val t = cleanTitle(title)
    if (d == null || t == null) {
      closePage(now)
      return
    }
    if (openPage?.key == d.key && openPage?.title == t) return
    closePage(now)
    openPage = OpenPage(d.key, t, now)
  }

  private fun cleanTitle(title: String?): String? =
    title?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }?.joinToString(" ")?.take(MAX_TITLE)?.takeIf { it.isNotEmpty() }

  private fun closePage(now: Long) {
    val p = openPage ?: return
    openPage = null
    // 読み込み中の古い題名など、ごく短いものは捨てる
    if (now - p.start < MIN_PAGE_MS) return
    pendingPages.add(PageSegment(p.key, p.title, p.start, now))
    // 送れないまま溜まったときは、古いものから捨てる
    while (pendingPages.size > MAX_PENDING_PAGES) pendingPages.removeAt(0)
  }

  private fun closeOpen(now: Long) {
    val o = open ?: return
    if (now > o.start) addSegment(Segment(o.key, o.start, now))
  }

  private fun closeDomain(now: Long) {
    closePage(now)
    val o = openDomain ?: return
    if (now > o.start) addSegment(Segment(o.key, o.start, now))
    openDomain = null
  }

  private fun addSegment(s: Segment) {
    segments.add(s)
    pending.add(s)
  }

  /** 続いている区間をここで区切って、未送信の一覧に入れる（ハートビートのたびに呼ぶ）。 */
  @Synchronized
  fun cut(now: Long) {
    open?.let { o ->
      if (now > o.start) {
        addSegment(Segment(o.key, o.start, now))
        open = Open(o.key, now)
      }
    }
    openDomain?.let { o ->
      if (now > o.start) {
        addSegment(Segment(o.key, o.start, now))
        openDomain = Open(o.key, now)
      }
    }
    openPage?.let { p ->
      if (now - p.start >= MIN_PAGE_MS) {
        closePage(now)
        openPage = OpenPage(p.key, p.title, now)
      }
    }
  }

  // ---- アップロード ----

  /** 送る区間。送ったら、返事が来るまで消さない。 */
  @Synchronized
  fun beginUploadSegments(): List<Segment> {
    inflightSegments = pending.size
    return pending.toList()
  }

  /** 送るページ（題名ごとの区間）。送ったら、返事が来るまで消さない。 */
  @Synchronized
  fun beginUploadPages(): List<PageSegment> {
    inflightPages = pendingPages.size
    return pendingPages.toList()
  }

  @Synchronized
  fun beginUploadUnlocks(): List<PendingUnlock> {
    inflightUnlocks = pendingUnlocks.size
    return pendingUnlocks.toList()
  }

  /** 方針の返事が来た = それまでに送ったものは届いた。 */
  @Synchronized
  fun ackUpload() {
    repeat(minOf(inflightSegments, pending.size)) { pending.removeAt(0) }
    repeat(minOf(inflightPages, pendingPages.size)) { pendingPages.removeAt(0) }
    repeat(minOf(inflightUnlocks, pendingUnlocks.size)) { pendingUnlocks.removeAt(0) }
    inflightSegments = 0
    inflightPages = 0
    inflightUnlocks = 0
  }

  /** 切断した。送ったものが届いたかは分からないので、次の接続でもう一度送る。 */
  @Synchronized
  fun onDisconnected() {
    inflightSegments = 0
    inflightPages = 0
    inflightUnlocks = 0
  }

  // ---- 一時解除 ----

  @Synchronized
  fun unlockUntil(now: Long): Long {
    val server = policy?.unlockUntil ?: 0
    val local = if (localUnlockMax > now) localUnlockMax else 0
    return maxOf(server, local).let { if (it > now) it else 0 }
  }

  /** 一時解除する。終わりの時刻を返す。 */
  @Synchronized
  fun startUnlock(reason: String, now: Long): Long {
    val minutes = policy?.unlockMinutes ?: 15
    val until = now + minutes * MIN_MS
    localUnlockMax = maxOf(localUnlockMax, until)
    pendingUnlocks.add(PendingUnlock(reason, now, until))
    persist()
    return until
  }

  // ---- 判定 ----

  /** 今の状態を判定する。新しい猶予は記録する。 */
  @Synchronized
  fun decide(now: Long): Decision {
    val p = policy ?: return Decision(Verdict.Allow, emptyList(), null)
    val all = ArrayList<Segment>(p.others.size + segments.size + 2)
    all.addAll(p.others)
    all.addAll(segments)
    open?.let { all.add(Segment(it.key, it.start, now)) }
    openDomain?.let { all.add(Segment(it.key, it.start, now)) }
    val lastEnd = maxOf(p.lastUnlockEnd, if (localUnlockMax <= now) localUnlockMax else 0)
    val unlock = unlockUntil(now)

    // アプリとサイトの両方を判定して、一番厳しい結果にする
    val subjects = HashMap<String, String>()
    val results = listOfNotNull(open?.key, openDomain?.key).map { key ->
      decide(
        EngineInput(
          rules = p.rules,
          overrides = p.overrides,
          unlockUntil = unlock,
          lastUnlockEnd = lastEnd,
          segments = all,
          graces = graces,
          now = now,
          clock = p.clock,
          currentKey = key,
        ),
      ).also { d -> d.newGraces.forEach { subjects[it.first] = key } }
    }
    val d = combine(results)
    graceSubjects = subjects
    // 新しい猶予は、本人が「60 秒追加して閉じる」を押したときに始める（ここでは記録しない）。先に始めると、画面を開いたままの間に 60 秒が過ぎてしまう
    pendingGraces = d.newGraces.map { it.first }
    return d
  }

  /** まだ始めていない猶予のキー（直前の判定で、新しく制限に達したもの）。 */
  @Volatile var pendingGraces: List<String> = emptyList()
    private set

  /** 直前の判定で達した制限の猶予を、いま始める。始めたキーを返す。 */
  @Synchronized
  fun startPendingGraces(now: Long): List<String> {
    val keys = pendingGraces
    if (keys.isEmpty()) return keys
    keys.forEach { graces[it] = now }
    pendingGraces = emptyList()
    persist()
    return keys
  }

  /** Block > Grace（終わりが早い方）> Allow。新しい猺予と次の確認の時刻はまとめる。 */
  private fun combine(ds: List<Decision>): Decision {
    if (ds.isEmpty()) return Decision(Verdict.Allow, emptyList(), null)
    val block = ds.firstNotNullOfOrNull { it.verdict as? Verdict.Block }
    val grace = ds.mapNotNull { it.verdict as? Verdict.Grace }.minByOrNull { it.until }
    val verdict: Verdict = block ?: grace ?: Verdict.Allow
    val newGraces = ds.flatMap { it.newGraces }.distinctBy { it.first }
    return Decision(verdict, newGraces, ds.mapNotNull { it.nextWakeup }.minOrNull())
  }

  /** 猶予のキー（`ルール ID|制限の番号@…`）が、どの種類の制限か。わからなければ null。 */
  fun limitKindOf(graceKey: String): BlockKind? {
    val ruleId = graceKey.substringBefore('|')
    val index = graceKey.substringAfter('|').substringBefore('@').toIntOrNull() ?: return null
    return when (policy?.rules?.firstOrNull { it.id == ruleId }?.limits?.getOrNull(index)) {
      is Limit.DailyTotal -> BlockKind.DAILY_TOTAL
      is Limit.Window -> BlockKind.WINDOW
      null -> null
    }
  }

  /** ルール名（オーバーレイの表示用）。 */
  fun ruleName(id: String): String? = policy?.rules?.firstOrNull { it.id == id }?.name
}
