import {
  createDebouncedWriter,
  importLegacyConfigOnce,
  subscribeConfigFile,
  type ConfigEventSource,
  type DebouncedWriter,
  type LegacyValuePort,
} from '@3pino/app-kit-web/core/configFile';
import { getItem, setItem } from '@3pino/app-kit-web/core/storage';
import { errorText } from './errors';
import { isAndroid } from './native';
import { removeOldEntry } from './oldEntries';
import {
  tauriStorageBackend,
  type ChartMode,
  type SettingsFile,
  type SettingsPatch,
  type StorageBackend,
} from './storageBackend';
import { ui } from './ui.svelte';

export type { ChartMode };

/**
 * Display-only usage preferences (stored in `<app>/settings.jsonc`).
 * - showHidden: include hidden apps in the list and totals (default: false)
 * - byRule: group rows by rule (default: true)
 * - chart: bar chart granularity (`day` or `hour`, default: `day`)
 */
export const USAGE_PREFS_LEGACY_KEY = 'offsave.usagePrefs';
export const USAGE_PREFS_MARKER_KEY = `${USAGE_PREFS_LEGACY_KEY}.__migrated`;
export const SETTINGS_SCHEMA_VERSION = 1;

interface Stored {
  showHidden: boolean;
  byRule: boolean;
  chart: ChartMode;
}

const DEFAULTS: Stored = { showHidden: false, byRule: true, chart: 'day' };

const defaultLegacy: LegacyValuePort = {
  get: (key) => getItem(key),
  set: (key, value) => setItem(key, value),
};

export function parseLegacyUsagePrefs(raw: string): SettingsFile | undefined {
  try {
    const p = JSON.parse(raw) as Partial<Stored> | null;
    if (!p || typeof p !== 'object') return undefined;
    return {
      schemaVersion: SETTINGS_SCHEMA_VERSION,
      showHidden: typeof p.showHidden === 'boolean' ? p.showHidden : DEFAULTS.showHidden,
      byRule: typeof p.byRule === 'boolean' ? p.byRule : DEFAULTS.byRule,
      chart: p.chart === 'hour' ? 'hour' : 'day',
    };
  } catch {
    return undefined;
  }
}

function normalizeSettings(file: SettingsFile): Stored {
  return {
    showHidden: typeof file.showHidden === 'boolean' ? file.showHidden : DEFAULTS.showHidden,
    byRule: typeof file.byRule === 'boolean' ? file.byRule : DEFAULTS.byRule,
    chart: file.chart === 'hour' ? 'hour' : 'day',
  };
}

export interface UsagePrefsDeps {
  backend: Pick<StorageBackend, 'readSettings' | 'updateSettings' | 'oldEntriesRemovable'>;
  legacy: LegacyValuePort;
  isAndroid: boolean;
  events?: ConfigEventSource;
  onError: (message: string) => void;
  delayMs?: number;
}

function defaultDeps(): UsagePrefsDeps {
  return {
    backend: tauriStorageBackend,
    legacy: defaultLegacy,
    isAndroid,
    onError: (message) => ui.toast(message, 'error'),
  };
}

export class UsagePrefs {
  private v = $state<Stored>({ ...DEFAULTS });
  error = $state('');
  private deps: UsagePrefsDeps;
  private writer: DebouncedWriter<SettingsPatch>;
  private filePath: string | null = null;
  private unlisten: (() => void) | null = null;
  private visHandler: (() => void) | null = null;

  constructor(deps: UsagePrefsDeps = defaultDeps()) {
    this.deps = deps;
    this.writer = createDebouncedWriter<SettingsPatch>({
      delayMs: deps.delayMs,
      merge: (pending, incoming) => ({ ...pending, ...incoming }),
      write: async (patch) => {
        const res = await this.deps.backend.updateSettings(patch);
        this.filePath = res.path;
        if (res.error) throw new Error(res.error);
        if (res.value) this.v = normalizeSettings(res.value);
        this.error = '';
      },
      onError: (err) => {
        this.error = errorText(err);
        this.deps.onError('設定ファイルを保存できませんでした');
      },
    });
  }

