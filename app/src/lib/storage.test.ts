import { describe, expect, it, vi } from 'vitest';
import {
  CONFIG_CHANGED_EVENT,
  CONFIG_ERROR_EVENT,
  type ConfigEventSource,
  type LegacyValuePort,
} from '@3pino/app-kit-web/core/configFile';
import { ApiError } from './api';
import {
  Events,
  SEEN_LEGACY_KEY,
  SEEN_MARKER_KEY,
} from './events.svelte';
import {
  Session,
  SESSION_LEGACY_KEY,
  SESSION_MARKER_KEY,
  unlinkDevice,
  type Saved,
} from './session.svelte';
import type { SettingsFile, SettingsPatch, SettingsReadResult, StorageBackend } from './storageBackend';
import {
  USAGE_PREFS_LEGACY_KEY,
  USAGE_PREFS_MARKER_KEY,
  UsagePrefs,
} from './usagePrefs.svelte';

function memoryLegacy(initial: Record<string, string> = {}): LegacyValuePort & { data: Map<string, string> } {
  const data = new Map<string, string>(Object.entries(initial));
  return {
    data,
    get: (key) => data.get(key) ?? null,
    set: (key, value) => {
      if (value === null) data.delete(key);
      else data.set(key, value);
    },
  };
}

function fakeEvents(): ConfigEventSource & {
  emit: (event: string, payload: unknown) => void;
} {
  const handlers = new Map<string, Array<(payload: unknown) => void>>();
  return {
    async listen(event, handler) {
      const list = handlers.get(event) ?? [];
      list.push(handler as (payload: unknown) => void);
      handlers.set(event, list);
      return () => {
        const cur = handlers.get(event) ?? [];
        handlers.set(
          event,
          cur.filter((fn) => fn !== (handler as (payload: unknown) => void)),
        );
      };
    },
    emit(event, payload) {
      for (const fn of handlers.get(event) ?? []) fn(payload);
    },
  };
}

const SAMPLE_SAVED: Saved = {
  serverUrl: 'http://100.1.2.3:8100/offsave',
  devUser: null,
  deviceId: 'dev-1',
  token: 'tok-abc',
  userId: 'user-1',
  userName: 'Alice',
  deviceName: 'Pixel',
};

function makeSessionBackend(initial: Saved | null = null) {
  let file: Saved | null = initial;
  const backend: Pick<StorageBackend, 'readSession' | 'writeSession' | 'clearSession' | 'oldEntriesRemovable'> = {
    oldEntriesRemovable: vi.fn(async () => true),
    readSession: vi.fn(async () => file),
    writeSession: vi.fn(async (s: Saved) => {
      file = s;
    }),
    clearSession: vi.fn(async () => {
      file = null;
    }),
  };
  return { backend, getFile: () => file, setFile: (s: Saved | null) => (file = s) };
}

function makeSettingsBackend(initial: SettingsFile | null = null, path = '/home/u/.3pino-works/offsave/settings.jsonc') {
  let file: SettingsFile | null = initial;
  let readError: string | null = null;
  const backend: Pick<StorageBackend, 'readSettings' | 'updateSettings' | 'oldEntriesRemovable'> = {
    oldEntriesRemovable: vi.fn(async () => true),
    readSettings: vi.fn(async (): Promise<SettingsReadResult> => ({
      path,
      value: readError ? null : file,
      error: readError,
    })),
    updateSettings: vi.fn(async (patch: SettingsPatch): Promise<SettingsReadResult> => {
      if (readError) return { path, value: null, error: readError };
      file = {
        schemaVersion: file?.schemaVersion ?? 1,
        showHidden: patch.showHidden ?? file?.showHidden ?? false,
        byRule: patch.byRule ?? file?.byRule ?? true,
        chart: patch.chart ?? file?.chart ?? 'day',
      };
      return { path, value: file, error: null };
    }),
  };
  return {
    backend,
    path,
    getFile: () => file,
    setFile: (next: SettingsFile | null) => {
      file = next;
    },
    setError: (err: string | null) => {
      readError = err;
    },
  };
}

