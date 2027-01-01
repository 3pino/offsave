import { addDays } from './format';
import { ruleMatches, weekdayOfDate } from './limits';
import type { Rule, RuleStatus, RuleUsage, UsageItem, UsageTotals } from './types';

// 利用の表示まわりの、画面に依らない計算（週の区切り・合計・ルールごとのまとめ）。

/** これ以下（秒）の利用は、初めは隠す（「続きを表示」で見られる）。3 分 */
export const SHORT_SECONDS = 180;

export const isSite = (key: string) => key.startsWith('domain:');

/** `date` が属する週の、始まりの日付（`weekStart` は 0 = 月 … 6 = 日） */
export function weekStartOf(date: string, weekStart: number): string {
  const back = (weekdayOfDate(date) - weekStart + 7) % 7;
  return addDays(date, -back);
}

export function sumSeconds(items: UsageItem[], pick: (key: string) => boolean): number {
  let sum = 0;
  for (const u of items) if (pick(u.key)) sum += u.seconds;
  return sum;
}

/**
 * ホームの合計に数える識別子の条件。サイトは、ブラウザのアプリと同時に記録されているので、足さない（二重になる）。
 * `showHidden` が false なら、非表示のアプリも足さない。
 */
export function homePick(isHidden: (key: string) => boolean, showHidden: boolean): (key: string) => boolean {
  return (key) => !isSite(key) && (showHidden || !isHidden(key));
}

/**
 * ホームの合計（秒）。アプリごとの足し算だと、複数のデバイスで別のアプリを同時に使った時間を 2 回数えるので、
 * サーバーの合計を使う。重なりが無ければ足し算。同じ値になり、非表示の一覧の変更が、履歴の再取得を待たずに反映される。
 */
export function homeSeconds(items: UsageItem[], totals: UsageTotals, isHidden: (key: string) => boolean, showHidden: boolean): number {
  const sum = sumSeconds(items, homePick(isHidden, showHidden));
  if (totals.total_seconds === sumSeconds(items, homePick(isHidden, true))) return sum;
  return (showHidden ? totals.total_seconds : totals.visible_total_seconds) ?? sum;
}

/**
 * 区切り（1 日か 1 時間）の、ルールごとの利用秒数。今日の 1 日分は、履歴より新しい状態の値を使う。
 * 状態には 1 日分しか無いので、1 時間の区切りは、区切りの値を使う。
 */
export function bucketRuleSeconds(
  bucket: { date: string; rules?: RuleUsage[] },
  hourly: boolean,
  status: { date: string; rules: Pick<RuleStatus, 'rule' | 'used_seconds'>[] },
): Record<string, number> {
  const list =
    !hourly && bucket.date === status.date
      ? status.rules.map((r) => ({ rule_id: r.rule.id, seconds: r.used_seconds }))
      : (bucket.rules ?? []);
  return Object.fromEntries(list.map((r) => [r.rule_id, r.seconds]));
}

/** 利用の詳細を開く対象: アプリ・サイト 1 つ、またはルール 1 つ（カテゴリ全体） */
export type UsageTarget = { kind: 'key'; key: string } | { kind: 'rule'; id: string };

export type UsageRow =
  | { kind: 'key'; key: string; seconds: number; /** 有効なルールの対象（目立たせる） */ limited: boolean }
  | { kind: 'rule'; rule: Rule; seconds: number; children: UsageItem[]; limited: boolean };

const bySeconds = (a: { seconds: number }, b: { seconds: number }) => b.seconds - a.seconds;

export const isLimited = (rules: Rule[], key: string) => rules.some((r) => r.enabled && ruleMatches(r, key));

/**
 * 一覧の行を作る。`byRule` なら、ルールに入っているものは、ルールの行にまとめる。
 * ルールの合計は、`ruleSeconds`（サーバーが出す、中身の区間の和集合）。無ければ中身の足し算。
 * （ブラウザとサイトは同じ時間を両方が数えるので、足し算だと二重になる）
 * ただし対象が 1 つだけのルールは、まとめずに、そのまま 1 行で出す。
 * 1 つのアプリ・サイトは 1 つのルールにしか入らないので、二重には数えない。多い順。
 */
export function buildRows(items: UsageItem[], rules: Rule[], byRule: boolean, ruleSeconds: Record<string, number> = {}): UsageRow[] {
  const single = (u: UsageItem): UsageRow => ({ kind: 'key', key: u.key, seconds: u.seconds, limited: isLimited(rules, u.key) });
  if (!byRule) return items.map(single).sort(bySeconds);
  const rows: UsageRow[] = [];
  const grouped = new Map<string, UsageItem[]>();
  for (const u of items) {
    const rule = rules.find((r) => ruleMatches(r, u.key));
    if (!rule || rule.targets.length <= 1) {
      rows.push(single(u));
      continue;
    }
    const list = grouped.get(rule.id) ?? [];
    list.push(u);
    grouped.set(rule.id, list);
  }
  for (const rule of rules) {
    const children = (grouped.get(rule.id) ?? []).sort(bySeconds);
    if (children.length > 0) {
      const seconds = ruleSeconds[rule.id] ?? sumSeconds(children, () => true);
      rows.push({ kind: 'rule', rule, seconds, children, limited: rule.enabled });
    }
  }
  return rows.sort(bySeconds);
}

export function ruleOfKey(rules: Rule[], key: string): Rule | null {
  return rules.find((r) => ruleMatches(r, key)) ?? null;
}
