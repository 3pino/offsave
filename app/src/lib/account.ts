import type { Saved } from './session.svelte';
import type { User } from './types';

export type AccountDeps = {
  saved: Saved;
  /** Pinohub が持つサーバーの、Offsave のアドレス */
  address: string;
  android: boolean;
  me: () => Promise<{ user: User }>;
  save: (saved: Saved) => Promise<void>;
};

/** サーバーに登録するデバイスの名前。サーバーの上限は 60 文字 */
export function registeredName(name: string): string {
  return [...name].slice(0, 60).join('');
}

export type NameDeps = {
  /** このデバイスの tailnet の名前（Pinohub が渡すもの） */
  told: string;
  /** 登録してある名前 */
  registered: string;
  rename: (name: string) => Promise<unknown>;
  save: (name: string) => Promise<void>;
};

/** 登録した名前が tailnet の名前と違えば、サーバーの登録を変える。変えられなければ（古いサーバーなど）失敗し、保存しない */
export async function followDeviceName(deps: NameDeps): Promise<void> {
  const name = registeredName(deps.told);
  if (!name || name === deps.registered) return;
  await deps.rename(name);
  await deps.save(name);
}

/**
 * Pinohub のサーバーでの自分が、保存した登録のものかを確認して、アドレスと名前を保存し直す。
 * - 同じ: アドレスの書き方が違っても、そのまま使う。`same`
 * - 違う（別のサーバー、別のアカウント）: PC は、新しい自分に切り替える（`same`）。
 *   Android は、デバイスの登録し直しが要る（`other`。保存は変えず、制限もそのまま）
 */
export async function checkAccount(deps: AccountDeps): Promise<'same' | 'other'> {
  const { saved, address } = deps;
  const { user } = await deps.me();
  if (user.id !== saved.userId && deps.android) return 'other';
  const next = { ...saved, serverUrl: address, userId: user.id, userName: user.display_name };
  if (next.serverUrl !== saved.serverUrl || next.userId !== saved.userId || next.userName !== saved.userName) {
    await deps.save(next);
  }
  return 'same';
}
