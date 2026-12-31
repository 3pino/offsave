<script lang="ts">
  import { onMount } from 'svelte';
  import CirclePause from '@lucide/svelte/icons/circle-pause';
  import Contrast from '@lucide/svelte/icons/contrast';
  import Eye from '@lucide/svelte/icons/eye';
  import ShieldCheck from '@lucide/svelte/icons/shield-check';
  import Smartphone from '@lucide/svelte/icons/smartphone';
  import SlidersHorizontal from '@lucide/svelte/icons/sliders-horizontal';
  import Users from '@lucide/svelte/icons/users';
  import Button from '@3pino/ui-kit-web/Button.svelte';
  import Section from '@3pino/ui-kit-web/Section.svelte';
  import Select from '@3pino/ui-kit-web/Select.svelte';
  import SettingRow from '@3pino/ui-kit-web/SettingRow.svelte';
  import TextInput from '@3pino/ui-kit-web/TextInput.svelte';
  import UpdateSettings from '@3pino/app-kit-web/updater/UpdateSettings.svelte';
  import DiagnosticsPage from '@3pino/app-kit-web/diag/DiagnosticsPage.svelte';
  import DiagnosticsRow from '@3pino/app-kit-web/diag/DiagnosticsRow.svelte';
  import ThemePage from '@3pino/app-kit-web/theme/ThemePage.svelte';
  import ThemeRow from '@3pino/app-kit-web/theme/ThemeRow.svelte';
  import { theme } from '../lib/theme';
  import { isConnectionError } from '../lib/api';
  import { buildDiagContext } from '../lib/diagContext';
  import { errorText } from '../lib/errors';
  import { clock } from '../lib/format';
  import { parseTime, WEEK_LABELS } from '../lib/limits';
  import { isAndroid, native } from '../lib/native';
  import { pinohub } from '../lib/pinohub.svelte';
  import { protection } from '../lib/protection.svelte';
  import { session, unlinkDevice } from '../lib/session.svelte';
  import { ui } from '../lib/ui.svelte';
  import { usagePrefs } from '../lib/usagePrefs.svelte';
  import type { Updater } from '@3pino/app-kit-web/updater';
  import type { UserSettings } from '../lib/types';
  import AndroidSettings from './AndroidSettings.svelte';
  import Friends from './Friends.svelte';
  import Page from '@3pino/ui-kit-web/Page.svelte';
  import { watchSubSlide } from '@3pino/ui-kit-web/slide.svelte';
  import ProtectionPanel from './ProtectionPanel.svelte';
  import SettingsDevices from './SettingsDevices.svelte';
  import SettingsGrayscale from './SettingsGrayscale.svelte';
  import SettingsHidden from './SettingsHidden.svelte';
  import SettingsPauseApps from './SettingsPauseApps.svelte';

  let { updater }: { updater: Updater } = $props();

  const saved = $derived(session.saved!);
  const api = $derived(session.api!);

  let settings = $state<UserSettings | null>(null);
  let boundary = $state('04:00');
  let busy = $state(false);

  async function load() {
    try {
      const me = await api.me();
      settings = me.settings;
      boundary = clock(me.settings.day_boundary_min);
    } catch (e) {
      if (!isConnectionError(e)) ui.toast(errorText(e), 'error');
    }
  }

  // 友達からの申請（承認待ち）があれば、「友達」の行に表示する
  let incoming = $state(0);
  async function loadIncoming() {
    try {
      incoming = (await api.friends()).filter((f) => f.state === 'pending_in').length;
    } catch {
      /* 取れないときは、表示しない */
    }
  }

  onMount(() => {
    void load();
    void updater.loadVersion();
  });
  // 設定の一覧に戻ったときも取り直す
  $effect(() => {
    if (!ui.settingsSub) void loadIncoming();
  });

  const changed = $derived(settings !== null && parseTime(boundary) !== settings.day_boundary_min);
  const weekOptions = WEEK_LABELS.map((w, i) => ({ value: i, label: `${w}曜日` }));

  async function saveSettings(next: UserSettings) {
    busy = true;
    try {
      // 友達に通知されるのは、タイムゾーンと 1 日の始まりの変更（週の始まりは表示だけの設定）
      const notified = settings !== null && (settings.timezone !== next.timezone || settings.day_boundary_min !== next.day_boundary_min);
      settings = await api.updateSettings(next);
      boundary = clock(settings.day_boundary_min);
      ui.toast(notified ? '保存しました（友達に通知されます）' : '保存しました');
    } catch (e) {
      ui.toast(errorText(e), 'error');
    } finally {
      busy = false;
    }
  }

  function saveBoundary() {
    const min = parseTime(boundary);
    if (!settings || min === null || min >= 1440) return ui.toast('1 日の始まりは 00:00〜23:59 で入力してください', 'error');
    void saveSettings({ ...settings, day_boundary_min: min });
  }

  // サブ画面を開いている間は、戻る操作（Android の戻る）で閉じる
  $effect(() => {
    if (!ui.settingsSub) return;
    return ui.pushLayer(() => (ui.settingsSub = null));
  });
  watchSubSlide(() => ui.settingsSub, (s) => (s ? 1 : 0));
  const closeSub = () => (ui.settingsSub = null);

  function diagContext(): [string, string][] {
    return buildDiagContext({
      isAndroid,
      serverUrl: session.saved ? pinohub.base(session.saved.serverUrl) : null,
      pinohub: pinohub.server?.phase ?? null,
      hasSession: session.saved !== null,
      sessionError: session.error,
      usagePrefsError: usagePrefs.error,
      protectionIncomplete: protection.incomplete,
      ns: protection.ns,
    });
  }

  async function unlink() {
    const ok = await ui.confirm({
      title: '連携を解除しますか？',
      body: 'このデバイスは友達から見えなくなり、制限も外れます。友達には通知されます。',
      okLabel: '解除する',
      danger: true,
    });
    if (!ok) return;
    try {
      await unlinkDevice({
        deviceId: saved.deviceId,
        userId: saved.userId,
        currentUserId: async () => (await api.me()).user.id,
        removeDevice: (id) => api.removeDevice(id),
        clearNative: isAndroid ? () => native.clear() : null,
        clearSession: () => session.clear(),
      });
    } catch (e) {
      ui.toast(errorText(e), 'error');
    }
  }
