<script lang="ts">
  import type { Snippet } from 'svelte';
  import ConnectionState from '@3pino/app-kit-web/pinohub/ConnectionState.svelte';
  import { openPinohub } from '@3pino/app-kit-web/pinohub';
  import { connection } from '../lib/connection.svelte';

  // 内容が無い画面の中央の状態。サーバーに接続できないときは、原因と経路（か「接続中」）。接続できるときは中身
  let { children }: { children?: Snippet } = $props();
</script>

{#if connection.shown}
  <ConnectionState view={connection.shown} onaction={openPinohub} />
{:else}
  {@render children?.()}
{/if}

<style>
  /* ページの残りの高さの中央に置く */
  :global(.page-inner:has(> .connection-state)) {
    min-height: 100%;
    box-sizing: border-box;
  }
</style>
