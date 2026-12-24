// サーバーの移転（offsave-server → 3pino Works Server）に合わせた、接続先の自動の書き換え。
// 前の形（`http://<ホスト>:8090`、パスなし）が保存されていれば、同じホストの `:8100/offsave` に移す。
// 新しい URL に実際につながったときだけ移す（つながらなければ前の URL のまま。前の待ち受けも、まだ動いている）。
// Android では、強制サービス（Kotlin）の接続先も同じく書き換える。
// 失敗したら、しばらく（RETRY_AFTER_MS）は試さない。

import {
  importLegacyConfigOnce,
  type LegacyValuePort,
} from '@3pino/app-kit-web/core/configFile';
import { getItem, setItem } from '@3pino/app-kit-web/core/storage';
import { isAndroid, native } from './native';
import { session, type Saved } from './session.svelte';
import { tauriStorageBackend, type StorageBackend } from './storageBackend';

const LEGACY_PORT = '8090';
const NEW_PORT = '8100';
const NEW_PATH = '/offsave';
const PROBE_TIMEOUT_MS = 4_000;
const RETRY_AFTER_MS = 6 * 60 * 60 * 1000;
export const FAILED_AT_LEGACY_KEY = 'offsave.serverMove.failedAt';
export const FAILED_AT_MARKER_KEY = `${FAILED_AT_LEGACY_KEY}.__migrated`;

const defaultLegacy: LegacyValuePort = {
  get: (key) => getItem(key),
  set: (key, value) => setItem(key, value),
};

function parsePositiveTimestamp(raw: string): number | undefined {
  const v = Number(raw);
  return Number.isFinite(v) && v > 0 ? v : undefined;
}

let cachedFailedAt: number | null = null;

export async function hydrateServerMoveState(
  backend: Pick<StorageBackend, 'readLocalState' | 'updateLocalState'> = tauriStorageBackend,
  legacy: LegacyValuePort = defaultLegacy,
): Promise<number | null> {
  try {
    const result = await importLegacyConfigOnce<number>({
      legacyKey: FAILED_AT_LEGACY_KEY,
      markerKey: FAILED_AT_MARKER_KEY,
      keepLegacy: true,
      legacy,
      parse: parsePositiveTimestamp,
      read: async () => {
        const state = await backend.readLocalState();
        if (!state || !('serverMoveFailedAt' in state)) {
          return { kind: 'absent' };
        }
        const v = state.serverMoveFailedAt;
        if (v === null) return { kind: 'tombstone' };
        if (typeof v === 'number' && Number.isFinite(v) && v > 0) {
          return { kind: 'value', value: v };
        }
        return { kind: 'absent' };
      },
      write: async (value) => {
        await backend.updateLocalState({ serverMoveFailedAt: value });
      },
    });
    cachedFailedAt = result.status === 'imported' || result.status === 'kept-file' ? result.value : null;
  } catch {
    try {
      const raw = legacy.get(FAILED_AT_LEGACY_KEY);
      cachedFailedAt = raw ? (parsePositiveTimestamp(raw) ?? null) : null;
    } catch {
      cachedFailedAt = null;
    }
  }
  return cachedFailedAt;
}

/** 前の形の URL なら、移転先の URL を返す。それ以外（パス付き・別のポート・不正な値）は null */
export function movedServerUrl(url: string): string | null {
  let parsed: URL;
  try {
    parsed = new URL(url);
  } catch {
    return null;
  }
  if (!/^https?:$/.test(parsed.protocol) || parsed.port !== LEGACY_PORT) return null;
  if (parsed.pathname !== '/' || parsed.search || parsed.hash || parsed.username || parsed.password) return null;
  parsed.port = NEW_PORT;
  return parsed.origin + NEW_PATH;
}

export type MoveDeps = {
  saved: () => Saved | null;
  /** 移転先に届くか（自分のユーザーが返れば届いた） */
  probe: (url: string, devUser: string | null) => Promise<void>;
  /** 強制サービスの接続先を書き換える（Android のときだけ） */
  configureNative: ((s: Saved) => Promise<void>) | null;
  save: (s: Saved) => void | Promise<void>;
  now: () => number;
  failedAt: () => number | null;
  setFailedAt: (ms: number | null) => void;
};

/** 保存済みの接続先が前の形なら、移転先へ書き換える。書き換えたら新しい URL を返す */
export async function moveLegacyServer(deps: MoveDeps = defaultDeps()): Promise<string | null> {
  const saved = deps.saved();
  const target = saved ? movedServerUrl(saved.serverUrl) : null;
  if (!saved || !target) return null;
  const failed = deps.failedAt();
  if (failed !== null && deps.now() - failed < RETRY_AFTER_MS) return null;
  const next: Saved = { ...saved, serverUrl: target };
  try {
    await deps.probe(target, saved.devUser);
    // 先にデバイス側を書き換える（失敗したら、画面の側も前の URL のまま。次の機会にやり直す）
    if (deps.configureNative) await deps.configureNative(next);
    await deps.save(next);
  } catch (e) {
    console.warn('[server-move] 新しいサーバーの URL へ移せませんでした。前の URL のまま使います', e);
    deps.setFailedAt(deps.now());
    return null;
  }
  deps.setFailedAt(null);
  console.info(`[server-move] 接続先を ${target} に移しました`);
  return target;
}

async function probe(url: string, devUser: string | null): Promise<void> {
  const res = await fetch(`${url}/api/me`, {
    headers: devUser ? { 'x-dev-user': devUser } : {},
    signal: AbortSignal.timeout(PROBE_TIMEOUT_MS),
  });
  if (!res.ok) throw new Error(`新しいサーバーが ${res.status} を返しました`);
}

function defaultDeps(): MoveDeps {
  return {
    saved: () => session.saved,
    probe,
    configureNative: isAndroid
      ? async (s) => {
          // 登録済みのデバイスのとき（token がある）だけ。ダッシュボードとして使う Android は無い
          if (!s.token) return;
          await native.configure({
            serverUrl: s.serverUrl,
            devUser: s.devUser,
            deviceId: s.deviceId,
            token: s.token,
            userId: s.userId,
            guardSettings: true,
          });
        }
      : null,
    save: (s) => session.save(s),
    now: () => Date.now(),
    failedAt: () => cachedFailedAt,
    setFailedAt: (ms) => {
      cachedFailedAt = ms;
      void tauriStorageBackend.updateLocalState({ serverMoveFailedAt: ms }).catch((e) => {
        console.warn('[server-move] failed to persist serverMoveFailedAt', e);
      });
    },
  };
}