</script>

{#if ui.settingsSub === 'protection'}
  <Page title="このデバイスの監視" onback={closeSub}>
    <ProtectionPanel />
  </Page>
{:else if ui.settingsSub === 'android'}
  <AndroidSettings onback={closeSub} />
{:else if ui.settingsSub === 'devices'}
  <SettingsDevices onback={closeSub} onunlink={unlink} />
{:else if ui.settingsSub === 'hidden'}
  <SettingsHidden onback={closeSub} />
{:else if ui.settingsSub === 'pause'}
  <SettingsPauseApps onback={closeSub} />
{:else if ui.settingsSub === 'grayscale'}
  <SettingsGrayscale onback={closeSub} />
{:else if ui.settingsSub === 'friends'}
  <Friends onback={closeSub} />
{:else if ui.settingsSub === 'diag'}
  <DiagnosticsPage onback={closeSub} context={diagContext} notify={(text, kind, action) => ui.toast(text, kind, action)} />
{:else if ui.settingsSub === 'theme'}
  <ThemePage {theme} onback={closeSub} />
{:else}
<Page title="設定" header={false}>
  <Section title="アカウント">
    <SettingRow name={saved.userName} />
  </Section>

  <Section title="このアプリ">
    {#if isAndroid}
      <SettingRow name="このデバイスの監視" description="必要な権限" icon={ShieldCheck} onclick={() => (ui.settingsSub = 'protection')}>
        {#snippet control()}
          {#if protection.incomplete}<span class="pill pill-bad">要対応</span>{/if}
        {/snippet}
      </SettingRow>
      <SettingRow name="Android の設定" description="通知・データ・電池など" icon={SlidersHorizontal} onclick={() => (ui.settingsSub = 'android')} />
    {/if}
    <SettingRow name="友達" icon={Users} onclick={() => (ui.settingsSub = 'friends')}>
      {#snippet control()}
        {#if incoming > 0}<span class="pill pill-bad">承認待ち {incoming}</span>{/if}
      {/snippet}
    </SettingRow>
    <SettingRow name="デバイス" icon={Smartphone} onclick={() => (ui.settingsSub = 'devices')} />
    <SettingRow name="非表示のアプリ" icon={Eye} onclick={() => (ui.settingsSub = 'hidden')} />
    <SettingRow name="一時停止するアプリ" description="開いている間は、監視を停止する" icon={CirclePause} onclick={() => (ui.settingsSub = 'pause')} />
    {#if isAndroid}
      <SettingRow name="白黒表示" icon={Contrast} onclick={() => (ui.settingsSub = 'grayscale')} />
    {/if}
  </Section>

  <Section title="日付と時間">
    {#if settings}
      <label class="field">
        <span class="field-label">1 日の始まり</span>
        <div class="row">
          <input class="input time" type="time" bind:value={boundary} />
          <Button variant="primary" disabled={busy || !changed} onclick={saveBoundary}>保存</Button>
        </div>
      </label>
      <label class="field">
        <span class="field-label">タイムゾーン</span>
        <div class="row">
          <div class="grow"><TextInput bind:value={settings.timezone} placeholder="Asia/Tokyo" /></div>
          <Button variant="primary" disabled={busy} onclick={() => saveSettings({ ...settings!, timezone: settings!.timezone.trim() })}>保存</Button>
        </div>
      </label>
      <div class="field">
        <span class="field-label">週の始まり</span>
        <Select class="week" label="週の始まり" value={settings.week_start} options={weekOptions} disabled={busy} onchange={(v) => void saveSettings({ ...settings!, week_start: v })} />
      </div>
      <p class="muted small">タイムゾーンと 1 日の始まりの変更は、友達に通知されます。週の始まりは、週の合計と棒グラフの表示にのみ使います。</p>
    {/if}
  </Section>

  {#if theme.state?.available}
    <Section title="外観">
      <ThemeRow {theme} onclick={() => (ui.settingsSub = 'theme')} />
    </Section>
  {/if}

  <!-- バージョンは一番下。新しい版や、うまくいかなかったときだけ、その状態と操作を出す（「最新です」はトーストで表示する） -->
  <Section title="アプリについて">
    <UpdateSettings {updater} appName="Offsave" notify={(text) => ui.toast(text)} />
    <DiagnosticsRow onclick={() => (ui.settingsSub = 'diag')} />
  </Section>
</Page>
{/if}

<style>
  .time {
    width: 130px;
  }
  .field :global(.week) {
    width: 130px;
  }
</style>