function makeLocalStateBackend(initial: Record<string, unknown> | null = null) {
  let state: Record<string, unknown> | null = initial;
  const backend: Pick<StorageBackend, 'readLocalState' | 'updateLocalState' | 'oldEntriesRemovable'> = {
    oldEntriesRemovable: vi.fn(async () => true),
    readLocalState: vi.fn(async () => (state ? { ...state } : null)),
    updateLocalState: vi.fn(async (patch: Record<string, unknown>) => {
      state = { ...(state ?? {}), ...patch };
      return { ...state };
    }),
  };
  return { backend, getState: () => state };
}

describe('Session storage migration', () => {
  it('starts logged out on a fresh install without writing any file', async () => {
    const legacy = memoryLegacy();
    const { backend, getFile } = makeSessionBackend(null);
    const s = new Session({ backend, legacy });

    await s.hydrate();
    expect(s.ready).toBe(true);
    expect(s.saved).toBeNull();
    expect(s.error).toBe('');
    expect(getFile()).toBeNull();
    expect(backend.writeSession).not.toHaveBeenCalled();
  });

  it('migrates legacy session once, and on a later launch reads the file and removes the old entry', async () => {
    const legacy = memoryLegacy({ [SESSION_LEGACY_KEY]: JSON.stringify(SAMPLE_SAVED) });
    const { backend, getFile, setFile } = makeSessionBackend(null);

    const first = new Session({ backend, legacy });
    await first.hydrate();
    expect(first.ready).toBe(true);
    expect(first.saved).toEqual(SAMPLE_SAVED);
    expect(getFile()).toEqual(SAMPLE_SAVED);
    expect(legacy.get(SESSION_LEGACY_KEY)).toBe(JSON.stringify(SAMPLE_SAVED));
    expect(legacy.get(SESSION_MARKER_KEY)).toBe('1');

    // Second launch prefers file contents even if legacy localStorage has older data.
    const updated: Saved = { ...SAMPLE_SAVED, serverUrl: 'http://new:8100/offsave' };
    setFile(updated);
    const second = new Session({ backend, legacy });
    await second.hydrate();
    expect(second.saved).toEqual(updated);
    expect(backend.writeSession).toHaveBeenCalledTimes(1);
    expect(legacy.get(SESSION_LEGACY_KEY)).toBeNull();
    expect(legacy.get(SESSION_MARKER_KEY)).toBe('1');
  });

  it('keeps the old entries while a variable replaces the data folder', async () => {
    const legacy = memoryLegacy({
      [SESSION_LEGACY_KEY]: JSON.stringify(SAMPLE_SAVED),
      [USAGE_PREFS_LEGACY_KEY]: JSON.stringify({ showHidden: true }),
      [SEEN_LEGACY_KEY]: '1700000000000',
    });
    // The files are there, as after an earlier run which copied the entries into a test folder
    const session = makeSessionBackend(SAMPLE_SAVED).backend;
    const settings = makeSettingsBackend({ schemaVersion: 1, showHidden: false, byRule: true, chart: 'day' }).backend;
    const local = makeLocalStateBackend({ eventsSeenAt: 1 }).backend;
    for (const backend of [session, settings, local]) {
      vi.mocked(backend.oldEntriesRemovable).mockResolvedValue(false);
    }

    await new Session({ backend: session, legacy }).hydrate();
    await new UsagePrefs({ backend: settings, legacy, isAndroid: true, onError: vi.fn() }).hydrate();
    await new Events({ backend: local, legacy }).hydrate();

    expect(legacy.get(SESSION_LEGACY_KEY)).not.toBeNull();
    expect(legacy.get(USAGE_PREFS_LEGACY_KEY)).not.toBeNull();
    expect(legacy.get(SEEN_LEGACY_KEY)).not.toBeNull();
  });

  it('keeps the user logged in via legacy fallback when migration write fails', async () => {
    const legacy = memoryLegacy({ [SESSION_LEGACY_KEY]: JSON.stringify(SAMPLE_SAVED) });
    const { backend } = makeSessionBackend(null);
    vi.mocked(backend.writeSession).mockRejectedValueOnce(new Error('disk full'));

    const s = new Session({ backend, legacy });
    await s.hydrate();
    expect(s.ready).toBe(true);
    expect(s.saved).toEqual(SAMPLE_SAVED);
    expect(s.error).toBe('接続情報を移行できませんでした');
    expect(legacy.get(SESSION_MARKER_KEY)).toBeNull();
    expect(legacy.get(SESSION_LEGACY_KEY)).toBe(JSON.stringify(SAMPLE_SAVED));
  });

  it('keeps the user logged in via legacy fallback when reading secrets/session.json fails', async () => {
    const legacy = memoryLegacy({ [SESSION_LEGACY_KEY]: JSON.stringify(SAMPLE_SAVED) });
    const { backend } = makeSessionBackend(null);
    vi.mocked(backend.readSession).mockRejectedValueOnce(new Error('session file is invalid JSON'));

    const s = new Session({ backend, legacy });
    await s.hydrate();
    expect(s.ready).toBe(true);
    expect(s.saved).toEqual(SAMPLE_SAVED);
    expect(s.error).toBe('接続情報を読み込めませんでした');
    expect(backend.writeSession).not.toHaveBeenCalled();
    expect(legacy.get(SESSION_LEGACY_KEY)).not.toBeNull();
  });

  it('clears localStorage, secret file, and stays logged out on next launch', async () => {
    const legacy = memoryLegacy({ [SESSION_LEGACY_KEY]: JSON.stringify(SAMPLE_SAVED) });
    const { backend, getFile } = makeSessionBackend(SAMPLE_SAVED);
    const s = new Session({ backend, legacy });
    await s.hydrate();

    await s.clear();
    expect(s.saved).toBeNull();
    expect(getFile()).toBeNull();
    expect(legacy.get(SESSION_LEGACY_KEY)).toBeNull();
    expect(legacy.get(SESSION_MARKER_KEY)).toBe('1');
    expect(backend.clearSession).toHaveBeenCalledTimes(1);

    // Even if a stale legacy entry reappeared, the marker prevents resurrecting the old token.
    legacy.set(SESSION_LEGACY_KEY, JSON.stringify(SAMPLE_SAVED));
    const next = new Session({ backend, legacy });
    await next.hydrate();
    expect(next.saved).toBeNull();
  });

  it('saves new login session and sets migration marker', async () => {
    const legacy = memoryLegacy();
    const { backend, getFile } = makeSessionBackend(null);
    const s = new Session({ backend, legacy });

    await s.save(SAMPLE_SAVED);
    expect(s.saved).toEqual(SAMPLE_SAVED);
    expect(getFile()).toEqual(SAMPLE_SAVED);
    expect(legacy.get(SESSION_MARKER_KEY)).toBe('1');
  });

  it('surfaces short Japanese errors when saving or clearing fails', async () => {
    const legacy = memoryLegacy();
    const { backend } = makeSessionBackend(null);
    vi.mocked(backend.writeSession).mockRejectedValueOnce(new Error('failed to write session file (permission denied)'));
    vi.mocked(backend.clearSession).mockRejectedValueOnce(new Error('failed to remove secret file (permission denied)'));
    const s = new Session({ backend, legacy });

    await expect(s.save(SAMPLE_SAVED)).rejects.toThrow('接続情報を保存できませんでした');
    await expect(s.clear()).rejects.toThrow('接続情報を削除できませんでした');
  });
});

