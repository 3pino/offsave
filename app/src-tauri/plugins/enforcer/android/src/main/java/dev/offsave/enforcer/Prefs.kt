package dev.offsave.enforcer

import android.content.Context

/** サーバーへの接続情報など、このデバイスの設定。 */
class Prefs(context: Context) {
  private val sp = context.applicationContext.getSharedPreferences("offsave", Context.MODE_PRIVATE)

  /** このデバイスの登録を受け付けたサーバーのアドレス（`…/offsave`）。通信の宛先は pinohub が決める。 */
  var serverUrl: String?
    get() = sp.getString("server_url", null)
    set(v) = sp.edit().putString("server_url", v).apply()

  /** サーバーが、このデバイスの登録を受け付けなかった（別のサーバー、削除されたデバイスなど）。受け付けられるまで続く。 */
  var rejected: Boolean
    get() = sp.getBoolean("rejected", false)
    set(v) = sp.edit().putBoolean("rejected", v).apply()

  var deviceId: String?
    get() = sp.getString("device_id", null)
    set(v) = sp.edit().putString("device_id", v).apply()

  var token: String?
    get() = sp.getString("token", null)
    set(v) = sp.edit().putString("token", v).apply()

  var userId: String?
    get() = sp.getString("user_id", null)
    set(v) = sp.edit().putString("user_id", v).apply()

  /** 設定画面での無効化・アンインストールの操作を検知して、ホームに戻す。 */
  var guardSettings: Boolean
    get() = sp.getBoolean("guard_settings", true)
    set(v) = sp.edit().putBoolean("guard_settings", v).apply()

  /** この時刻まで、設定画面の監視を止める（権限の設定の案内で、アプリ自身が設定画面を開くとき）。 */
  var setupUntil: Long
    get() = sp.getLong("setup_until", 0)
    set(v) = sp.edit().putLong("setup_until", v).apply()

  /** 見張っている Android の設定の、前回の状態（JSON）。`SettingsWatch` が使う。 */
  var watchedState: String?
    get() = sp.getString("watched_state", null)
    set(v) = sp.edit().putString("watched_state", v).apply()

  /** 一時停止中（Accessibility を自分で外している）の決済アプリのパッケージ名。していなければ null。 */
  var pausePackage: String?
    get() = sp.getString("pause_package", null)
    // 外した直後にプロセスが終了しても戻せるよう、書き終わるまで待つ
    set(v) {
      sp.edit().putString("pause_package", v).commit()
    }

  /** この一時停止で、[AlsoPaused] の Accessibility も外した。 */
  var pausedAlso: Boolean
    get() = sp.getBoolean("paused_also", false)
    set(v) = sp.edit().putBoolean("paused_also", v).apply()

  /** 一時停止を始めた時刻（デバイスの時計。UsageStats の出来事と同じ基準）。 */
  var pauseStartedAt: Long
    get() = sp.getLong("pause_started_at", 0)
    set(v) = sp.edit().putLong("pause_started_at", v).apply()

  /** 電源を切った時刻（サーバーに届くまで残す）。無ければ 0。シャットダウンの途中なので、書き終わるまで待つ。 */
  var shutdownAt: Long
    get() = sp.getLong("shutdown_at", 0)
    set(v) {
      sp.edit().putLong("shutdown_at", v).commit()
    }

  /** 通知した友達のイベントの ID（`SeenEvents` の保存の形）。 */
  var seenEvents: String?
    get() = sp.getString("seen_events", null)
    set(v) = sp.edit().putString("seen_events", v).apply()

  val configured: Boolean get() = !serverUrl.isNullOrEmpty() && !token.isNullOrEmpty()

  fun clear() {
    sp.edit().clear().apply()
  }
}

/** [Tracker] の状態の保存先。 */
class PrefsStore(context: Context) : StateStore {
  private val sp = context.applicationContext.getSharedPreferences("offsave_state", Context.MODE_PRIVATE)
  override fun load(): String? = sp.getString("state", null)
  override fun save(json: String) {
    sp.edit().putString("state", json).apply()
  }

  fun clear() {
    sp.edit().clear().apply()
  }
}
