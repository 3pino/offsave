package dev.offsave.enforcer

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** クイック設定の「白黒」。押すと 5 分間カラー、もう一度押すと白黒に戻る。白黒表示がオフの間は押せない。 */
class GrayscaleTile : TileService() {
  companion object {
    /** タイルの追加を OS に頼む（追加済みなら何も出ない）。Android 13 より前は、クイック設定の編集で追加する。 */
    fun requestAdd(context: Context) {
      if (Build.VERSION.SDK_INT < 33) return
      context.getSystemService(StatusBarManager::class.java).requestAddTileService(
        ComponentName(context, GrayscaleTile::class.java),
        context.getString(R.string.offsave_tile_label),
        Icon.createWithResource(context, R.drawable.offsave_contrast),
        context.mainExecutor,
      ) {}
    }
  }

  private val main = Handler(Looper.getMainLooper())

  private val tick = object : Runnable {
    override fun run() {
      val left = update()
      // 残りの秒が変わるときに描き直す
      if (left > 0) main.postDelayed(this, (left - 1) % 1_000 + 1)
    }
  }

  /** プロセスが停止された後、OS はタイルのために起動し直すことがある。そのときに白黒が残っていれば戻す。 */
  override fun onCreate() {
    super.onCreate()
    Diag.init(this)
    Agent.get(this).grayscale.sync()
  }

  override fun onStartListening() = refresh()

  override fun onStopListening() = main.removeCallbacks(tick)

  override fun onClick() {
    val grayscale = Agent.get(this).grayscale
    if (grayscale.enabled) grayscale.setBreak(grayscale.breakLeftMs() == 0L)
    refresh()
  }

  private fun refresh() {
    main.removeCallbacks(tick)
    tick.run()
  }

  /** 表示を合わせて、5 分間カラーの残りを返す。 */
  private fun update(): Long {
    val tile = qsTile ?: return 0
    val grayscale = Agent.get(this).grayscale
    val left = grayscale.breakLeftMs()
    val seconds = (left + 999) / 1_000
    val rest = if (left > 0) "カラー %d:%02d".format(seconds / 60, seconds % 60) else null
    val name = getString(R.string.offsave_tile_label)
    tile.state = when {
      !grayscale.enabled -> Tile.STATE_UNAVAILABLE
      left > 0 -> Tile.STATE_INACTIVE
      else -> Tile.STATE_ACTIVE
    }
    if (Build.VERSION.SDK_INT >= 29) {
      tile.label = name
      tile.subtitle = rest
    } else {
      tile.label = rest ?: name
    }
    tile.updateTile()
    return left
  }
}