describe('unlinkDevice', () => {
  it('continues clearing local state when the device was already deleted (404)', async () => {
    const removeDevice = vi.fn(async () => {
      throw new ApiError(404, 'デバイスがありません');
    });
    const clearNative = vi.fn(async () => {});
    const clearSession = vi.fn(async () => {});

    const currentUserId = async () => 'user-1';
    await unlinkDevice({ deviceId: 'dev-1', userId: 'user-1', currentUserId, removeDevice, clearNative, clearSession });
    expect(removeDevice).toHaveBeenCalledWith('dev-1');
    expect(clearNative).toHaveBeenCalledTimes(1);
    expect(clearSession).toHaveBeenCalledTimes(1);
  });

  it('aborts without clearing local state on network errors or non-404 API errors', async () => {
    const clearNative = vi.fn(async () => {});
    const clearSession = vi.fn(async () => {});

    const current = { userId: 'user-1', currentUserId: async () => 'user-1' };

    await expect(
      unlinkDevice({
        deviceId: 'dev-1',
        ...current,
        removeDevice: vi.fn(async () => {
          throw new ApiError(0, 'サーバーに接続できません');
        }),
        clearNative,
        clearSession,
      }),
    ).rejects.toThrow('サーバーに接続できません');

    await expect(
      unlinkDevice({
        deviceId: 'dev-1',
        ...current,
        removeDevice: vi.fn(async () => {
          throw new ApiError(401, 'unauthorized');
        }),
        clearNative,
        clearSession,
      }),
    ).rejects.toThrow('unauthorized');

    expect(clearNative).not.toHaveBeenCalled();
    expect(clearSession).not.toHaveBeenCalled();
  });

  it('does not unlink on a server the device is not registered with', async () => {
    const removeDevice = vi.fn(async () => {
      throw new ApiError(404, 'デバイスがありません');
    });
    const clearNative = vi.fn(async () => {});
    const clearSession = vi.fn(async () => {});

    await expect(
      unlinkDevice({
        deviceId: 'dev-1',
        userId: 'user-1',
        currentUserId: async () => 'someone-else',
        removeDevice,
        clearNative,
        clearSession,
      }),
    ).rejects.toThrow('解除できません');

    expect(removeDevice).not.toHaveBeenCalled();
    expect(clearNative).not.toHaveBeenCalled();
    expect(clearSession).not.toHaveBeenCalled();
  });
});

