<script lang="ts">
  import { duration } from '../lib/format';
  import { session } from '../lib/session.svelte';
  import type { PageUsage } from '../lib/types';

  // サイトの詳細で、見ていたページ（ページの題名ごとの時間）。選んだ日・時間に絞る。
  // 記録するのは題名だけで、URL のパス・クエリは記録しない
  let { userId, siteKey, date, hour }: { userId: string; siteKey: string; date: string; hour: number | null } = $props();

  const api = $derived(session.api!);

  let pages = $state.raw<PageUsage[] | null>(null);

  // 選び直したら前の表示は捨てる。開いている間は 15 秒ごとに取り直す
  $effect(() => {
    const [uid, key, d, h] = [userId, siteKey, date, hour];
    pages = null;
    let alive = true;
    const load = async () => {
      try {
        const p = await api.pages(uid, key, d, h);
        if (alive) pages = p;
      } catch {
        /* 取れなければ、前の表示のまま（通知は、状態の取得が出す） */
      }
    };
    void load();
    const t = setInterval(load, 15_000);
    return () => {
      alive = false;
      clearInterval(t);
    };
  });
</script>

<section class="pages">
  <h2 class="block-title">見たページ</h2>
  {#if pages === null}
    <p class="empty">読み込み中…</p>
  {:else}
    {#each pages as p (p.title)}
      <div class="row visited">
        <span class="grow visited-title">{p.title}</span>
        <span class="muted">{duration(p.seconds)}</span>
      </div>
    {:else}
      <p class="empty">記録がありません。</p>
    {/each}
  {/if}
</section>

<style>
  .pages {
    display: flex;
    flex-direction: column;
    gap: var(--space-4);
  }
  /* `.page`・`.page-title` は、画面の枠と見出しの全体のクラスと名前がぶつかるので使わない */
  .visited {
    min-height: 32px;
    align-items: flex-start;
  }
  .visited-title {
    overflow-wrap: anywhere;
  }
</style>
