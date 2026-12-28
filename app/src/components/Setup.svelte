<script lang="ts">
  import Button from '@3pino/ui-kit-web/Button.svelte';
  import TextInput from '@3pino/ui-kit-web/TextInput.svelte';
  import ConnectionState from '@3pino/app-kit-web/pinohub/ConnectionState.svelte';
  import { openPinohub } from '@3pino/app-kit-web/pinohub';
  import { registeredName } from '../lib/account';
  import { Api, isConnectionError } from '../lib/api';
  import { causeOf, causeText } from '../lib/connectionCause';
  import { errorText } from '../lib/errors';
  import { isAndroid, native } from '../lib/native';
  import { pinohub } from '../lib/pinohub.svelte';
  import { protection } from '../lib/protection.svelte';
  import { session } from '../lib/session.svelte';

  // 最初の画面（同意とデバイスの登録）。サーバーが登録を受け付けないとき（別のサーバー、削除されたデバイス）も出す
  let devUser = $state(session.saved?.devUser ?? '');
  let busy = $state(false);
  let error = $state('');

  const again = $derived(session.saved !== null);
  const address = $derived(pinohub.address);
  const blocked = $derived(pinohub.blocked);

  async function connect() {
    if (!address) return;
    busy = true;
    error = '';
    try {
      const api = new Api(address, devUser.trim() || null);
      const me = await api.me();
      let deviceId = '';
      let token = '';
      // 名前は Pinohub が持つ tailnet の名前（サーバーの上限は 60 文字）。答えなければ、前の名前
      const told = pinohub.server?.deviceName || session.saved?.deviceName || (isAndroid ? 'Android' : 'このパソコン');
      const deviceName = registeredName(told);
      // 制限を強制できるのは Android だけ（デスクトップ版は、友達の状況を見るダッシュボードとして使う）
      if (isAndroid) {
        const r = await api.registerDevice(deviceName, 'android', pinohub.server?.deviceId);
        deviceId = r.device.id;
        token = r.token;
      }
      const saved = {
        serverUrl: api.base,
        devUser: api.devUser,
        deviceId,
        token,
        userId: me.user.id,
        userName: me.user.display_name,
        deviceName,
      };
      if (isAndroid) {
        await native.configure({
          serverUrl: saved.serverUrl,
          deviceId,
          token,
          userId: saved.userId,
          guardSettings: true,
        });
      }
      await session.save(saved);
      await protection.refresh();
    } catch (e) {
      error = isConnectionError(e)
        ? causeText(causeOf({ server: pinohub.server, error: e, online: navigator.onLine, android: isAndroid }).view)
        : errorText(e);
    } finally {
      busy = false;
    }
  }
</script>

<div class="setup scroll">
  <main class="setup-inner">
    <h1 class="setup-title">Offsave</h1>
    <p class="muted">友達どうしで、お互いのスクリーンタイムを見守るアプリです。使うには、全員の合意が必要です。</p>
    {#if again}
      <p>このサーバーに、このデバイスの登録がありません。登録するまで、今の制限は続きます。</p>
    {/if}

    {#if blocked}
      <ConnectionState view={blocked} onaction={openPinohub} />
    {:else}
      <div class="card">
        {#if isAndroid}
          <p class="muted small">
            このデバイスは、友達から見えるようになります（使っているアプリ・時間・制限の解除・監視の無効化）。
          </p>
        {:else}
          <p class="muted small">このデバイスでは、友達の状況を見るダッシュボードとして使います。</p>
        {/if}

        {#if import.meta.env.DEV}
          <label class="field">
            <span class="field-label">ユーザー名（サーバーが開発モードのとき）</span>
            <TextInput bind:value={devUser} placeholder="alice@example" autocapitalize="off" />
          </label>
        {/if}

        {#if error}<p class="error-text">{error}</p>{/if}
        <div>
          <Button variant="primary" {busy} disabled={!address} onclick={connect}>同意して接続する</Button>
        </div>
      </div>
    {/if}
  </main>
</div>

<style>
  .setup {
    height: 100%;
  }
  .setup-inner {
    max-width: 520px;
    margin: 0 auto;
    padding: calc(env(safe-area-inset-top) + var(--space-8)) var(--space-7) var(--space-8);
    display: flex;
    flex-direction: column;
    gap: var(--space-7);
  }
  .setup-title {
    margin: 0;
    font-size: var(--fs-2xl);
    font-weight: var(--fw-bold);
  }
  .setup-inner p {
    margin: 0;
  }
</style>
