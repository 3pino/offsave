<script lang="ts">
  import SettingChecks from '@3pino/app-kit-web/android/SettingChecks.svelte';
  import type { SettingId } from '@3pino/app-kit-web/android';
  import Button from '@3pino/ui-kit-web/Button.svelte';
  import StatusLine from '@3pino/ui-kit-web/StatusLine.svelte';
  import { dateTime } from '../lib/format';
  import { native } from '../lib/native';
  import { protection } from '../lib/protection.svelte';
  import { session } from '../lib/session.svelte';
  import { ui } from '../lib/ui.svelte';

  // このデバイスの監視（Android）。足りない設定は、1 つの「直す」で Shizuku を通して付ける（設定画面へは案内しない）
  const ns = $derived(protection.ns);
  const saved = $derived(session.saved!);

  const items = $derived<{ id: SettingId; name: string; description?: string }[]>(
    ns
      ? [
          // 決済アプリなどのために一時停止している間は、Accessibility を確認しない（「直す」で戻さない）
          ...(ns.paused
            ? []
            : [
                {
                  id: 'accessibility:dev.offsave.enforcer.GuardService' as SettingId,
                  name: 'Accessibility（前面のアプリの検知と制限の表示）',
                },
              ]),
          { id: 'device_admin:dev.offsave.enforcer.AdminReceiver', name: 'デバイス管理者（アンインストールの防止）' },
          { id: 'battery', name: '電池の最適化から除外（連絡が途切れないように）' },
          { id: 'notifications', name: '通知（友達の通知を受け取る）' },
          {
            id: 'secure_settings',
            name: '設定の書き込みの権限（決済アプリなどのための一時停止）',
            description:
              ns.pauseApps > 0
                ? '友達が決めたアプリ（決済アプリなど）を使うには、この権限が必要です。'
                : 'PayPay など、Accessibility が有効だと使えないアプリを使うときに必要です。',
          },
          { id: 'usage_access', name: '使用状況へのアクセス（一時停止中に、前面のアプリを見る）' },
        ]
      : [],
  );
</script>

{#if ns}
  <div class="row">
    <div class="grow muted">このデバイス（{saved.deviceName}）</div>
    {#if ns.connected}
      <span class="pill pill-ok">サーバーに接続中</span>
    {:else}
      <span class="pill pill-bad">未接続</span>
    {/if}
  </div>
  {#if !ns.connected && ns.lastError}
    <p class="empty">{ns.lastError}（制限は最後に受け取った内容で続きます）</p>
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
  <p class="empty">読み込み中…</p>
{/if}
