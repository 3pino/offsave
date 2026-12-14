import { describe, expect, it, vi } from 'vitest';
import type { Api } from './api';
import { pauseApps } from './hidden.svelte';

describe('pauseApps', () => {
  it('sends adds and removes, then follows the server list', async () => {
    pauseApps.sync(['android:a']);
    const changePauseApps = vi.fn(async () => ['android:b', 'android:c']);
    await pauseApps.change({ changePauseApps } as unknown as Api, ['android:c'], ['android:a']);
    expect(changePauseApps).toHaveBeenCalledWith(['android:c'], ['android:a']);
    expect(pauseApps.keys).toEqual(['android:b', 'android:c']);
  });

  it('goes back when the server refuses', async () => {
    pauseApps.sync(['android:a']);
    const changePauseApps = vi.fn(async () => {
      throw new Error('no');
    });
    await pauseApps.change({ changePauseApps } as unknown as Api, ['android:x'], []);
    expect(pauseApps.keys).toEqual(['android:a']);
  });
});
