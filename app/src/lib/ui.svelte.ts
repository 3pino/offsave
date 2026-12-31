import { TabUi } from '@3pino/app-kit-web/shell';

export type Tab = 'home' | 'rules' | 'events' | 'settings';
/** 設定の中のサブ画面 */
export type SettingsSub = 'protection' | 'android' | 'devices' | 'hidden' | 'pause' | 'grayscale' | 'friends' | 'diag' | 'theme';

/** 画面の状態: トースト・確認・いまのタブ・戻る操作で閉じる層（土台の TabUi）と、設定のサブ画面。 */
class Ui extends TabUi<Tab> {
  /** 設定で、開いて見せるサブ画面（ホームの警告から来たとき） */
  settingsSub = $state<SettingsSub | null>(null);

  protected tabChanged(tab: Tab) {
    if (tab !== 'settings') this.settingsSub = null;
  }

  /** 設定を、そのサブ画面を開いて開く */
  openSettings(sub: SettingsSub) {
    this.selectTab('settings');
    this.settingsSub = sub;
  }
}

export const ui = new Ui('home');
