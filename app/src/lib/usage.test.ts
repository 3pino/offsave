import { describe, expect, it } from 'vitest';
import { keyMatches, keysOverlap, ruleDisplayName } from './limits';
import { bucketRuleSeconds, buildRows, homePick, homeSeconds, isLimited, ruleOfKey, sumSeconds, weekStartOf } from './usage';
import type { Rule } from './types';

const rule = (id: string, name: string, targets: [string, string][]): Rule => ({
  id,
  name,
  targets: targets.map(([label, key]) => ({ label, keys: [key] })),
  limits: [{ type: 'daily_total', days: 127, seconds: 3600 }],
  enabled: true,
});

describe('ルールの名前', () => {
  it('名前が空なら、対象から付ける', () => {
    expect(ruleDisplayName(rule('1', '', [['YouTube', 'android:com.youtube']]))).toBe('YouTube');
    expect(
      ruleDisplayName(rule('1', ' ', [['YouTube', 'android:a'], ['youtube.com', 'domain:youtube.com'], ['Twitch', 'android:b'], ['Netflix', 'android:c']])),
    ).toBe('YouTube 他3件');
    expect(ruleDisplayName(rule('1', '  動画 ', [['YouTube', 'android:a']]))).toBe('動画');
  });
});

describe('識別子の重なり', () => {
  it('サイトはサブドメインも含む', () => {
    expect(keyMatches('domain:youtube.com', 'domain:m.youtube.com')).toBe(true);
    expect(keyMatches('domain:m.youtube.com', 'domain:youtube.com')).toBe(false);
    expect(keysOverlap('domain:m.youtube.com', 'domain:youtube.com')).toBe(true);
    expect(keysOverlap('domain:youtube.com', 'domain:notyoutube.com')).toBe(false);
    expect(keysOverlap('android:a', 'domain:a')).toBe(false);
  });
});

describe('週', () => {
  it('週の始まりの日付', () => {
    // 2026-11-25 は水曜
    expect(weekStartOf('2026-11-25', 0)).toBe('2026-11-23'); // 月始まり
    expect(weekStartOf('2026-11-25', 6)).toBe('2026-11-22'); // 日始まり
    expect(weekStartOf('2026-11-23', 0)).toBe('2026-11-23'); // 始まりの日そのもの
    expect(weekStartOf('2026-11-22', 0)).toBe('2026-11-16'); // 日曜は、月始まりでは前の週の最後
    expect(weekStartOf('2026-12-01', 2)).toBe('2026-11-25'); // 月をまたぐ
  });
});

describe('区切りのルールの秒数', () => {
  const status = { date: '2026-11-25', rules: [{ rule: rule('r1', '', [['ゲーム', 'android:game']]), used_seconds: 5400 }] };
  const bucket = (date: string, seconds: number) => ({ date, rules: [{ rule_id: 'r1', seconds }] });

  it('今日の 1 日分は、状態の値', () => {
    expect(bucketRuleSeconds(bucket('2026-11-25', 5390), false, status)).toEqual({ r1: 5400 });
    // 履歴がまだ来ていないとき
    expect(bucketRuleSeconds({ date: '2026-11-25' }, false, status)).toEqual({ r1: 5400 });
  });

  it('1 時間の区切りは、今日でも、その時間の値', () => {
    expect(bucketRuleSeconds(bucket('2026-11-25', 600), true, status)).toEqual({ r1: 600 });
    // 使っていない時間には、ルールの項目が無い
    expect(bucketRuleSeconds({ date: '2026-11-25', rules: [] }, true, status)).toEqual({});
  });

  it('前の日は、区切りの値', () => {
    expect(bucketRuleSeconds(bucket('2026-11-24', 1200), false, status)).toEqual({ r1: 1200 });
    expect(bucketRuleSeconds(bucket('2026-11-24', 300), true, status)).toEqual({ r1: 300 });
  });
});

