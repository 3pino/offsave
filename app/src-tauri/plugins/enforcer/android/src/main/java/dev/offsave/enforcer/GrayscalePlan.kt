package dev.offsave.enforcer

import org.json.JSONObject

/** OS の「色補正」の値。`mode` は、未設定なら null。 */
data class Correction(val enabled: Boolean, val mode: Int?)

/**
 * Offsave が色補正を書いた記録。`original` は利用者の値、`last` は最後に書き終えた値、`pending` は書いている途中の値。
 */
data class CorrectionRecord(val original: Correction, val last: Correction, val pending: Correction?) {
  fun encode(): String = JSONObject()
    .put("original", json(original))
    .put("last", json(last))
    .put("pending", pending?.let(::json) ?: JSONObject.NULL)
    .toString()

  companion object {
    fun decode(text: String?): CorrectionRecord? = try {
      val o = JSONObject(text!!)
      CorrectionRecord(
        parse(o.getJSONObject("original")),
        parse(o.getJSONObject("last")),
        if (o.isNull("pending")) null else parse(o.getJSONObject("pending")),
      )
    } catch (_: Exception) {
      null
    }

    private fun json(c: Correction) = JSONObject().put("on", c.enabled).put("mode", c.mode ?: JSONObject.NULL)
    private fun parse(o: JSONObject) = Correction(o.getBoolean("on"), if (o.isNull("mode")) null else o.getInt("mode"))
  }
}

/** 色補正と、その記録の読み書き。 */
interface ColorSettings {
  fun read(): Correction
  fun write(value: Correction)
  fun readRecord(): CorrectionRecord?
  fun writeRecord(record: CorrectionRecord?)
}

/** 白黒の判定と、色補正の書き方（画面や時計に依存しない部分）。 */
object GrayscalePlan {
  /** 色補正の「白黒」（`DALTONIZER_SIMULATE_MONOCHROMACY`） */
  val GRAY = Correction(true, 0)

  enum class Target {
    GRAY,
    /** カラー。利用者の色補正が白黒なら、色補正をオフにする */
    COLOR,
    /** 利用者の色補正に戻す（前面が分からないとき） */
    RESTORE,
    /** 機能がオフ。利用者の色補正に戻して、記録を消す */
    OFF,
    /** 直前のまま */
    KEEP,
  }

  /**
   * @param tracking 前面のアプリが分かる（ユーザー補助が接続しているか、一時停止で追っている）
   * @param allColor すべてをカラーにする（5 分間カラーと、アンインストール・インストールの確認から戻った画面）
   * @param blocked 制限の表示を出している
   * @param front 前面のアプリ（画面を消したあとなど、分からなければ null）
   * @param installers アンインストール・インストールの確認の画面
   */
  data class State(
    val tracking: Boolean,
    val shuttingDown: Boolean,
    val allColor: Boolean,
    val blocked: Boolean,
    val screenOn: Boolean,
    val locked: Boolean,
    val front: String?,
    val installers: Set<String>,
    val colorApps: Set<String>,
  )

  /**
   * アンインストール・インストールの確認から戻った画面（無ければ null）。その画面にいる間はカラーのままにする。
   * Offsave の削除なら、その間にプロセスが終了するので、白黒に戻さない。別の画面へ移るか、画面が消えたら終わる。
   *
   * @param previous 直前の前面
   * @param front 新しい前面（画面オフは null）
   * @param held これまでの値
   */
  fun held(previous: String?, front: String?, held: String?, installers: Set<String>): String? = when {
    front == null || front in installers -> null
    previous in installers || front == held -> front
    else -> null
  }

  /** 機能がオンのときの色。 */
  fun target(s: State): Target = when {
    !s.tracking || s.shuttingDown -> Target.RESTORE
    s.allColor -> Target.COLOR
    s.blocked || !s.screenOn -> Target.GRAY
    s.front == null -> if (s.locked) Target.GRAY else Target.KEEP
    s.front in s.installers || s.front in s.colorApps -> Target.COLOR
    else -> Target.GRAY
  }

  /**
   * 利用者の色補正。記録が無ければ、いまの値。あれば、Offsave が書いた値と違う項目のみ、利用者が変えたものとして取り込む。
   */
  fun original(record: CorrectionRecord?, current: Correction): Correction {
    if (record == null) return current
    val pending = record.pending
    val enabledIsOurs = current.enabled == record.last.enabled || (pending != null && current.enabled == pending.enabled)
    val modeIsOurs = current.mode == record.last.mode || (pending != null && current.mode == pending.mode)
    // 種類を選び直した人は、オンなら色補正を使っている
    val enabled = when {
      !enabledIsOurs -> current.enabled
      !modeIsOurs && current.enabled -> true
      else -> record.original.enabled
    }
    return Correction(enabled, if (modeIsOurs) record.original.mode else current.mode)
  }

  private fun colorFor(target: Target, original: Correction): Correction = when (target) {
    Target.GRAY -> GRAY
    Target.COLOR -> if (original == GRAY) original.copy(enabled = false) else original
    else -> original
  }

  /**
   * 色補正を書く。記録は、書く前と後に残す（途中でプロセスが終了しても、利用者の値を失わないように）。
   * 記録が無ければ Offsave は色を変えていないので、[Target.RESTORE] と [Target.OFF] では何も書かない。
   */
  fun apply(settings: ColorSettings, target: Target) {
    if (target == Target.KEEP) return
    val record = settings.readRecord()
    if (record == null && (target == Target.RESTORE || target == Target.OFF)) return
    val current = settings.read()
    val original = original(record, current)
    val value = colorFor(target, original)
    if (record == null && value == current) return
    val done = CorrectionRecord(original, value, null)
    if (target != Target.OFF && value == current && record == done) return
    if (value != current) {
      settings.writeRecord(CorrectionRecord(original, record?.last ?: current, value))
      settings.write(value)
    }
    settings.writeRecord(if (target == Target.OFF) null else done)
  }
}