describe('UsagePrefs settings.jsonc storage and watch', () => {
  it('migrates legacy usagePrefs once and reads from file on second launch', async () => {
    const legacy = memoryLegacy({
      [USAGE_PREFS_LEGACY_KEY]: JSON.stringify({ showHidden: true, byRule: false, chart: 'hour' }),
    });
    const store = makeSettingsBackend(null);
    const onError = vi.fn();
    const events = fakeEvents();

    const first = new UsagePrefs({ backend: store.backend, legacy, isAndroid: false, events, onError, delayMs: 10 });
    await first.hydrate();
    expect(first.showHidden).toBe(true);
    expect(first.byRule).toBe(false);
    expect(first.chart).toBe('hour');
    expect(store.getFile()).toEqual({ schemaVersion: 1, showHidden: true, byRule: false, chart: 'hour' });
    expect(legacy.get(USAGE_PREFS_MARKER_KEY)).toBe('1');
    expect(legacy.get(USAGE_PREFS_LEGACY_KEY)).not.toBeNull();
    first.stop();

    store.setFile({ schemaVersion: 1, showHidden: false, byRule: true, chart: 'day' });
    const second = new UsagePrefs({ backend: store.backend, legacy, isAndroid: false, events, onError, delayMs: 10 });
    await second.hydrate();
    expect(second.showHidden).toBe(false);
    expect(second.byRule).toBe(true);
    expect(second.chart).toBe('day');
    expect(store.backend.updateSettings).toHaveBeenCalledTimes(1);
    expect(legacy.get(USAGE_PREFS_LEGACY_KEY)).toBeNull();
    second.stop();
  });

  it('does not overwrite corrupt settings.jsonc and recovers when fixed externally', async () => {
    const legacy = memoryLegacy({
      [USAGE_PREFS_LEGACY_KEY]: JSON.stringify({ showHidden: true, byRule: false, chart: 'hour' }),
    });
    const store = makeSettingsBackend(null);
    store.setError('failed to parse settings.jsonc: syntax error');
    const onError = vi.fn();
    const events = fakeEvents();

    const prefs = new UsagePrefs({ backend: store.backend, legacy, isAndroid: false, events, onError, delayMs: 10 });
    await prefs.hydrate();
    expect(store.backend.updateSettings).not.toHaveBeenCalled();
    expect(legacy.get(USAGE_PREFS_MARKER_KEY)).toBeNull();
    expect(prefs.error).toContain('syntax error');
    expect(onError).toHaveBeenCalledWith('設定ファイルを読み込めませんでした');

    // External fix triggers watcher event and clears error without restart.
    events.emit(CONFIG_CHANGED_EVENT, {
      path: store.path,
      revision: 1,
      value: { schemaVersion: 1, showHidden: true, byRule: true, chart: 'hour' },
    });
    expect(prefs.error).toBe('');
    expect(prefs.showHidden).toBe(true);
    expect(prefs.chart).toBe('hour');

    // Subsequent invalid edit keeps previous valid values and reports error.
    events.emit(CONFIG_ERROR_EVENT, { path: store.path, message: 'broken json' });
    expect(prefs.error).toBe('broken json');
    expect(prefs.showHidden).toBe(true);
    expect(onError).toHaveBeenCalledTimes(2);
    prefs.stop();
  });

  it('merges rapid writes, flushes cleanly, and cancels queued writes on external edit', async () => {
    const legacy = memoryLegacy();
    const store = makeSettingsBackend({ schemaVersion: 1, showHidden: false, byRule: true, chart: 'day' });
    const onError = vi.fn();
    const events = fakeEvents();

    const prefs = new UsagePrefs({ backend: store.backend, legacy, isAndroid: false, events, onError, delayMs: 50 });
    await prefs.hydrate();

    prefs.showHidden = true;
    prefs.chart = 'hour';
    await prefs.flush();
    expect(store.backend.updateSettings).toHaveBeenCalledTimes(1);
    expect(store.backend.updateSettings).toHaveBeenCalledWith({ showHidden: true, chart: 'hour' });

    // Queued write is cancelled when an external edit arrives first.
    prefs.byRule = false;
    events.emit(CONFIG_CHANGED_EVENT, {
      path: store.path,
      revision: 2,
      value: { schemaVersion: 1, showHidden: false, byRule: true, chart: 'day' },
    });
    await prefs.flush();
    expect(store.backend.updateSettings).toHaveBeenCalledTimes(1);
    expect(prefs.byRule).toBe(true);
    expect(prefs.showHidden).toBe(false);
    prefs.stop();
  });

  it('leaves settings.jsonc untouched on fresh install with no legacy data', async () => {
    const legacy = memoryLegacy();
    const store = makeSettingsBackend(null);
    const prefs = new UsagePrefs({ backend: store.backend, legacy, isAndroid: true, onError: vi.fn() });
    await prefs.hydrate();
    expect(store.getFile()).toBeNull();
    expect(store.backend.updateSettings).not.toHaveBeenCalled();
    expect(prefs.showHidden).toBe(false);
    expect(prefs.byRule).toBe(true);
    expect(prefs.chart).toBe('day');
    prefs.stop();
  });
});

describe('local/state.json migration', () => {
  it('migrates eventsSeenAt once, and removes the old entry on a later launch', async () => {
    const legacy = memoryLegacy({ [SEEN_LEGACY_KEY]: '1700000000000' });
    const { backend, getState } = makeLocalStateBackend(null);
    const ev = new Events({ backend, legacy });

    await ev.hydrate();
    expect(getState()).toEqual({ eventsSeenAt: 1700000000000 });
    expect(legacy.get(SEEN_MARKER_KEY)).toBe('1');
    expect(legacy.get(SEEN_LEGACY_KEY)).toBe('1700000000000');

    await new Events({ backend, legacy }).hydrate();
    expect(legacy.get(SEEN_LEGACY_KEY)).toBeNull();
  });
});
