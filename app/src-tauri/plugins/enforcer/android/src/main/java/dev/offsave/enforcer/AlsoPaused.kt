package dev.offsave.enforcer

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.security.MessageDigest
import kotlin.concurrent.thread

/**
 * 一時停止で、offsave のものと一緒に Accessibility を外して戻すアプリ（Widfull）。決済アプリなどは、どのアプリの
 * Accessibility が有効でも動かないため。一覧は相手に渡さず、設定を書き換えるのは offsave だけ。
 */
object AlsoPaused {
  const val PACKAGE = "dev.widfull.app"
  const val SERVICE = "dev.widfull.plugin.WidfullAccessibilityService"

  /** 本物の Widfull の署名の証明書（SHA-256。3pino/works の apps.json）。 */
  private const val CERT = "702ec5db7b391964865458e3456b9b87348e3c33a499aafd2ac21a1680085d37"

  /** Widfull に伝える宛先。 */
  private const val URI = "content://dev.widfull.app.pause"

  /** 外す対象か。本物の Widfull が入っていて、その Accessibility が有効。 */
  fun enabled(context: Context): Boolean =
    ServiceList.contains(
      Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
      PACKAGE,
      SERVICE,
    ) && genuine(context)

  fun genuine(context: Context): Boolean = try {
    val pm = context.packageManager
    val signatures = if (Build.VERSION.SDK_INT >= 28) {
      pm.getPackageInfo(PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.let {
        if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory
      }
    } else {
      @Suppress("DEPRECATION")
      pm.getPackageInfo(PACKAGE, PackageManager.GET_SIGNATURES).signatures
    }
    signatures.orEmpty().any { signature ->
      MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) } == CERT
    }
  } catch (_: PackageManager.NameNotFoundException) {
    false
  }

  /**
   * 外した（`pause`）・戻した（`resume`）と伝える。Widfull が、外れている間の権限の不足を Pinohub に返さないように。
   * 相手のプロセスの起動を待つことがあるので、別のスレッドで呼ぶ。伝わらなくても、一時停止は変わらない。
   */
  fun tell(context: Context, method: String) {
    thread {
      try {
        context.contentResolver.call(Uri.parse(URI), method, null, null)
      } catch (e: Exception) {
        logDiagWarning("pause", "cannot tell widfull", e)
      }
    }
  }
}
