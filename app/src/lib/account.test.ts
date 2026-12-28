import { describe, expect, it, vi } from 'vitest';
import { followDeviceName } from './account';

function deps(told: string, registered: string) {
  return { told, registered, rename: vi.fn(async () => ({})), save: vi.fn(async () => {}) };
}

describe('followDeviceName', () => {
  it('renames the registration to the tailnet name', async () => {
    const d = deps('pixei9', 'Android');
    await followDeviceName(d);
    expect(d.rename).toHaveBeenCalledWith('pixei9');
    expect(d.save).toHaveBeenCalledWith('pixei9');
  });

  it('does nothing when the name is the same or not told', async () => {
    for (const d of [deps('pixei9', 'pixei9'), deps('', 'Android')]) {
      await followDeviceName(d);
      expect(d.rename).not.toHaveBeenCalled();
      expect(d.save).not.toHaveBeenCalled();
    }
  });

  it('keeps the saved name when the server cannot rename', async () => {
    const d = deps('pixei9', 'Android');
    d.rename.mockRejectedValue(new Error('404'));
    await expect(followDeviceName(d)).rejects.toThrow();
    expect(d.save).not.toHaveBeenCalled();
  });
});