describe('合計と一覧', () => {
  const items = [
    { key: 'android:game', seconds: 600 },
    { key: 'android:secret', seconds: 300 },
    { key: 'domain:example.com', seconds: 120 },
    { key: 'android:youtube', seconds: 900 },
    { key: 'domain:m.youtube.com', seconds: 200 },
  ];
  const hidden = (k: string) => k === 'android:secret';

  it('合計はアプリだけ（サイトは二重になる）。非表示は、見せる設定のときだけ足す', () => {
    expect(sumSeconds(items, homePick(hidden, false))).toBe(600 + 900);
    expect(sumSeconds(items, homePick(hidden, true))).toBe(600 + 300 + 900);
  });

  it('合計の項目が無いサーバーでは、足し算', () => {
    expect(homeSeconds(items, {}, hidden, false)).toBe(600 + 900);
    expect(homeSeconds(items, {}, hidden, true)).toBe(600 + 300 + 900);
  });

  it('別のアプリを同時に使った時間があれば、サーバーの合計', () => {
    const totals = { total_seconds: 1500, visible_total_seconds: 1200 };
    expect(homeSeconds(items, totals, hidden, true)).toBe(1500);
    expect(homeSeconds(items, totals, hidden, false)).toBe(1200);
  });

  it('重なりが無ければ（1 台のとき）足し算。非表示の一覧の変更も、すぐ反映する', () => {
    // サーバーが、非表示にする前の一覧で数えた合計
    const totals = { total_seconds: 1800, visible_total_seconds: 1800 };
    expect(homeSeconds(items, totals, hidden, true)).toBe(1800);
    expect(homeSeconds(items, totals, hidden, false)).toBe(1500);
  });

  it('ルールごとに、中身をまとめる', () => {
    const rules = [rule('r1', '', [['YouTube', 'android:youtube'], ['youtube.com', 'domain:youtube.com']])];
    const rows = buildRows(items, rules, true);
    expect(rows.map((r) => (r.kind === 'rule' ? `rule:${r.seconds}` : r.key))).toEqual([
      'rule:1100',
      'android:game',
      'android:secret',
      'domain:example.com',
    ]);
    const group = rows[0];
    expect(group.kind === 'rule' && group.children.map((c) => c.key)).toEqual(['android:youtube', 'domain:m.youtube.com']);
    // まとめないときは、1 つずつ多い順
    expect(buildRows(items, rules, false).map((r) => (r as { key: string }).key)).toEqual([
      'android:youtube',
      'android:game',
      'android:secret',
      'domain:m.youtube.com',
      'domain:example.com',
    ]);
  });

  it('ルールの合計は、サーバーの和集合の秒数を使う（足し算だと二重になる）', () => {
    const rules = [rule('r1', '', [['YouTube', 'android:youtube'], ['youtube.com', 'domain:youtube.com']])];
    const rows = buildRows(items, rules, true, { r1: 900 });
    expect(rows.find((r) => r.kind === 'rule')?.seconds).toBe(900);
    // 無いときは足し算
    expect(buildRows(items, rules, true).find((r) => r.kind === 'rule')?.seconds).toBe(1100);
  });

  it('対象が 1 つだけのルールは、まとめない。制限の対象は limited', () => {
    const rules = [rule('r1', '', [['YouTube', 'android:youtube']]), { ...rule('r2', '', [['ゲーム', 'android:game']]), enabled: false }];
    const rows = buildRows(items, rules, true);
    expect(rows.every((r) => r.kind === 'key')).toBe(true);
    const limited = Object.fromEntries(rows.map((r) => [(r as { key: string }).key, r.limited]));
    expect(limited['android:youtube']).toBe(true);
    expect(limited['android:game']).toBe(false); // 無効のルール
    expect(limited['android:secret']).toBe(false);
    expect(isLimited(rules, 'domain:m.youtube.com')).toBe(false);
  });

  it('入っているルールを探す', () => {
    const rules = [rule('r1', '', [['YouTube', 'domain:youtube.com']])];
    expect(ruleOfKey(rules, 'domain:m.youtube.com')?.id).toBe('r1');
    expect(ruleOfKey(rules, 'android:game')).toBeNull();
  });
});
