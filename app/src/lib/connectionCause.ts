// サーバーに接続できない原因の判定。Pinohub が返す状態と、サーバーの返事（返事の有無）から、画面に出す内容を決める。
// 利用者が直せるものは操作を、サーバーの管理者が直すものは問い合わせの文を出す。
import {
  ASK_ADMIN,
  blockedView,
  causeView,
  connectionPath,
  type ConnectionStop,
  type ConnectionView,
  type PinohubServer,
} from '@3pino/app-kit-web/pinohub';
import type { ApiError } from './api';

export type Cause = {
  view: ConnectionView;
  /** 一時的な失敗ではないと言える（長く待たずに出す） */
  sure: boolean;
};

export type CauseInput = {
  /** Pinohub の返事（まだ無い・Tauri の外では null） */
  server: PinohubServer | null;
  /** 直近の失敗。status が 0 なら、サーバーの返事が無い */
  error: ApiError;
  online: boolean;
  android: boolean;
};

export function causeOf({ server, error, online, android }: CauseInput): Cause {
  const at = (stop: ConnectionStop, state: string, unknownFrom?: ConnectionStop) =>
    connectionPath(stop, state, { android, unknownFrom });
  const admin = (title: string, state: string, sure = true): Cause => ({
    view: { title, detail: ASK_ADMIN, path: at(3, state) },
    sure,
  });

  if (server) {
    const blocked = blockedView(server, android);
    if (blocked) return { view: blocked, sure: !blocked.busy };
  }

  // サーバーが返事をしている
  if (error.status > 0) {
    const { status, reason } = error;
    if (reason === 'tailscale_unavailable' || reason === 'no_identify') {
      return admin('サーバーで利用者を確認できません', '利用者を確認できない');
    }
    if (reason === 'not_tailnet' || reason === 'host_not_allowed') {
      return {
        view: {
          title: '接続先が見つかりません',
          detail: 'アカウントとサーバーを確認してください',
          path: at(2, '見つからない'),
          action: 'Pinohub を開く',
        },
        sure: true,
      };
    }
    if (reason === 'unknown_device' || reason === 'tagged_device') {
      return admin('サーバーがこのデバイスを確認できません', 'デバイスを確認できない');
    }
    if (status === 401 || status === 403) return admin('サーバーの認証に失敗', '認証に失敗');
    // Offsave の無いサーバー（古い版など）
    if (status === 404) return admin('サーバーの更新が必要', '更新が必要');
    return admin('サーバーでエラー', 'エラー', false);
  }

  if (!online) {
    return {
      view: {
        title: 'オフライン',
        detail: android ? undefined : 'ネットワークに接続してください',
        path: at(0, 'オフライン'),
      },
      sure: true,
    };
  }
  if (server) {
    const known = causeView(server, android);
    if (known) return { view: known, sure: !known.busy };
  }
  // Pinohub はサーバーに接続しているのに、このアプリが届かない（Android: AdGuard や VPN の設定）
  if (android && server?.state === 'connected') {
    return {
      view: { title: 'Pinohub を経由していません', path: at(1, '経由していない'), action: 'Pinohub を開く' },
      sure: false,
    };
  }
  return {
    view: { title: 'サーバーに接続できません', detail: ASK_ADMIN, path: at(3, '応答なし', 1) },
    sure: false,
  };
}

/** 通知などの 1 文: 何が起きたか。2 行目は、誰が直すか */
export function causeText(view: ConnectionView): string {
  return view.detail ? `${view.title}。${view.detail}` : view.title;
}
