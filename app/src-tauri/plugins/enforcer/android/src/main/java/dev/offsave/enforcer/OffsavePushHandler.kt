package dev.offsave.enforcer

import android.content.Context
import dev.threepino.pinohub.PinohubHandler
import dev.threepino.pinohub.Push

/**
 * pinohub が渡すサーバーからのメッセージ（友達のイベントと、`up` への返事の方針）を受け取る。マニフェストの `dev.threepino.pinohub.handler` が、
 * この名前。アプリが動いていなくても、受信のためにプロセスが起こされて呼ばれる。通知はこのアプリが出す。
 *
 * 移行の間は、デバイスの WebSocket からも同じイベントが届く。2 回目は [Notices.friendEvent] が出さない。
 */
class OffsavePushHandler : PinohubHandler {
  override fun onPush(context: Context, push: Push) {
    Diag.init(context)
    if (push.app != "offsave") return
    val prefs = Prefs(context)
    // ログアウト中は受けない
    if (!prefs.configured) return
    if (OffsavePush.reply(push.data) != null) {
      Agent.get(context).link.onPinohub(push.data)
      return
    }
    val event = OffsavePush.event(push.data) ?: return
    // 別のアカウントのものは出さない
    if (OffsavePush.isOwn(event, prefs.userId)) return
    Notices.friendEvent(context, event)
  }
}
