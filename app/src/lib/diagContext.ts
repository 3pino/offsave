import type { NativeStatus } from './types';

/**
 * Strips userinfo, query parameters, and fragments from a server URL so
 * diagnostic context never includes credentials or tokens.
 */
export function sanitizeServerUrl(raw: string): string {
  const trimmed = raw.trim();
  if (!trimmed) return '';
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return '';
    const path = parsed.pathname === '/' ? '' : parsed.pathname;
    return `${parsed.protocol}//${parsed.host}${path}`;
  } catch {
    return '';
  }
}

export interface DiagContextInput {
  isAndroid: boolean;
  serverUrl: string | null;
  /** Pinohub の状態（`PinohubServer.phase`。まだ無ければ null） */
  pinohub: string | null;
  hasSession: boolean;
  sessionError: string;
  usagePrefsError: string;
  protectionIncomplete: boolean;
  ns: NativeStatus | null;
}

export function buildDiagContext(input: DiagContextInput): [string, string][] {
  const entries: [string, string][] = [
    ['プラットフォーム', input.isAndroid ? 'android' : 'desktop'],
    ['ログイン', input.hasSession ? 'あり' : 'なし'],
  ];
  const server = input.serverUrl ? sanitizeServerUrl(input.serverUrl) : '';
  if (server) entries.push(['接続先', server]);
  if (input.pinohub) entries.push(['Pinohub', input.pinohub]);
  entries.push(
    ['接続情報エラー', input.sessionError ? 'あり' : 'なし'],
    ['設定エラー', input.usagePrefsError ? 'あり' : 'なし'],
  );
  const ns = input.ns;
  if (ns) {
    entries.push(
      ['監視', input.protectionIncomplete ? '要対応' : '正常'],
      ['監視停止の通知', ns.serviceRunning ? '表示中' : 'なし'],
      ['接続', String(ns.connected)],
    );
    entries.push(
      ['登録が必要', String(ns.rejected)],
      ['ユーザー補助', String(ns.accessibility)],
      ['デバイス管理者', String(ns.deviceAdmin)],
      ['電池の最適化', ns.batteryUnrestricted ? '対象外' : '制限あり'],
      ['通知', String(ns.notifications)],
      ['設定の書き込み', String(ns.canWriteSecure)],
      ['使用状況アクセス', String(ns.usageAccess)],
      ['一時停止中', String(ns.paused)],
      ['一時停止対象数', String(ns.pauseApps)],
      ['ルール数', String(ns.ruleCount)],
    );
    if (ns.lastError) entries.push(['直近エラー', ns.lastError]);
  }
  return entries;
}