  get showHidden() {
    return this.v.showHidden;
  }
  get byRule() {
    return this.v.byRule;
  }
  get chart() {
    return this.v.chart;
  }

  set showHidden(x: boolean) {
    this.save({ showHidden: x });
  }
  set byRule(x: boolean) {
    this.save({ byRule: x });
  }
  set chart(x: ChartMode) {
    this.save({ chart: x });
  }

  private save(patch: SettingsPatch) {
    this.v = { ...this.v, ...patch };
    this.writer.schedule(patch);
  }

  /**
   * Loads `settings.jsonc`, imports legacy `offsave.usagePrefs` once if absent, and starts
   * watching external edits on desktop (or reloading on visibility change on Android).
   */
  async hydrate(): Promise<void> {
    try {
      const result = await importLegacyConfigOnce<SettingsFile>({
        legacyKey: USAGE_PREFS_LEGACY_KEY,
        markerKey: USAGE_PREFS_MARKER_KEY,
        keepLegacy: true,
        legacy: this.deps.legacy,
        parse: parseLegacyUsagePrefs,
        read: async () => {
          const res = await this.deps.backend.readSettings();
          this.filePath = res.path;
          if (res.error) throw new Error(res.error);
          return res.value ? { kind: 'value', value: res.value } : { kind: 'absent' };
        },
        write: async (value) => {
          const res = await this.deps.backend.updateSettings({
            showHidden: value.showHidden,
            byRule: value.byRule,
            chart: value.chart,
          });
          this.filePath = res.path;
          if (res.error) throw new Error(res.error);
        },
      });
      if (result.status === 'imported' || result.status === 'kept-file') {
        this.v = normalizeSettings(result.value);
      }
      this.error = '';
      if (result.status === 'kept-file') {
        await removeOldEntry(this.deps.backend, this.deps.legacy, USAGE_PREFS_LEGACY_KEY);
      }
    } catch (e) {
      // Never overwrite a corrupt or unreadable settings.jsonc; surface the error and keep defaults.
      this.error = errorText(e);
      this.deps.onError('設定ファイルを読み込めませんでした');
    }

    if (!this.deps.isAndroid && this.filePath && !this.unlisten) {
      try {
        this.unlisten = await subscribeConfigFile<SettingsFile>({
          path: this.filePath,
          events: this.deps.events,
          onChange: (value) => {
            this.writer.cancel();
            this.v = normalizeSettings(value);
            this.error = '';
          },
          onError: (message) => {
            this.error = message;
            this.deps.onError('設定ファイルを読み込めませんでした');
          },
        });
      } catch (e) {
        console.warn('[settings] failed to subscribe to config watcher', e);
      }
    } else if (this.deps.isAndroid && !this.visHandler && typeof document !== 'undefined') {
      const onVisibility = () => {
        if (document.visibilityState === 'visible') {
          void this.reloadFromDisk();
        }
      };
      this.visHandler = onVisibility;
      document.addEventListener('visibilitychange', onVisibility);
    }
  }

  async reloadFromDisk(): Promise<void> {
    try {
      const res = await this.deps.backend.readSettings();
      this.filePath = res.path;
      if (res.error) throw new Error(res.error);
      if (res.value) {
        this.writer.cancel();
        this.v = normalizeSettings(res.value);
      }
      this.error = '';
    } catch (e) {
      this.error = errorText(e);
      this.deps.onError('設定ファイルを読み込めませんでした');
    }
  }

  flush(): Promise<void> {
    return this.writer.flush();
  }

  stop(): void {
    if (this.unlisten) {
      this.unlisten();
      this.unlisten = null;
    }
    if (this.visHandler && typeof document !== 'undefined') {
      document.removeEventListener('visibilitychange', this.visHandler);
      this.visHandler = null;
    }
  }
}

export const usagePrefs = new UsagePrefs();
