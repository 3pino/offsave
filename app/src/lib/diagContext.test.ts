import { describe, expect, it } from 'vitest';
import { buildDiagContext, sanitizeServerUrl } from './diagContext';

describe('sanitizeServerUrl', () => {
  it('strips userinfo, query parameters, and hash fragments', () => {
    expect(sanitizeServerUrl('https://alice:secret@example.com:8443/offsave?token=abc#frag')).toBe(
      'https://example.com:8443/offsave',
    );
    expect(sanitizeServerUrl('http://host:8100/')).toBe('http://host:8100');
  });

  it('rejects non-http schemes and invalid URLs', () => {
    expect(sanitizeServerUrl('file:///etc/passwd')).toBe('');
    expect(sanitizeServerUrl('not a url')).toBe('');
    expect(sanitizeServerUrl('')).toBe('');
  });
});

describe('buildDiagContext', () => {
  it('includes sanitized serverUrl and error presence flags on desktop', () => {
    const entries = buildDiagContext({
      isAndroid: false,
      serverUrl: 'https://user:pass@server.invalid:9000/app?x=1#y',
      pinohub: null,
      hasSession: true,
      sessionError: 'broken',
      usagePrefsError: '',
      protectionIncomplete: false,
      ns: null,
    });
    const map = Object.fromEntries(entries);
    expect(map['接続先']).toBe('https://server.invalid:9000/app');
    expect(map['接続情報エラー']).toBe('あり');
    expect(map['設定エラー']).toBe('なし');
    expect(Object.values(map).join(' ')).not.toContain('pass');
    expect(Object.values(map).join(' ')).not.toContain('x=1');
  });

  it('includes the Pinohub state and a rejected registration on android', () => {
    const entries = buildDiagContext({
      isAndroid: true,
      serverUrl: 'http://server.invalid:8100',
      pinohub: 'connected',
      hasSession: true,
      sessionError: '',
      usagePrefsError: 'io error',
      protectionIncomplete: false,
      ns: {
        configured: true,
        accessibility: true,
        deviceAdmin: true,
        paused: false,
        canWriteSecure: true,
        usageAccess: true,
        pauseApps: 1,
        packageName: 'dev.offsave.app',
        grayscale: false,
        batteryUnrestricted: true,
        notifications: true,
        serviceRunning: true,
        connected: false,
        rejected: true,
        lastError: null,
        lastPolicyAt: 0,
        unlockUntil: 0,
        foreground: null,
        ruleCount: 3,
      },
    });
    const map = Object.fromEntries(entries);
    expect(map['Pinohub']).toBe('connected');
    expect(map['登録が必要']).toBe('true');
    expect(map['設定エラー']).toBe('あり');
  });
});
