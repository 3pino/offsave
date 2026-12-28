<script lang="ts">
  import { onMount, untrack } from 'svelte';
  import Bell from '@lucide/svelte/icons/bell';
  import House from '@lucide/svelte/icons/house';
  import ListChecks from '@lucide/svelte/icons/list-checks';
  import Settings from '@lucide/svelte/icons/settings';
  import NavBar, { type NavBarItem } from '@3pino/ui-kit-web/NavBar.svelte';
  import { watchTabSlide } from '@3pino/ui-kit-web/slide.svelte';
  import { isAndroid, isTauri } from '@3pino/app-kit-web/core/platform';
  import { updateRestart } from '@3pino/app-kit-web/core/updateRestart';
  import { startAppShell } from '@3pino/app-kit-web/shell';
  import ConfirmDialog from '@3pino/app-kit-web/shell/ConfirmDialog.svelte';
  import Toasts from '@3pino/app-kit-web/shell/Toasts.svelte';
  import { showUpdateBadge, UPDATE_BADGE_LABEL } from '@3pino/app-kit-web/updater';
  import Events from './components/Events.svelte';
  import Home from './components/Home.svelte';
  import Rules from './components/Rules.svelte';
  import Settings_ from './components/Settings.svelte';
  import Setup from './components/Setup.svelte';
  import { checkAccount, followDeviceName } from './lib/account';
  import { Api } from './lib/api';
  import { connection } from './lib/connection.svelte';
  import { events } from './lib/events.svelte';
  import { names } from './lib/names.svelte';
  import { native } from './lib/native';
  import { pinohub } from './lib/pinohub.svelte';
  import { protection } from './lib/protection.svelte';
  import { session } from './lib/session.svelte';
  import { ui, type Tab } from './lib/ui.svelte';
  import { viewing } from './lib/viewing.svelte';
  import { updater } from './lib/updater.svelte';
  import { usagePrefs } from './lib/usagePrefs.svelte';

  // Brought back after an update: the tab and the settings sub-page. Quitting for an update fires no `pagehide`, so a
  // pending preference is written before it.
  updateRestart.tabs(ui);
  const settingsSub = () => ui.settingsSub;
  // The same getter in the background: it only reads, and nothing changes the sub-page while the app is away.
  updateRestart.screen('settingsSub', settingsSub, (sub) => (ui.settingsSub = sub), settingsSub);
  updateRestart.interrupt(() => usagePrefs.flush());

  onMount(() => {
    const onPageHide = () => {
      void usagePrefs.flush();
    };
    window.addEventListener('pagehide', onPageHide);
    if (isTauri()) {
      void (async () => {
        await session.hydrate();
        if (session.error) ui.toast(session.error, 'error');
        await Promise.all([usagePrefs.hydrate(), events.hydrate()]);
      })();
    }
    void names.load();
    const stopPinohub = pinohub.start();
    return () => {
      stopPinohub();
      window.removeEventListener('pagehide', onPageHide);
      void usagePrefs.flush();
      usagePrefs.stop();
    };
  });

  $effect(() => {
    void pinohub.blocked;
    untrack(() => connection.update());
  });

  // Pinohub のサーバー（アドレス・ログイン名）が変わったら、保存した登録のアカウントと同じかを確認する
  let otherAccount = $state(false);
  const login = $derived(pinohub.server?.login ?? '');
  const savedUserId = $derived(session.saved?.userId);
  $effect(() => {
    const address = pinohub.address;
    void login;
    void savedUserId;
    if (!address || !untrack(() => session.saved)) return;
    let alive = true;
    let retry: ReturnType<typeof setTimeout> | undefined;
    const check = async () => {
      const saved = session.saved;
      if (!saved) return;
      try {
        const result = await checkAccount({
          saved,
          address,
          android: isAndroid(),
          me: () => new Api(address, saved.devUser, connection.observe).me(),
          save: async (next) => {
            // 別のアカウントに切り替わった（PC）: 前の友達の表示は捨てる
            if (next.userId !== saved.userId) viewing.set(null);
            await session.save(next);
          },
        });
        if (alive) otherAccount = result === 'other';
      } catch {
        if (alive) retry = setTimeout(() => void check(), 5000);
      }
    };
    void untrack(check);
    return () => {
      alive = false;
      clearTimeout(retry);
    };
  });

  // サーバーがこのデバイスの登録を受け付けない間は、最初の画面から登録し直す
  const registerAgain = $derived(isAndroid() && session.saved !== null && (otherAccount || protection.ns?.rejected === true));

  // tailnet で名前が変わったら、サーバーに登録したこのデバイスの名前も変える
  const toldName = $derived(pinohub.server?.deviceName ?? '');
  const savedDeviceId = $derived(session.saved?.deviceId ?? '');
  $effect(() => {
    const told = toldName;
    const address = pinohub.address;
    if (!isAndroid() || !told || !address || !savedDeviceId || registerAgain) return;
    untrack(() => {
      const saved = session.saved!;
      void followDeviceName({
        told,
        registered: saved.deviceName,
        // 失敗は接続の表示に出さない（古いサーバーは、名前を変えられない）
        rename: (name) => new Api(address, saved.devUser).renameDevice(saved.deviceId, name),
        save: async (name) => {
          if (session.saved?.deviceId === saved.deviceId) await session.save({ ...session.saved, deviceName: name });
        },
      }).catch(() => {});
    });
  });

  // Developer CLI bridge (Windows and Linux). The Android build leaves the module out.
  onMount(() => {
    let active = true;
    let stop: (() => void) | undefined;
    if (import.meta.env.TAURI_ENV_PLATFORM !== 'android' && isTauri() && !isAndroid()) {
      void import('@3pino/app-kit-web/dev')
        .then(({ startDevCliBridge }) => startDevCliBridge({ mobile: ui }))
        .then((unlisten) => {
          if (active) stop = unlisten;
          else unlisten();
        })
        .catch(() => {});
    }
    return () => {
      active = false;
      stop?.();
    };
  });

  // 画面の高さ・拡大の止め・右クリックのメニュー・更新の確認・外部リンク・開発者ツール（Ctrl+Shift+I・F12）・
  // 戻る操作（Alt+←・Android の戻るボタン。開いているダイアログ・サブ画面を 1 つずつ閉じ、そのあとホームへ）・確認の取り消し
  startAppShell({
    nav: ui,
    depthKey: 'offsaveDepth',
    update: {
      updater,
      keyPrefix: 'offsave',
      notify: (version) =>
        ui.toast(`新しいバージョン v${version} があります`, 'info', { label: '設定を開く', run: () => ui.selectTab('settings') }),
    },
    confirmLayer: { request: () => ui.shell.confirmReq, pushLayer: (close) => ui.pushLayer(close) },
  });

  // 「アプリ情報」を開いたときは、友達には通知せず、アプリ内の「Android の設定」に案内される（無効化・アンインストールのボタンがある画面だけを避けて、項目へ直接飛べる）
  $effect(() => {
    if (!isAndroid() || !session.saved) return;
    const check = () => {
      if (document.visibilityState !== 'visible') return;
      void native.takeSettingsRequest().then((requested) => requested && ui.openSettings('android')).catch(() => {});
    };
    check();
    document.addEventListener('visibilitychange', check);
    return () => document.removeEventListener('visibilitychange', check);
  });

  const loggedIn = $derived(session.saved !== null);
  $effect(() => {
    if (!loggedIn) return;
    untrack(() => protection.start());
    return () => protection.stop();
  });

  // 通知（友達のイベント）は、画面を開いていなくても取り直す（ナビゲーションの点のため）。接続できるようになったときも取り直す
  $effect(() => {
    if (!loggedIn || registerAgain) return;
    untrack(() => events.start());
    return () => events.stop();
  });
  $effect(() => {
    if (pinohub.address) untrack(() => void events.refresh());
  });

  const items = $derived<NavBarItem[]>([
    { id: 'home', label: 'Home', icon: House },
    { id: 'rules', label: 'Rules', icon: ListChecks },
    { id: 'events', label: 'Alert', icon: Bell, badge: ui.tab === 'events' ? null : events.unseen },
    { id: 'settings', label: 'Settings', icon: Settings, alert: protection.incomplete ? '監視が不完全' : showUpdateBadge(updater.state) ? UPDATE_BADGE_LABEL : null },
  ]);

  let mainEl = $state<HTMLElement>();
  watchTabSlide({
    host: () => mainEl,
    tab: () => ui.tab,
    order: () => items.map((i) => i.id),
    vertical: () => !ui.isMobile,
  });
</script>

{#if !isTauri()}
  <p class="only-tauri">Offsave は Tauri 版（Windows・Linux・Android）でのみ動きます。</p>
{:else if !session.ready}
  <!-- Wait briefly for session hydration so logged-in users do not flash the setup screen. -->
{:else if !session.saved || registerAgain}
  <Setup />
{:else}
  <div class="shell" class:shell-mobile={ui.isMobile}>
    <main class="shell-main" bind:this={mainEl}>
      {#if ui.tab === 'home'}
        <Home />
      {:else if ui.tab === 'rules'}
        <Rules />
      {:else if ui.tab === 'events'}
        <Events />
      {:else}
        <Settings_ {updater} />
      {/if}
    </main>
    <NavBar
      id="nav-bar"
      class="app-nav-bar {ui.isMobile ? '' : 'nav-bar-side'}"
      label="ナビゲーション"
      {items}
      selected={ui.tab}
      onselect={(id) => ui.selectTab(id as Tab)}
    />
  </div>
{/if}
<Toasts toasts={ui.shell.toasts} dismiss={(id) => ui.shell.dismiss(id)} />
<ConfirmDialog request={ui.shell.confirmReq} />

<style>
  .only-tauri {
    padding: var(--space-8);
  }
</style>
