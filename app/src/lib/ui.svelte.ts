import { TabUi } from '@3pino/app-kit-web/shell';

export type Tab = 'home' | 'rules' | 'events' | 'settings';
export type SettingsSub = 'protection' | 'android' | 'devices' | 'hidden' | 'pause' | 'grayscale' | 'friends' | 'diag' | 'theme';

class Ui extends TabUi<Tab> {
  settingsSub = $state<SettingsSub | null>(null);

  protected tabChanged(tab: Tab) {
    if (tab !== 'settings') this.settingsSub = null;
  }

  openSettings(sub: SettingsSub) {
    this.selectTab('settings');
    this.settingsSub = sub;
  }
}

export const ui = new Ui('home');
