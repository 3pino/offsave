import { CONNECTING, type ConnectionView, type PinohubServer } from '@3pino/app-kit-web/pinohub';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { checkAccount } from './account';
import { Api, ApiError, isConnectionError } from './api';
import { Connection, LONG_MS, SHOW_MS, type ConnectionDeps } from './connection.svelte';
import { causeOf } from './connectionCause';
import { Pinohub } from './pinohub.svelte';
import type { Saved } from './session.svelte';

function server(patch: Partial<PinohubServer> = {}): PinohubServer {
  return {
    phase: 'connected',
    installed: true,
    denied: false,
    v: 1,
    url: 'http://host:8100',
    login: 'alice@example',
    state: 'connected',
    error: '',
    version: '0.3.16',
    tailnet: 'running',
    serverPeer: 'online',
    problem: '',
    overridden: false,
    ...patch,
  };
}

afterEach(() => vi.unstubAllGlobals());

describe('Pinohub address', () => {
  const last = 'http://old:8100/offsave';

  it('uses the address Pinohub holds, and the last one while it gives none', () => {
    const p = new Pinohub();
    expect(p.base(last)).toBe(last);
    p.server = server();
    expect(p.base(last)).toBe('http://host:8100/offsave');
    p.server = server({ phase: 'stopped', state: 'off' });
    expect(p.base(last)).toBe(last);
  });

  it('sends nowhere once the server is removed from Pinohub', () => {
    const p = new Pinohub();
    p.server = server({ phase: 'unset', url: '' });
    expect(p.base(last)).toBe('');
  });
});

describe('connection errors', () => {
  it('tells connection failures from the errors of one operation', () => {
    expect(isConnectionError(new ApiError(0, 'x'))).toBe(true);
    expect(isConnectionError(new ApiError(503, 'x'))).toBe(true);
    expect(isConnectionError(new ApiError(404, 'x', 'no_route'))).toBe(true);
    expect(isConnectionError(new ApiError(404, 'x'))).toBe(false);
    expect(isConnectionError(new ApiError(403, 'x'))).toBe(false);
    expect(isConnectionError(new ApiError(403, 'x', 'not_tailnet'))).toBe(true);
    expect(isConnectionError(new ApiError(400, 'x'))).toBe(false);
    expect(isConnectionError(new Error('x'))).toBe(false);
  });

  it('reports each result of the API to the observer', async () => {
    const observe = vi.fn();
    const api = new Api('http://host:8100/offsave/', null, observe);

    vi.stubGlobal('fetch', vi.fn(async () => new Response('[]', { status: 200 })));
    await api.events();
    expect(observe).toHaveBeenLastCalledWith(null);

    // A server without Offsave answers 404 with no body
    vi.stubGlobal('fetch', vi.fn(async () => new Response('', { status: 404 })));
    await expect(api.events()).rejects.toMatchObject({ status: 404, reason: 'no_route' });
    expect(observe).toHaveBeenLastCalledWith(expect.objectContaining({ reason: 'no_route' }));

    vi.stubGlobal('fetch', vi.fn(async () => Promise.reject(new TypeError('Failed to fetch'))));
    await expect(api.events()).rejects.toThrow('サーバーに接続できません');
    expect(observe).toHaveBeenLastCalledWith(expect.objectContaining({ status: 0 }));
  });

  it('does not send anything without an address', async () => {
    const fetch = vi.fn();
    vi.stubGlobal('fetch', fetch);
    await expect(new Api('').me()).rejects.toMatchObject({ status: 0 });
    expect(fetch).not.toHaveBeenCalled();
  });

  it('asks to contact the administrator for a problem of the server', () => {
    const base = { server: server(), online: true, android: false };
    expect(causeOf({ ...base, error: new ApiError(500, 'x') }).view).toMatchObject({
      title: 'サーバーでエラー',
      detail: 'サーバーの管理者にお問い合わせください',
    });
    expect(causeOf({ ...base, error: new ApiError(0, 'x') }).view).toMatchObject({
      title: 'サーバーに接続できません',
      detail: 'サーバーの管理者にお問い合わせください',
    });
  });

  it('names the state of Pinohub first', () => {
    const cause = causeOf({
      server: server({ phase: 'unset', url: '' }),
      error: new ApiError(0, 'x'),
      online: true,
      android: true,
    });
    expect(cause.view.title).toBe('サーバーが未設定');
  });
});

describe('Connection', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  function setup() {
    let blocked: ConnectionView | null = null;
    const deps: ConnectionDeps = {
      server: () => server(),
      blocked: () => blocked,
      refresh: vi.fn(),
      online: () => true,
      android: () => false,
      notify: vi.fn(() => 1),
      dismiss: vi.fn(),
    };
    return { deps, connection: new Connection(deps), block: (v: ConnectionView | null) => (blocked = v) };
  }

  const unreachable = () => new ApiError(0, 'x');

  it('shows nothing for a short break, then 接続中, then the cause', () => {
    const { connection } = setup();
    connection.observe(unreachable());
    expect(connection.shown).toBeNull();
    vi.advanceTimersByTime(SHOW_MS);
    expect(connection.shown).toEqual(CONNECTING);
    vi.advanceTimersByTime(LONG_MS - SHOW_MS);
    expect(connection.shown?.title).toBe('サーバーに接続できません');
    connection.observe(null);
    expect(connection.shown).toBeNull();
  });

  it('shows no notice when it never connected, and one when the connection breaks later', () => {
    const { connection, deps } = setup();
    connection.observe(unreachable());
    vi.advanceTimersByTime(LONG_MS);
    expect(deps.notify).not.toHaveBeenCalled();

    connection.observe(null);
    connection.observe(unreachable());
    connection.observe(unreachable());
    vi.advanceTimersByTime(LONG_MS);
    expect(deps.notify).toHaveBeenCalledTimes(1);
    connection.observe(null);
    expect(deps.dismiss).toHaveBeenCalledWith(1);
  });

  it('shows a state of Pinohub at once', () => {
    const { connection, block } = setup();
    block({ title: 'Pinohub が必要' });
    connection.update();
    expect(connection.shown?.title).toBe('Pinohub が必要');
    block(null);
    connection.update();
    expect(connection.shown).toBeNull();
  });
});

describe('checkAccount', () => {
  const saved: Saved = {
    serverUrl: 'http://100.1.2.3:8100/offsave',
    devUser: null,
    deviceId: 'dev-1',
    token: 'tok',
    userId: 'user-1',
    userName: 'Alice',
    deviceName: 'Pixel',
  };
  const address = 'http://host:8100/offsave';
  const me = (id: string) => async () => ({ user: { id, login_name: 'alice@example', display_name: 'Alice' } });

  it('keeps the registration when the same account answers at another address', async () => {
    const save = vi.fn(async () => {});
    expect(await checkAccount({ saved, address, android: true, me: me('user-1'), save })).toBe('same');
    expect(save).toHaveBeenCalledWith({ ...saved, serverUrl: address });
  });

  it('does not touch the registration of an Android device on another account', async () => {
    const save = vi.fn(async () => {});
    expect(await checkAccount({ saved, address, android: true, me: me('user-2'), save })).toBe('other');
    expect(save).not.toHaveBeenCalled();
  });

  it('switches a desktop to the account of the new server', async () => {
    const save = vi.fn(async () => {});
    expect(await checkAccount({ saved, address, android: false, me: me('user-2'), save })).toBe('same');
    expect(save).toHaveBeenCalledWith({ ...saved, serverUrl: address, userId: 'user-2' });
  });
});
