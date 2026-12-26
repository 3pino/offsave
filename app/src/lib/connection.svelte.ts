// サーバーに接続できない間の表示。一瞬の切れは何も出さない。内容が無い画面は中央に状態を出し（`shown`）、
// 使っている途中で切れたときは、15 秒でアプリ内の通知を 1 回出す。
import { isAndroid } from '@3pino/app-kit-web/core/platform';
import { CONNECTING, openPinohub, type ConnectionView, type PinohubServer } from '@3pino/app-kit-web/pinohub';
import { untrack } from 'svelte';
import type { ApiError } from './api';
import { causeOf, causeText } from './connectionCause';
import { pinohub } from './pinohub.svelte';
import { ui } from './ui.svelte';

/** この時間までは、何も出さない */
export const SHOW_MS = 1_500;
/** この時間で、原因を出し、通知する */
export const LONG_MS = 15_000;
/** この時間つながっていたら、次の切断は別のものとして数える（また通知する） */
export const STEADY_MS = 30_000;
const NOTICE_MS = 8_000;

export type ConnectionDeps = {
  server: () => PinohubServer | null;
  /** Pinohub の状態で接続できないときの表示 */
  blocked: () => ConnectionView | null;
  /** Pinohub の状態を読み直す */
  refresh: () => void;
  online: () => boolean;
  android: () => boolean;
  notify: (text: string, action: { label: string; run: () => void } | undefined) => number;
  dismiss: (id: number) => void;
};

export class Connection {
  private error = $state.raw<ApiError | null>(null);
  /** 切れてからの段階。接続中は null */
  private stage = $state<'brief' | 'short' | 'long' | null>(null);
  /** 一度でもサーバーとやり取りできた（以降の切断は、途中の切断） */
  private ready = false;
  private told = false;
  private notice: number | null = null;
  private timers: ReturnType<typeof setTimeout>[] = [];
  private steady: ReturnType<typeof setTimeout> | undefined;

  constructor(private deps: ConnectionDeps) {}

  /** サーバーとのやり取りの結果（[Api] が呼ぶ） */
  observe = (error: ApiError | null): void => {
    // 呼び出し元が $effect の中でも、ここで読む状態には依存させない
    untrack(() => {
      if (error) {
        if (!this.error) this.deps.refresh();
      } else {
        this.ready = true;
      }
      this.error = error;
      this.update();
    });
  };

  /** Pinohub の状態が変わったときにも呼ぶ */
  update(): void {
    const down = this.error !== null || this.deps.blocked() !== null;
    if (down && this.stage === null) this.lost();
    else if (!down && this.stage !== null) this.found();
  }

  /** 内容が無い画面の中央に出す状態。出すものが無ければ null */
  get shown(): ConnectionView | null {
    if (this.stage === null) return null;
    const blocked = this.deps.blocked();
    if (blocked) return blocked;
    if (this.stage === 'brief' || !this.error) return null;
    const cause = this.cause(this.error);
    // 確かと言えない原因は、15 秒までは「接続中」
    return cause.sure || this.stage === 'long' ? cause.view : CONNECTING;
  }

  private cause(error: ApiError) {
    const { server, online, android } = this.deps;
    return causeOf({ server: server(), error, online: online(), android: android() });
  }

  private lost(): void {
    clearTimeout(this.steady);
    this.stage = 'brief';
    this.timers = [
      setTimeout(() => (this.stage = 'short'), SHOW_MS),
      setTimeout(() => {
        this.stage = 'long';
        this.tell();
      }, LONG_MS),
    ];
  }

  private found(): void {
    this.stage = null;
    this.timers.forEach(clearTimeout);
    this.timers = [];
    if (this.notice !== null) this.deps.dismiss(this.notice);
    this.notice = null;
    this.steady = setTimeout(() => (this.told = false), STEADY_MS);
  }

  private tell(): void {
    if (this.told || !this.ready) return;
    const view = this.deps.blocked() ?? (this.error ? this.cause(this.error).view : null);
    // 待てば直るものは、通知しない
    if (!view || view.busy) return;
    this.told = true;
    this.notice = this.deps.notify(
      causeText(view),
      view.action ? { label: view.action, run: () => void openPinohub() } : undefined,
    );
  }
}

export const connection = new Connection({
  server: () => pinohub.server,
  blocked: () => pinohub.blocked,
  refresh: () => pinohub.refresh(),
  online: () => typeof navigator === 'undefined' || navigator.onLine !== false,
  android: isAndroid,
  notify: (text, action) => ui.toast(text, 'info', action, NOTICE_MS),
  dismiss: (id) => ui.shell.dismiss(id),
});
