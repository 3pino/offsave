// サーバーのアドレスは Pinohub が持つ。このアプリに、接続先の設定は無い。
import {
  blockedView,
  canConnect,
  watchPinohubServer,
  type PinohubServer,
  type PinohubWatch,
} from '@3pino/app-kit-web/pinohub';

declare module '@3pino/app-kit-web/pinohub' {
  // tauri-kit v0.19.0 から。古い Pinohub が答えない間は空
  interface PinohubServer {
    deviceId?: string;
    /** このデバイスの tailnet の名前 */
    deviceName?: string;
  }
}

/** Pinohub が持つサーバーのアドレスから、Offsave のサーバーのアドレスを作る */
export function offsaveAddress(server: string): string {
  return `${server.replace(/\/+$/, '')}/offsave`;
}

export class Pinohub {
  /** Pinohub の最後の返事（まだ無ければ null） */
  server = $state.raw<PinohubServer | null>(null);
  /** 接続してよいときの Offsave のサーバーのアドレス */
  readonly address = $derived(
    this.server && canConnect(this.server) && this.server.url ? offsaveAddress(this.server.url) : null,
  );
  /** 接続できない状態（未インストール・停止中・未設定など）の表示 */
  readonly blocked = $derived(this.server ? blockedView(this.server) : null);

  private watch: PinohubWatch | null = null;

  /** 起動時に 1 回呼ぶ。返り値で購読をやめる。Tauri の外では何も受け取らない */
  start(watch: typeof watchPinohubServer = watchPinohubServer): () => void {
    this.watch = watch((server) => (this.server = server));
    return () => {
      this.watch?.stop();
      this.watch = null;
    };
  }

  /** いま読み直す（サーバーに接続できないとき） */
  refresh(): void {
    void this.watch?.refresh();
  }

  /**
   * サーバーに送る先。Pinohub がアドレスを渡さない間（起動直後・停止中など）は、最後に使ったアドレス。
   * サーバーの設定が Pinohub から消された場合は、どこにも送らない（空）。
   */
  base(last: string): string {
    if (this.address) return this.address;
    return this.server?.phase === 'unset' ? '' : last;
  }
}

export const pinohub = new Pinohub();
