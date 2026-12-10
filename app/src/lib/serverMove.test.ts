import { describe, expect, it, vi } from 'vitest';

vi.mock('./native', () => ({ isAndroid: false, native: {} }));
vi.mock('./session.svelte', () => ({ session: { saved: null, save: () => {} } }));

import { moveLegacyServer, movedServerUrl, type MoveDeps } from './serverMove';
import type { Saved } from './session.svelte';

describe('movedServerUrl', () => {
  it('moves the old address to the unified server', () => {
    expect(movedServerUrl('http://100.83.29.24:8090')).toBe('http://100.83.29.24:8100/offsave');
    expect(movedServerUrl('http://host:8090/')).toBe('http://host:8100/offsave');
  });

  it('leaves everything else alone', () => {
    expect(movedServerUrl('http://100.83.29.24:8100/offsave')).toBeNull();
    expect(movedServerUrl('http://host:8090/base')).toBeNull();
    expect(movedServerUrl('http://host:8080')).toBeNull();
    expect(movedServerUrl('100.1.2.3:8090')).toBeNull();
    expect(movedServerUrl('')).toBeNull();
  });
});

const SAVED: Saved = {
  serverUrl: 'http://h:8090',
  devUser: null,
  deviceId: 'd1',
  token: 't1',
  userId: 'u1',
  userName: 'me',
  deviceName: 'Android',
};

function deps(over: Partial<MoveDeps> = {}) {
  const log: string[] = [];
  const saved: Saved[] = [];
  const failed: (number | null)[] = [];
  const d: MoveDeps = {
    saved: () => SAVED,
    probe: async (url) => {
      log.push(`probe ${url}`);
    },
    configureNative: async (s) => {
      log.push(`native ${s.serverUrl} ${s.token}`);
    },
    save: (s) => {
      log.push(`save ${s.serverUrl}`);
      saved.push(s);
    },
    now: () => 1_000_000_000,
    failedAt: () => null,
    setFailedAt: (ms) => failed.push(ms),
    ...over,
  };
  return { d, log, saved, failed };
}

describe('moveLegacyServer', () => {
  it('moves the device first, then the app, keeping the registration', async () => {
    const { d, log, saved } = deps();
    expect(await moveLegacyServer(d)).toBe('http://h:8100/offsave');
    expect(log).toEqual(['probe http://h:8100/offsave', 'native http://h:8100/offsave t1', 'save http://h:8100/offsave']);
    expect(saved[0]).toEqual({ ...SAVED, serverUrl: 'http://h:8100/offsave' });
  });

  it('keeps everything when the new address does not answer, and waits before retrying', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    const { d, log, failed } = deps({ probe: () => Promise.reject(new Error('timeout')) });
    expect(await moveLegacyServer(d)).toBeNull();
    expect(log).toEqual([]);
    expect(failed).toEqual([1_000_000_000]);

    const soon = deps({ failedAt: () => 1_000_000_000 - 60_000 });
    expect(await moveLegacyServer(soon.d)).toBeNull();
    expect(soon.log).toEqual([]);
  });

  it('does not move the app when the device could not be moved', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    const { d, saved } = deps({ configureNative: () => Promise.reject(new Error('native')) });
    expect(await moveLegacyServer(d)).toBeNull();
    expect(saved).toEqual([]);
  });

  it('does nothing without a session or with a new address', async () => {
    expect(await moveLegacyServer(deps({ saved: () => null }).d)).toBeNull();
    const fresh = deps({ saved: () => ({ ...SAVED, serverUrl: 'http://h:8100/offsave' }) });
    expect(await moveLegacyServer(fresh.d)).toBeNull();
    expect(fresh.log).toEqual([]);
  });
});
