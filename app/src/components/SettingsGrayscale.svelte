<script lang="ts">
  import { onMount } from 'svelte';
  import { shizuku, type ShizukuState } from '@3pino/app-kit-web/android';
  import Button from '@3pino/ui-kit-web/Button.svelte';
  import Loader from '@3pino/ui-kit-web/Loader.svelte';
  import Page from '@3pino/ui-kit-web/Page.svelte';
  import Section from '@3pino/ui-kit-web/Section.svelte';
  import SettingRow from '@3pino/ui-kit-web/SettingRow.svelte';
  import TextInput from '@3pino/ui-kit-web/TextInput.svelte';
  import Toggle from '@3pino/ui-kit-web/Toggle.svelte';
  import { errorText } from '../lib/errors';
  import { names } from '../lib/names.svelte';
  import { native } from '../lib/native';
  import { protection } from '../lib/protection.svelte';
  import { ui } from '../lib/ui.svelte';
  import type { GrayscaleState } from '../lib/types';
  import KeyIcon from './KeyIcon.svelte';

  // 白黒表示（Android）。オンの間は画面が白黒で、一覧でオンにしたアプリを開いている間はカラー
  let { onback }: { onback: () => void } = $props();

  /** クイック設定のタイルからも変わるので、開いている間は取り直す */
  const POLL_MS = 1000;
  const SHIZUKU_STATES: Record<ShizukuState, string> = {
    not_installed: 'Shizuku が未インストール',
    not_running: 'Shizuku が停止中',
    too_old: 'Shizuku の更新が必要',
    no_permission: 'Shizuku の許可が必要',
    denied: 'Shizuku の許可が必要',
    ready: '権限を付けられませんでした',
  };

  let current = $state.raw<GrayscaleState | null>(null);
  let on = $state(false);
  let busy = $state(false);
  let search = $state('');
  /** 開いた時点でオンのアプリ（一覧の上に出す。切り替えても行は動かさない） */
  let pinned = $state.raw<ReadonlySet<string>>(new Set());

  const colors = $derived(new Set(current?.colorApps));
  const sorted = $derived(
    [...names.apps].sort(
      (a, b) => Number(pinned.has(b.package)) - Number(pinned.has(a.package)) || a.label.localeCompare(b.label, 'ja'),
    ),
  );
  const shown = $derived(sorted.filter((a) => a.label.toLowerCase().includes(search.trim().toLowerCase())));
  const left = $derived(Math.ceil((current?.breakLeftMs ?? 0) / 1000));

  function take(next: GrayscaleState) {
    current = next;
    on = next.enabled;
  }

  async function refresh() {
    if (busy || document.visibilityState !== 'visible') return;
    try {
      const next = await native.grayscale();
      if (!busy) take(next);
    } catch {
      /* 次で取り直す */
    }
  }

  async function run(action: () => Promise<GrayscaleState>) {
    try {
      take(await action());
    } catch (e) {
      ui.toast(errorText(e), 'error');
    }
  }

  /** 足りない権限を、「修正」と同じ方法で付ける。オフにするときも、色を戻すのに書き込みの権限が要る */
  async function permit(turningOn: boolean): Promise<boolean> {
    const ns = await native.status();
    const guard = turningOn && !ns.accessibility && !ns.paused;
    if (ns.canWriteSecure && !guard) return true;
    const result = await shizuku.fix(['secure_settings', ...(guard ? ['accessibility:dev.offsave.enforcer.GuardService'] : [])]);
    if (result.items.every((i) => i.ok)) return true;
    ui.toast(SHIZUKU_STATES[result.state], 'error');
    return false;
  }

  async function switchOn(value: boolean) {
    busy = true;
    try {
      const granted = await permit(value);
      if (granted || !value) take(await native.setGrayscale(value));
      await protection.refresh();
    } catch (e) {
      ui.toast(errorText(e), 'error');
    } finally {
      on = current?.enabled ?? false;
      busy = false;
    }
  }

  onMount(() => {
    void names.load();
    void native
      .grayscale()
      .then((s) => {
        pinned = new Set(s.colorApps);
        take(s);
      })
      .catch((e) => ui.toast(errorText(e), 'error'));
    const timer = setInterval(() => void refresh(), POLL_MS);
    return () => clearInterval(timer);
  });
</script>

<Page title="白黒表示" {onback}>
  <SettingRow name="白黒で表示">
    {#snippet control()}
      <Toggle bind:checked={on} label="白黒で表示" disabled={busy || !current} onchange={(v) => void switchOn(v)} />
    {/snippet}
  </SettingRow>

  {#if !current}
    <Loader center />
  {:else if current.enabled}
    <div class="row row-wrap">
      {#if left > 0}
        <span class="grow muted">カラー表示中 残り {Math.floor(left / 60)}:{String(left % 60).padStart(2, '0')}</span>
        <Button onclick={() => run(() => native.setGrayscaleBreak(false))}>白黒に戻す</Button>
      {:else}
        <Button onclick={() => run(() => native.setGrayscaleBreak(true))}>5 分間カラー</Button>
      {/if}
    </div>

    <Section title="カラーのアプリ">
      <TextInput bind:value={search} type="search" placeholder="検索" autocapitalize="off" />
      <div class="gray-list">
        {#each shown as app (app.package)}
          <div class="row">
            <KeyIcon key="android:{app.package}" size={28} />
            <div class="grow gray-name">{app.label}</div>
            <Toggle
              checked={colors.has(app.package)}
              label={app.label}
              onchange={(v) => void run(() => native.setGrayscaleApp(app.package, v))}
            />
          </div>
        {:else}
          <p class="empty">見つかりません。</p>
        {/each}
      </div>
    </Section>
  {/if}
</Page>

<style>
  .gray-list {
    display: flex;
    flex-direction: column;
    gap: var(--space-4);
    margin-top: var(--space-4);
  }
  .gray-name {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
</style>
