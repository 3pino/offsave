<script lang="ts">
  import { onMount } from 'svelte';
  import Plus from '@lucide/svelte/icons/plus';
  import X from '@lucide/svelte/icons/x';
  import Button from '@3pino/ui-kit-web/Button.svelte';
  import Loader from '@3pino/ui-kit-web/Loader.svelte';
  import Page from '@3pino/ui-kit-web/Page.svelte';
  import { pauseApps } from '../lib/hidden.svelte';
  import { names } from '../lib/names.svelte';
  import { session } from '../lib/session.svelte';
  import type { UserStatus } from '../lib/types';
  import KeyIcon from './KeyIcon.svelte';
  import ServerState from './ServerState.svelte';
  import TargetPicker from './TargetPicker.svelte';

  // 監視を一時停止するアプリ（決済アプリなど）。一覧は全員で同じで、誰でも足し・外しできる（変えると全員に通知される）
  let { onback }: { onback: () => void } = $props();

  const saved = $derived(session.saved!);
  const api = $derived(session.api!);

  let picking = $state(false);
  let status = $state.raw<UserStatus | null>(null);

  onMount(() => {
    void api
      .status(saved.userId)
      .then((s) => {
        names.learn(s.labels);
        pauseApps.sync(s.pause_apps);
        status = s;
      })
      .catch(() => {});
  });
  const change = (add: string[], remove: string[]) => void pauseApps.change(api, add, remove);

  // 選べるもの: このデバイスのアプリ + 自分が使ったことのあるアプリ（Android のアプリだけ）
  const candidates = $derived(names.candidates(status, true).filter((c) => c.key.startsWith('android:')));
</script>

<Page title="一時停止するアプリ" {onback}>
  <section class="pause-block">
    <p class="muted small">決済アプリなど、Accessibility が有効だと使えないアプリ。開いている間のみ、監視を自動で止めます。一覧は全員で同じで、足したり外したりすると、全員に通知されます。</p>
    {#each status ? pauseApps.keys : [] as key (key)}
      <div class="row pause-row">
        <KeyIcon {key} size={28} />
        <div class="grow pause-name">{names.label(key)}</div>
        <button type="button" class="pause-x" aria-label="{names.label(key)} を外す" onclick={() => change([], [key])}><X size={16} /></button>
      </div>
    {:else}
      {#if status}
        <p class="empty">まだありません。</p>
      {:else}
        <ServerState><Loader /></ServerState>
      {/if}
    {/each}
    <div class="row row-wrap">
      <Button icon={Plus} onclick={() => (picking = true)}>追加</Button>
    </div>
  </section>
</Page>

{#if picking}
  <TargetPicker
    appsOnly
    title="一時停止するアプリ"
    {candidates}
    picked={pauseApps.has}
    onpick={(key) => change([key], [])}
    onunpick={(key) => change([], [key])}
    onclose={() => (picking = false)}
  />
{/if}

<style>
  .pause-block {
    display: flex;
    flex-direction: column;
    gap: var(--space-4);
  }
  .pause-block p {
    margin: 0;
  }
  .pause-row {
    padding: var(--space-2) 0;
  }
  .pause-name {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .pause-x {
    display: inline-flex;
    border: none;
    background: transparent;
    color: inherit;
    padding: var(--space-2);
    border-radius: var(--radius-pill);
  }
</style>
