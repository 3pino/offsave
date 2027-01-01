<script lang="ts">
  import Loader from '@3pino/ui-kit-web/Loader.svelte';
  import { tooltip } from '@3pino/ui-kit-web/tooltip';
  import { duration } from '../lib/format';
  import { session } from '../lib/session.svelte';
  import type { PageUsage } from '../lib/types';
  import { SHORT_SECONDS } from '../lib/usage';

  // サイトの詳細で、見ていたページ（ページの題名ごとの時間）。選んだ日・時間に絞る
  let { userId, siteKey, date, hour }: { userId: string; siteKey: string; date: string; hour: number | null } = $props();

  const api = $derived(session.api!);

  let pages = $state.raw<PageUsage[] | null>(null);
  let showAll = $state(false);
  const rest = $derived((pages ?? []).filter((p) => p.seconds <= SHORT_SECONDS));
  const shown = $derived(showAll ? (pages ?? []) : (pages ?? []).filter((p) => p.seconds > SHORT_SECONDS));

  // 選び直したら前の表示は捨てる。開いている間は 15 秒ごとに取り直す
  // 詳細画面の状態は 3 秒ごとに更新され、そのたびに渡される値の元が変わる。値そのものが変わったときだけ取り直すように、
  // $derived を挟む（こうしないと、一覧が「読み込み中」に戻って、スクロールが一番上に戻る）
  const dateNow = $derived(date);
  const hourNow = $derived(hour);
  const userNow = $derived(userId);
  const keyNow = $derived(siteKey);

  $effect(() => {
    const [uid, key, d, h] = [userNow, keyNow, dateNow, hourNow];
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
    <Loader center />
  {:else}
    {#each shown as p (p.title)}
      <div class="row visited">
        <span class="grow visited-title" {@attach tooltip(p.title, { truncatedOnly: true })}>{p.title}</span>
        <span class="muted">{duration(p.seconds)}</span>
      </div>
    {:else}
      <p class="empty">{pages.length > 0 ? '3 分を超えて見たページはありません。' : '記録がありません。'}</p>
    {/each}
    {#if rest.length > 0 || showAll}
      <button type="button" class="link-button small" onclick={() => (showAll = !showAll)}>
        {showAll ? '閉じる' : `続きを表示（${rest.length} 件）`}
      </button>
    {/if}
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
    align-items: center;
  }
  /* 1 行に収まらない題名は「…」で省く（全文は長押しの title で見られる） */
  .visited-title {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .link-button {
    align-self: flex-start;
    border: none;
    background: transparent;
    color: var(--accent, inherit);
    padding: var(--space-2) 0;
    text-decoration: underline;
  }
</style>
