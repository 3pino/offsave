import { invoke } from '@tauri-apps/api/core';
import type { Saved } from './session.svelte';

export type ChartMode = 'day' | 'hour';

export interface SettingsFile {
  schemaVersion: number;
  showHidden: boolean;
  byRule: boolean;
  chart: ChartMode;
}

export interface SettingsPatch {
  showHidden?: boolean;
  byRule?: boolean;
  chart?: ChartMode;
}

export interface SettingsReadResult {
  path: string;
  value: SettingsFile | null;
  error: string | null;
}

export interface StorageBackend {
  readSession(): Promise<Saved | null>;
  writeSession(session: Saved): Promise<void>;
  clearSession(): Promise<void>;
  readSettings(): Promise<SettingsReadResult>;
  updateSettings(patch: SettingsPatch): Promise<SettingsReadResult>;
  readLocalState(): Promise<Record<string, unknown> | null>;
  updateLocalState(patch: Record<string, unknown>): Promise<Record<string, unknown>>;
  oldEntriesRemovable(): Promise<boolean>;
}

export const tauriStorageBackend: StorageBackend = {
  readSession: () => invoke<Saved | null>('read_session'),
  writeSession: (session) => invoke<void>('write_session', { session }),
  clearSession: () => invoke<void>('clear_session'),
  readSettings: () => invoke<SettingsReadResult>('read_settings'),
  updateSettings: (patch) => invoke<SettingsReadResult>('update_settings', { patch }),
  readLocalState: () => invoke<Record<string, unknown> | null>('read_local_state'),
  updateLocalState: (patch) => invoke<Record<string, unknown>>('update_local_state', { patch }),
  oldEntriesRemovable: () => invoke<boolean>('old_entries_removable'),
};
