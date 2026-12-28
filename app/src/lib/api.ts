import type {
  DeviceInfo,
  Friend,
  OffsaveEvent,
  Override,
  Rule,
  RuleInput,
  PageUsage,
  UsageHistory,
  User,
  UserSettings,
  UserStatus,
} from './types';

export class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
    /** サーバーが断った理由（`not_tailnet` など）。`no_route` は、そのアドレスに Offsave が無い */
    public reason: string | null = null,
  ) {
    super(message);
  }
}

/** 接続できないことによる失敗（サーバーまで届かない、サーバー側の問題）。画面の接続の状態で表示する */
export function isConnectionError(e: unknown): e is ApiError {
  if (!(e instanceof ApiError)) return false;
  const { status, reason } = e;
  if (status === 0 || status === 401 || status >= 500) return true;
  return (status === 403 && reason !== null) || (status === 404 && reason === 'no_route');
}

/** 1 回のやり取りの結果を受け取る。接続の失敗ならそのエラー、サーバーとやり取りできたら null */
export type Observe = (error: ApiError | null) => void;

const UNREACHABLE = 'サーバーに接続できません';

/** サーバーの REST（/api）。認証は Tailscale が行うので、ヘッダーは付けない（開発モードのときだけ X-Dev-User）。 */
export class Api {
  constructor(
    public base: string,
    public devUser: string | null = null,
    private observe: Observe = () => {},
  ) {
    this.base = base.trim().replace(/\/+$/, '');
  }

  private fail(error: ApiError): ApiError {
    this.observe(isConnectionError(error) ? error : null);
    return error;
  }

  private async req<T>(method: string, path: string, body?: unknown): Promise<T> {
    const headers: Record<string, string> = {};
    if (body !== undefined) headers['content-type'] = 'application/json';
    if (this.devUser) headers['x-dev-user'] = this.devUser;
    let res: Response;
    try {
      // 送信先が無い（Pinohub のサーバーが未設定）場合は送らない
      if (!this.base) throw await Promise.resolve(new Error('no server'));
      res = await fetch(`${this.base}/api${path}`, {
        method,
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
      });
    } catch {
      throw this.fail(new ApiError(0, UNREACHABLE));
    }
    const text = await res.text();
    let json: unknown = null;
    try {
      json = text ? JSON.parse(text) : null;
    } catch {
      /* 本文が JSON でない */
    }
    if (!res.ok) {
      const info = json as { code?: string; message?: string; reason?: string } | null;
      const message = info?.message ?? `HTTP ${res.status}`;
      // このアプリのサーバーのエラーには `code` がある。無い 404 は、Offsave の無いサーバー
      const reason = info?.reason ?? (res.status === 404 && !info?.code ? 'no_route' : null);
      throw this.fail(new ApiError(res.status, message, reason));
    }
    this.observe(null);
    return json as T;
  }

  me = () => this.req<{ user: User; settings: UserSettings }>('GET', '/me');
  updateSettings = (s: UserSettings) => this.req<UserSettings>('PUT', '/me/settings', s);

  friends = () => this.req<Friend[]>('GET', '/friends');
  /** 友達にできる人（offsave を使っていて、まだ友達でも申請中でもない人） */
  people = () => this.req<User[]>('GET', '/people');
  requestFriend = (login_name: string) => this.req<Friend>('POST', '/friends', { login_name });
  acceptFriend = (id: string) => this.req<Friend>('POST', `/friends/${id}/accept`, {});
  removeFriend = (id: string) => this.req<{ ok: boolean }>('DELETE', `/friends/${id}`);

  /** `pinohubDevice`: このデバイスの Pinohub の ID（分かれば）。サーバーが、tailnet の今の名前を引くのに使う */
  registerDevice = (name: string, platform: string, pinohubDevice?: string) =>
    this.req<{ device: DeviceInfo; token: string }>('POST', '/devices', {
      name,
      platform,
      pinohub_device: pinohubDevice || undefined,
    });
  /** このデバイスの登録の名前を変える */
  renameDevice = (id: string, name: string) => this.req<{ ok: boolean }>('PUT', `/devices/${id}/name`, { name });
  removeDevice = (id: string) => this.req<{ ok: boolean }>('DELETE', `/devices/${id}`);

  status = (userId: string) => this.req<UserStatus>('GET', `/users/${userId}/status`);
  /** 利用の履歴。`from`（論理日）から `days` 日ぶん。`hourly` なら、`from` の 1 日を 1 時間ごと（24 個） */
  /** サイト（`domain:…`）で見ていたページ（題名ごとの秒数）。`hour` を渡すと、その時間帯だけ */
  pages = (userId: string, key: string, date: string, hour: number | null) =>
    this.req<PageUsage[]>(
      'GET',
      `/users/${userId}/pages?key=${encodeURIComponent(key)}&date=${date}${hour === null ? '' : `&hour=${hour}`}`,
    );
  usage = (userId: string, from: string, days = 7, hourly = false) =>
    this.req<UsageHistory>('GET', `/users/${userId}/usage?from=${from}&days=${days}${hourly ? '&hourly=true' : ''}`);
  createRule = (userId: string, rule: RuleInput) => this.req<Rule>('POST', `/users/${userId}/rules`, rule);
  updateRule = (id: string, rule: RuleInput) => this.req<Rule>('PUT', `/rules/${id}`, rule);
  deleteRule = (id: string) => this.req<{ ok: boolean }>('DELETE', `/rules/${id}`);
  createOverride = (userId: string, date: string, rule_id: string | null) =>
    this.req<Override>('POST', `/users/${userId}/overrides`, { date, rule_id });
  /** 監視を一時停止するアプリ（決済アプリなど）を、足す・外す。一覧は全員で 1 つ。誰でも変えられ、全員に通知される。変えたあとの一覧を返す */
  changePauseApps = (add: string[], remove: string[]) => this.req<string[]>('POST', '/pause-apps', { add, remove });
  /** 「今日の利用」で初めは隠すものを、足す（すでにあるものはそのまま）・外す。一覧は全員で 1 つ。変えたあとの一覧を返す */
  changeHidden = (add: string[], remove: string[]) => this.req<string[]>('POST', '/hidden', { add, remove });
  deleteOverride = (id: string) => this.req<{ ok: boolean }>('DELETE', `/overrides/${id}`);

  events = (limit = 50) => this.req<OffsaveEvent[]>('GET', `/events?limit=${limit}`);

  /** アイコン（アプリは、デバイスが送ったもの。サイトは、サーバーが取ったファビコン）。無ければ null */
  async icon(key: string): Promise<Blob | null> {
    const headers: Record<string, string> = {};
    if (this.devUser) headers['x-dev-user'] = this.devUser;
    try {
      const res = await fetch(`${this.base}/api/icons?key=${encodeURIComponent(key)}`, { headers });
      return res.ok ? await res.blob() : null;
    } catch {
      return null;
    }
  }
}
