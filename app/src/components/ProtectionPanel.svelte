<script lang="ts">
  import SettingChecks from '@3pino/app-kit-web/android/SettingChecks.svelte';
  import type { SettingId } from '@3pino/app-kit-web/android';
  import Button from '@3pino/ui-kit-web/Button.svelte';
  import Loader from '@3pino/ui-kit-web/Loader.svelte';
  import StatusLine from '@3pino/ui-kit-web/StatusLine.svelte';
  import { dateTime } from '../lib/format';
  import { native } from '../lib/native';
  import { pinohub } from '../lib/pinohub.svelte';
  import { protection } from '../lib/protection.svelte';
  import { session } from '../lib/session.svelte';
  import { ui } from '../lib/ui.svelte';

  // このデバイスの監視（Android）。足りない設定は、1 つの「修正」で Shizuku を通して付ける（設定画面へは案内しない）
  const ns = $derived(protection.ns);
  const saved = $derived(session.saved!);

  const items = $derived<{ id: SettingId; name: string; description?: string }[]>(
    ns
      ? [
          // 決済アプリなどのために一時停止している間は、Accessibility を確認しない（「修正」で戻さない）
          ...(ns.paused
            ? []
            : [
                { id: 'accessibility:dev.offsave.enforcer.GuardService' as SettingId, name: 'Accessibility' },
              ]),
          { id: 'device_admin:dev.offsave.enforcer.AdminReceiver', name: 'デバイス管理者' },
          { id: 'battery', name: '電池の最適化から除外' },
          { id: 'notifications', name: '通知' },
          { id: 'secure_settings', name: '設定の書き込みの権限' },
          { id: 'usage_access', name: '使用状況へのアクセス' },
        ]
      : [],
  );
</script>

{#if ns}
  <div class="row">
    <div class="grow muted">このデバイス（{pinohub.server?.deviceName || saved.deviceName}）</div>
    {#if ns.connected}
      <span class="pill pill-ok">サーバーに接続中</span>
    {:else}
      <span class="pill pill-bad">未接続</span>
    {/if}
  </div>
  {#if !ns.connected && ns.lastError}
    <p class="empty">{ns.lastError}。制限は、最後に受け取った内容で続きます。</p>
  {/if}
  {#if ns.unlockUntil > Date.now()}
    <StatusLine kind="warn">一時解除中（{dateTime(ns.unlockUntil)} まで）</StatusLine>
  {/if}
  {#if ns.paused}
    <StatusLine kind="muted">決済アプリなどのため、Accessibility をいま一時停止中です（アプリを離れると戻ります）。</StatusLine>
  {/if}
  <SettingChecks {items} notify={(text, kind) => ui.toast(text, kind)} onchange={() => void protection.refresh()} />

  <div><Button onclick={() => native.openNotificationSettings()}>通知の種類ごとの設定</Button></div>
{:else if protection.error}
  <p class="error-text">{protection.error}</p>
{:else}
  <Loader center />
{/if}
