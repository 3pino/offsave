//! サーバーとクライアントの間の型。REST の応答と、デバイスとのメッセージ（pinohub を経由する。前の版のアプリは WebSocket の `/api/ws/device`）。
//! JSON は snake_case。

use serde::{Deserialize, Serialize};

use crate::Ms;
use crate::intervals::Segment;
use crate::model::{Override, Rule};
use crate::time::Clock;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct User {
    pub id: String,
    pub login_name: String,
    pub display_name: String,
}

/// デバイスが送る監視の状態。どれかが外れたら友達に通知する。
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct DeviceFlags {
    pub accessibility: bool,
    pub device_admin: bool,
    pub battery_unrestricted: bool,
    /// 友達が決めたアプリ（決済アプリなど）の間だけ、Accessibility を自分で外している。
    /// 前面のアプリが離れたら、デバイスが自分で戻す。この間は、監視が外れたとは見なさない。
    #[serde(default)]
    pub paused: bool,
}

impl DeviceFlags {
    /// 制限を強制できる状態か。
    pub fn protected(&self) -> bool {
        (self.accessibility || self.paused) && self.device_admin
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DeviceInfo {
    pub id: String,
    pub name: String,
    pub platform: String,
    /// `online`（接続中）/ `suspect`（連絡なし）/ `off`（電源オフ）/ `offline`（正常に終了した）/ `new`（まだ接続していない）
    pub state: String,
    pub last_seen: Ms,
    pub flags: DeviceFlags,
    pub foreground: Option<String>,
    pub created_at: Ms,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct UserSettings {
    /// IANA のタイムゾーン（例: `Asia/Tokyo`）。
    pub timezone: String,
    pub day_boundary_min: u32,
    /// 週の始まりの曜日（0 = 月 … 6 = 日）。週の合計と棒グラフの表示だけに使う（制限には関係しない）。
    #[serde(default)]
    pub week_start: u8,
}

/// ルール 1 つの、ある区切りの利用秒数。中身（アプリ・サイト）の区間の和集合なので、ブラウザとサイトが重なる時間は 1 回だけ数える（制限の判定と同じ数え方）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RuleUsage {
    pub rule_id: String,
    pub seconds: u32,
}

/// 利用の履歴の 1 つの区切り（1 日、または 1 時間）。識別子ごとの利用秒数（複数デバイスの同時利用は和集合）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct UsageBucket {
    /// 区切りの始まり（含む）。
    pub start: Ms,
    /// 区切りの終わり（含まない）。
    pub end: Ms,
    /// この区切りが属する論理日の日付。
    pub date: String,
    /// その日付の曜日（0 = 月 … 6 = 日）。
    pub weekday: u8,
    pub items: Vec<UsageItem>,
    /// ルールごとの利用秒数（利用がないルールは含めない）。
    #[serde(default)]
    pub rules: Vec<RuleUsage>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct UsageHistory {
    /// 1 時間ごと（24 個）か、日ごとか。
    pub hourly: bool,
    pub buckets: Vec<UsageBucket>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RuleStatus {
    pub rule: Rule,
    pub author: User,
    pub used_seconds: u32,
}

/// ブラウザで 1 つのページ（題名）を見ていた区間。`key` はサイト（`domain:example.com`）。
/// 記録するのはページの題名だけ。URL のパス・クエリ・フラグメントは、記録も送信もしない。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PageSegment {
    pub key: String,
    pub title: String,
    pub start: Ms,
    pub end: Ms,
}

/// サイトの利用の内訳: ページの題名ごとの秒数（同じ題名の重なりは 1 回だけ数える）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PageUsage {
    pub title: String,
    pub seconds: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct UsageItem {
    pub key: String,
    pub seconds: u32,
}

/// 識別子の表示名（例: `android:com.example.game` → 「ゲーム」）。デバイスが送る。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct KeyLabel {
    pub key: String,
    pub label: String,
}

/// アプリのアイコン（PNG を base64 にしたもの）。デバイスが送る。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct KeyIcon {
    pub key: String,
    pub png: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct UserStatus {
    pub user: User,
    pub settings: UserSettings,
    pub devices: Vec<DeviceInfo>,
    pub rules: Vec<RuleStatus>,
    pub overrides: Vec<Override>,
    pub unlock_until: Ms,
    /// 今日（論理日）の日付。
    pub date: String,
    pub usage_today: Vec<UsageItem>,
    /// 利用したアプリの表示名。
    #[serde(default)]
    pub labels: Vec<KeyLabel>,
    /// Accessibility を拒むアプリ（決済アプリなど）。これが前面にある間だけ、デバイスは Accessibility を外す。全員で 1 つの一覧で、誰でも変えられる（変えると全員に通知される）。
    #[serde(default)]
    pub pause_apps: Vec<String>,
    /// 「今日の利用」で初めは隠すアプリ・サイト。全員で同じ一覧（表示だけの設定）。
    #[serde(default)]
    pub hidden: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum FriendState {
    /// 相手が申請してきた（承認待ち）。
    PendingIn,
    /// 自分が申請した。
    PendingOut,
    Accepted,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Friend {
    pub user: User,
    pub state: FriendState,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum EventKind {
    /// 本人が制限を一時解除した（本文は本人が書いた理由）。
    TempUnlock,
    /// ハートビートが途絶えた。
    DeviceOffline,
    DeviceOnline,
    DeviceAdded,
    DeviceRemoved,
    /// Accessibility や Device Admin が外れた。
    ProtectionDisabled,
    ProtectionRestored,
    /// 設定画面で offsave の無効化・アンインストールを試みた。
    TamperAttempt,
    /// 制限に達した（猶予に入った）。
    LimitReached,
    FriendAdded,
    FriendRemoved,
    SettingsChanged,
    /// 友達がルールやオーバーライドを変えた。
    RuleChanged,
    /// 対応していないブラウザを使った（URL を見られないので、サイトの制限が効かない）。
    UnsupportedBrowser,
    /// デバイスの時計がサーバーと大きくずれている。
    ClockSkew,
    /// 監視の一時停止に関すること。今のアプリは、一時停止・再開は送らず、監視を戻せなかったときのみ送る。
    ProtectionPaused,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Event {
    pub id: String,
    /// 誰についてのイベントか。
    pub user: User,
    pub device_id: Option<String>,
    pub device_name: Option<String>,
    pub kind: EventKind,
    pub message: String,
    pub at: Ms,
}

/// サーバーがデバイスに渡す方針。ハートビートの返事として毎回送る。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Policy {
    pub server_time: Ms,
    pub clock: Clock,
    pub rules: Vec<Rule>,
    pub overrides: Vec<Override>,
    /// 一時解除の終わり（全デバイス共通）。無ければ 0。
    pub unlock_until: Ms,
    pub last_unlock_end: Ms,
    /// 一時解除の長さ（分）。
    pub unlock_minutes: u32,
    /// 他のデバイスの、今日の利用区間（識別子ごとにまとめたもの）。
    pub others: Vec<Segment>,
    /// Accessibility を拒むアプリ。前面にある間だけ、デバイスが Accessibility を外す。
    #[serde(default)]
    pub pause_apps: Vec<String>,
}

/// デバイス → サーバー。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum DeviceMsg {
    Heartbeat {
        flags: DeviceFlags,
        foreground: Option<String>,
        app_version: String,
        /// 最後に受け取ったイベントの ID（これより新しいものを送り直す）。
        last_event_id: Option<String>,
    },
    /// 終わった区間（まだ続いている区間は、送った時点で区切る）。`labels` は、初めて送るアプリの表示名。
    Usage {
        segments: Vec<Segment>,
        #[serde(default)]
        labels: Vec<KeyLabel>,
    },
    /// ブラウザで見ていたページ（サイトごとの、ページの題名と見ていた区間）。友達の画面の「見たページ」に出す。
    Pages { pages: Vec<PageSegment> },
    /// アプリのアイコン（友達の画面で、アプリ名の横に出す）。新しいアプリを使ったときだけ送る。
    Icons { icons: Vec<KeyIcon> },
    /// 本人の一時解除。`reason` が友達への通知の本文になる。
    Unlock {
        reason: String,
        started_at: Ms,
        until: Ms,
    },
    Report { kind: EventKind, message: String },
    /// 正常な終了。電源を切るときは、`"reason":"shutdown"` を足して送る。
    ///
    /// 電源オフの項目（この `reason` と、ハートビートの `off_at`・`uptime_ms`）は、型に持たない。
    /// Kotlin が送り、サーバーが JSON から読む（pino-works-server の `crates/offsave/src/power.rs`）。
    Bye,
}

/// サーバー → デバイス。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ServerMsg {
    Policy(Policy),
    /// 友達（と自分）についてのイベント。
    Event { event: Event },
    Error { message: String },
}

/// 1 回の一時解除の長さ（分）の既定。
pub const UNLOCK_MINUTES: u32 = 15;
