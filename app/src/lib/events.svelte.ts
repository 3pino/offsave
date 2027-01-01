import {
  importLegacyConfigOnce,
  type LegacyValuePort,
} from '@3pino/app-kit-web/core/configFile';
import { getItem, setItem } from '@3pino/app-kit-web/core/storage';
import { isConnectionError } from './api';
import { removeOldEntry } from './oldEntries';
import { session } from './session.svelte';
import { tauriStorageBackend, type StorageBackend } from './storageBackend';
import type { OffsaveEvent } from './types';

export const SEEN_LEGACY_KEY = 'offsave.eventsSeenAt';
export const SEEN_MARKER_KEY = `${SEEN_LEGACY_KEY}.__migrated`;

const defaultLegacy: LegacyValuePort = {
  get: (key) => getItem(key),
  set: (key, value) => setItem(key, value),
};

function parseTimestamp(raw: string): number | undefined {
  const n = Number(raw);
  return Number.isFinite(n) && n >= 0 ? n : undefined;
}

export interface EventsDeps {
  backend: Pick<StorageBackend, 'readLocalState' | 'updateLocalState' | 'oldEntriesRemovable'>;
  legacy: LegacyValuePort;
}

function defaultDeps(): EventsDeps {
  return { backend: tauriStorageBackend, legacy: defaultLegacy };
}

/** Friend and own events. Polled even while the Alert tab is closed to show the unseen badge. */
export class Events {
  items = $state<OffsaveEvent[]>([]);
  error = $state('');
  private seenAt = $state(0);
  private timer: ReturnType<typeof setInterval> | null = null;
  private deps: EventsDeps;

  constructor(deps: EventsDeps = defaultDeps()) {
    this.deps = deps;
  }

  /** Number of unseen events created by other users */
  get unseen(): number {
    const me = session.saved?.userId;
    return this.items.filter((e) => e.at > this.seenAt && e.user.id !== me).length;
  }

  async hydrate(): Promise<void> {
    try {
      const result = await importLegacyConfigOnce<number>({
        legacyKey: SEEN_LEGACY_KEY,
        markerKey: SEEN_MARKER_KEY,
        keepLegacy: true,
        legacy: this.deps.legacy,
        parse: parseTimestamp,
        read: async () => {
          const state = await this.deps.backend.readLocalState();
          const v = state?.eventsSeenAt;
          if (typeof v === 'number' && Number.isFinite(v)) {
            return { kind: 'value', value: v };
          }
          return { kind: 'absent' };
        },
        write: async (value) => {
          await this.deps.backend.updateLocalState({ eventsSeenAt: value });
        },
      });
      if (result.status === 'imported' || result.status === 'kept-file') {
        this.seenAt = result.value;
      }
      if (result.status === 'kept-file') {
        await removeOldEntry(this.deps.backend, this.deps.legacy, SEEN_LEGACY_KEY);
      }
    } catch {
      try {
        const raw = this.deps.legacy.get(SEEN_LEGACY_KEY);
        const parsed = raw ? parseTimestamp(raw) : undefined;
        if (parsed !== undefined) this.seenAt = parsed;
      } catch {
        /* ignore storage read failure */
      }
    }
  }

  async refresh() {
    const api = session.api;
    if (!api) return;
    try {
      this.items = await api.events(100);
      this.error = '';
    } catch (e) {
      // 接続できないことは、接続の状態で表示する
      this.error = isConnectionError(e) ? '' : e instanceof Error ? e.message : String(e);
    }
  }

  markSeen() {
    const latest = this.items[0]?.at ?? Date.now();
    this.seenAt = Math.max(this.seenAt, latest);
    void this.deps.backend.updateLocalState({ eventsSeenAt: this.seenAt }).catch((e) => {
      console.warn('[events] failed to persist eventsSeenAt', e);
    });
  }

  start() {
    if (this.timer) return;
    void this.refresh();
    this.timer = setInterval(() => void this.refresh(), 10_000);
  }

  stop() {
    if (this.timer) clearInterval(this.timer);
    this.timer = null;
    this.items = [];
  }
}

export const events = new Events();
