import { invokeNative } from '@3pino/app-kit-web/core/nativeInvoke';
import { isAndroid as detectAndroid } from '@3pino/app-kit-web/core/platform';
import type { AndroidSettingKind, GrayscaleState, InstalledApp, NativeStatus } from './types';

export const isAndroid = detectAndroid();

const call = <T>(cmd: string, args?: Record<string, unknown>) => invokeNative<T>('enforcer', cmd, args);

/** Android の強制サービス（Kotlin の enforcer プラグイン）。Android 以外では使えない。 */
export const native = {
  status: () => call<NativeStatus>('status'),
  configure: (a: {
    serverUrl: string;
    deviceId: string;
    token: string;
    userId: string;
    guardSettings: boolean;
  }) => call<NativeStatus>('configure', a),
  clear: () => call<NativeStatus>('clear'),
  openNotificationSettings: () => call<void>('open_notification_settings'),
  /** この Android の設定の項目へ直接飛ぶ（アプリ情報は経由しない）。開けたら true */
  openAndroidSetting: async (kind: AndroidSettingKind) => (await call<{ opened: boolean }>('open_android_setting', { kind })).opened,
  /** 「アプリ情報」を開いて案内された（「Android の設定」を開く）か。読むと消える */
  takeSettingsRequest: async () => (await call<{ requested: boolean }>('take_settings_request')).requested,
  installedApps: async () => (await call<{ apps: InstalledApp[] }>('installed_apps')).apps,
  /** アプリのアイコン（PNG の base64）。取れなければ空文字 */
  appIcon: async (pkg: string) => (await call<{ png: string }>('app_icon', { pkg })).png,
  grayscale: () => call<GrayscaleState>('grayscale'),
  setGrayscale: (on: boolean) => call<GrayscaleState>('set_grayscale', { on }),
  setGrayscaleApp: (pkg: string, color: boolean) => call<GrayscaleState>('set_grayscale_app', { pkg, color }),
  setGrayscaleBreak: (on: boolean) => call<GrayscaleState>('set_grayscale_break', { on }),
};
