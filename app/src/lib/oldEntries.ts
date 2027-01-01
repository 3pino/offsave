import type { LegacyValuePort } from '@3pino/app-kit-web/core/configFile';
import type { StorageBackend } from './storageBackend';

/**
 * Removes a `localStorage` entry of the versions before the data folder. Only for a load which found its file
 * already there, so that the value is no longer needed. Not while a variable replaces the data folder (Rust knows):
 * such a run may have copied the real entry into a test folder.
 */
export async function removeOldEntry(
  backend: Pick<StorageBackend, 'oldEntriesRemovable'>,
  legacy: LegacyValuePort,
  key: string,
): Promise<void> {
  try {
    if (await backend.oldEntriesRemovable()) legacy.set(key, null);
  } catch (e) {
    // Tried again at the next start
    console.warn('[storage] failed to remove an old entry', e);
  }
}
