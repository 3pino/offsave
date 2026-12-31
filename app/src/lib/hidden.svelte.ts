import type { Api } from './api';
import { errorText } from './errors';
import { ui } from './ui.svelte';

/**
 * A list which the server keeps once for everyone. A change shows at once and then follows the
 * server's answer.
 */
class SharedKeys {
  keys = $state.raw<string[]>([]);
  /** While a change is being sent, an older state does not overwrite the list */
  private pending = 0;

  constructor(private readonly send: (api: Api, add: string[], remove: string[]) => Promise<string[]>) {}

  has = (key: string) => this.keys.includes(key);

  sync(keys: string[] | undefined) {
    if (this.pending > 0) return;
    this.keys = keys ?? [];
  }

  /** Shows the change at once and sends it. A failure restores the list and shows the error. */
  async change(api: Api, add: string[], remove: string[]) {
    const before = this.keys;
    this.keys = [...before.filter((k) => !remove.includes(k)), ...add.filter((k) => !before.includes(k))];
    this.pending++;
    try {
      this.keys = await this.send(api, add, remove);
    } catch (e) {
      this.keys = before;
      ui.toast(errorText(e), 'error');
    } finally {
      this.pending--;
    }
  }
}

/**
 * Apps and sites which "today's usage" hides at first (「非表示のアプリ」 in the settings). It only changes
 * what is shown, not what is recorded or limited.
 */
export const hidden = new SharedKeys((api, add, remove) => api.changeHidden(add, remove));

/**
 * Apps during which monitoring pauses, because they do not work while the accessibility service is on
 * (「一時停止するアプリ」 in the settings). Anyone can change the list, and everyone is told.
 */
export const pauseApps = new SharedKeys((api, add, remove) => api.changePauseApps(add, remove));
