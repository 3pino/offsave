import {
  importLegacyConfigOnce,
  type LegacyValuePort,
} from '@3pino/app-kit-web/core/configFile';
import { getItem, setItem } from '@3pino/app-kit-web/core/storage';
import { Api, ApiError } from './api';
import { connection } from './connection.svelte';
import { removeOldEntry } from './oldEntries';
import { pinohub } from './pinohub.svelte';
import { tauriStorageBackend, type StorageBackend } from './storageBackend';

/** Connection and device credentials for this device (persisted in `secrets/session.json`). */
export interface Saved {
  /** The server address last used. Pinohub decides where to connect; this is the fallback while it gives none. */
  serverUrl: string;
  devUser: string | null;
  deviceId: string;
  token: string;
  userId: string;
  userName: string;
  deviceName: string;
}

export const SESSION_LEGACY_KEY = 'offsave.session';
export const SESSION_MARKER_KEY = `${SESSION_LEGACY_KEY}.__migrated`;

const defaultLegacy: LegacyValuePort = {
  get: (key) => getItem(key),
  set: (key, value) => setItem(key, value),
};

export function parseSaved(raw: string): Saved | undefined {
  try {
    const p = JSON.parse(raw) as Partial<Saved> | null;
    if (!p || typeof p !== 'object') return undefined;
    if (
      typeof p.serverUrl !== 'string' ||
      typeof p.deviceId !== 'string' ||
      typeof p.token !== 'string' ||
      typeof p.userId !== 'string' ||
      typeof p.userName !== 'string' ||
      typeof p.deviceName !== 'string'
    ) {
      return undefined;
    }
    const devUser = typeof p.devUser === 'string' ? p.devUser : null;
    return {
      serverUrl: p.serverUrl,
      devUser,
      deviceId: p.deviceId,
      token: p.token,
      userId: p.userId,
      userName: p.userName,
      deviceName: p.deviceName,
    };
  } catch {
    return undefined;
  }
}

export interface UnlinkDeps {
  deviceId: string;
  /** The account this device is registered with, and the account of the server connected now. */
  userId: string;
  currentUserId: () => Promise<string>;
  removeDevice: (id: string) => Promise<unknown>;
  clearNative: (() => Promise<unknown>) | null;
  clearSession: () => Promise<void>;
}

/**
 * Unlinks this device from the server and clears local credentials.
 * HTTP 404 means the device was already deleted remotely, so continue local cleanup.
 * Network and other errors abort before clearing local state.
 * A server the device is not registered with (Pinohub's server was changed) also answers that the
 * device does not exist, so unlinking there aborts: the restrictions must not end silently.
 */
export async function unlinkDevice(deps: UnlinkDeps): Promise<void> {
  if (deps.deviceId) {
    if ((await deps.currentUserId()) !== deps.userId) {
      throw new Error('登録したサーバーではないため、解除できません');
    }
    try {
      await deps.removeDevice(deps.deviceId);
    } catch (e) {
      if (!(e instanceof ApiError && e.status === 404)) throw e;
    }
  }
  if (deps.clearNative) await deps.clearNative();
  await deps.clearSession();
}

export interface SessionDeps {
  backend: Pick<StorageBackend, 'readSession' | 'writeSession' | 'clearSession' | 'oldEntriesRemovable'>;
  legacy: LegacyValuePort;
}

function defaultDeps(): SessionDeps {
  return { backend: tauriStorageBackend, legacy: defaultLegacy };
}

function loadLegacy(legacy: LegacyValuePort): Saved | null {
  try {
    const raw = legacy.get(SESSION_LEGACY_KEY);
    return raw ? (parseSaved(raw) ?? null) : null;
  } catch {
    return null;
  }
}

export class Session {
  saved = $state<Saved | null>(null);
  ready = $state(false);
  error = $state('');
  private deps: SessionDeps;

  constructor(deps: SessionDeps = defaultDeps()) {
    this.deps = deps;
  }

  get api(): Api | null {
    return this.saved ? new Api(pinohub.base(this.saved.serverUrl), this.saved.devUser, connection.observe) : null;
  }

  /**
   * Loads the session from `secrets/session.json`, importing once from `localStorage` if needed. A later load,
   * which finds the file, removes the `localStorage` entry. On any migration or read failure, keeps using the
   * legacy `localStorage` session so updates never log the user out.
   */
  async hydrate(): Promise<void> {
    let migrating = false;
    try {
      const result = await importLegacyConfigOnce<Saved>({
        legacyKey: SESSION_LEGACY_KEY,
        markerKey: SESSION_MARKER_KEY,
        keepLegacy: true,
        legacy: this.deps.legacy,
        parse: parseSaved,
        read: async () => {
          const existing = await this.deps.backend.readSession();
          return existing ? { kind: 'value', value: existing } : { kind: 'absent' };
        },
        write: (value) => {
          migrating = true;
          return this.deps.backend.writeSession(value);
        },
      });
      if (result.status === 'imported' || result.status === 'kept-file') {
        this.saved = result.value;
      } else {
        this.saved = null;
      }
      this.error = '';
      if (result.status === 'kept-file') {
        await removeOldEntry(this.deps.backend, this.deps.legacy, SESSION_LEGACY_KEY);
      }
    } catch (e) {
      console.warn('[session] failed to hydrate session', e);
      this.saved = loadLegacy(this.deps.legacy);
      this.error = migrating ? '接続情報を移行できませんでした' : '接続情報を読み込めませんでした';
    } finally {
      this.ready = true;
    }
  }

  async save(s: Saved): Promise<void> {
    try {
      await this.deps.backend.writeSession(s);
    } catch (e) {
      console.warn('[session] failed to save session', e);
      throw new Error('接続情報を保存できませんでした');
    }
    try {
      this.deps.legacy.set(SESSION_MARKER_KEY, '1');
    } catch {
      // File write succeeded; marker failure must not fail saving the session.
    }
    this.saved = s;
    this.error = '';
    this.ready = true;
  }

  /** Clears session from memory, `localStorage`, `secrets/session.json`, and migration backups. */
  async clear(): Promise<void> {
    try {
      this.deps.legacy.set(SESSION_LEGACY_KEY, null);
    } catch {
      // Still attempt to clear the secret file on disk.
    }
    try {
      this.deps.legacy.set(SESSION_MARKER_KEY, '1');
    } catch {
      // Ignore marker persistence errors on logout.
    }
    this.saved = null;
    this.ready = true;
    try {
      await this.deps.backend.clearSession();
    } catch (e) {
      console.warn('[session] failed to clear session', e);
      throw new Error('接続情報を削除できませんでした');
    }
    this.error = '';
  }
}

export const session = new Session();
