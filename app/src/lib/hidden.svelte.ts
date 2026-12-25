import { getItem, setItem } from '@3pino/app-kit-web/core/storage';
import type { Api } from './api';
import { errorText } from './errors';
import { ui } from './ui.svelte';

/**
 * 「今日の利用」で、初めは隠すアプリ・サイト（設定の「非表示のアプリ」）。既定は無し。
 * 表示だけの設定で、記録・制限には関係しない。一覧はサーバーが 1 つだけ持ち、誰が見ても（誰の統計を見ても）同じ。
 * 隠したものも、「非表示アプリを表示」「続きを表示」で見られる。状態を取るたびに `sync` で入れる。
 */
const LEGACY_KEY = 'offsave.hiddenUsage';

/** サーバーが全員で 1 つだけ持つ一覧。すぐ画面に反映し、送ったあとはサーバーの応答に合わせる */
class SharedKeys {
  keys = $state.raw<string[]>([]);
  /** 変更の送信中は、古い状態で上書きしない */
  protected pending = 0;

  constructor(private readonly send: (api: Api, add: string[], remove: string[]) => Promise<string[]>) {}

  has = (key: string) => this.keys.includes(key);

  sync(keys: string[] | undefined) {
    if (this.pending > 0) return;
    this.keys = keys ?? [];
  }

  /** すぐ画面に反映し、サーバーへ送る。失敗したら元に戻してエラーを表示する */
  async change(api: Api, add: string[], remove: string[]) {
    const before = this.keys;
    this.keys = [...before.filter((k) => !remove.includes(k)), ...add.filter((k) => !before.includes(k))];
    this.pending++;
    try {
      this.keys = await this.send(api, add, remove);
    } catch (e) {
      this.keys = before;
      ui.toast(errorText(e), 'error');
    } finally {
      this.pending--;
    }
  }

}

class Hidden extends SharedKeys {
  /**
   * 以前は、このデバイスだけに持っていた。あれば、サーバーの一覧に足す（和集合）。
   * 送れたら、このデバイスの分は消す。送れなければ、残して次に試す。
   */
  async migrateLegacy(api: Api) {
    let local: string[] = [];
    try {
      const parsed: unknown = JSON.parse(getItem(LEGACY_KEY) ?? '[]');
      if (Array.isArray(parsed)) local = parsed.filter((k): k is string => typeof k === 'string');
    } catch {
      /* 壊れていたら、無いものとして捨てる */
    }
    if (local.length > 0) {
      try {
        const keys = await api.changeHidden(local, []);
        if (this.pending === 0) this.keys = keys;
      } catch {
        return;
      }
    }
    setItem(LEGACY_KEY, null);
  }
}

export const hidden = new Hidden((api, add, remove) => api.changeHidden(add, remove));

/**
 * 監視を一時停止するアプリ（決済アプリなど、Accessibility が有効だと使えないアプリ。設定の「一時停止するアプリ」）。
 * 一覧はサーバーが 1 つだけ持ち、全員に効く。誰でも足し・外しでき、変えると全員に通知される。
 */
export const pauseApps = new SharedKeys((api, add, remove) => api.changePauseApps(add, remove));
