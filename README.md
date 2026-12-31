# Offsave

最終更新: v0.3.27

[![CI](https://github.com/3pino/offsave/actions/workflows/ci.yml/badge.svg)](https://github.com/3pino/offsave/actions/workflows/ci.yml)

友達どうしで、お互いのスクリーンタイムを見守るアプリ

- 友達があなたの制限（アプリ・サイトの使用時間、使えない時間帯）を決めます。
- 友達には、使っているアプリ・見ているサイトとページのタイトル、制限の解除・監視の無効化が見えます。
- 制限を破る方法は、理由を書いて、友達に通知が行く「一時解除」のみです。
- Tailscale の中だけで動きます。インターネットには公開しません。ログインは Tailscale のアカウントで自動です（[Disnans](https://github.com/3pino/disnans) と同じ仕組み）。
- サーバーへの接続には [Pinohub](https://github.com/3pino/pinohub)（v0.3.16 以降）が必要です。
- 対応: Android。Windows / Linux は現在ダッシュボードのみです。

## 機能

- アプリ単位・サイト単位での制限。
- グループ機能。例: YouTube アプリと youtube.com をグループ化して制限できます。
  - 1つのアプリ・サイトが入れるグループは、1つのみです。
- 1日ごと・1時間ごとの利用時間のグラフ。友達の分も見られます。
- 1日の合計時間の制限・使えない時間帯の設定。
- PC の画面の見た目を、[テーマ](https://github.com/3pino/works/blob/main/docs/themes.md)で変えられます。
- 原則として、制限を緩めることは自分では不可能。友達の許可が必要です。
  - 緊急時用の制限解除機能はあります。このときは友達にも通知されます。
- 抜け道防止
  - 無効化やアンインストールの対策。アプリ情報のページは閲覧できません。
  - 10分間通信できないと友達に通知されます
- 電源を切るのは自由です。通知せず、友達の画面に「電源オフ」と出ます。
- 60秒の猶予システム。この間にアプリやWebサイトを正しく終了するためです。
- Android の画面の[白黒表示](#白黒表示android)。

## インストール（参加する人）

### 1. Pinohub をサーバーに接続する

1. サーバーの管理者から届く Tailscale の「ノード共有」の招待を受け入れる
2. [Pinohub](https://github.com/3pino/pinohub)（v0.3.16 以降）をインストールする
3. Pinohub の初期設定で tailnet にログインし、管理者から教わったサーバーのアドレス（例: `http://100.x.y.z:8100`）を指定する

### 2. アプリを入れる

[最新のリリース](https://github.com/3pino/offsave/releases/latest)から、デバイスに合ったファイルをダウンロードします。ファイルは署名してあります。

| デバイス | ファイル | 入れ方 |
|---|---|---|
| Android（arm64） | `offsave_*_android-arm64.apk` | ダウンロードした APK を開く。「この提供元のアプリを許可」の確認が出たら許可する |
| Windows | `offsave_*_x64-setup.exe` | 実行してインストールする。「Windows によって PC が保護されました」と出たら「詳細情報」→「実行」<!-- check-typos:ignore --> |
| Linux（Ubuntu 26.04 以降 / Debian） | `offsave_*_amd64.deb` | `sudo apt install ./offsave_*_amd64.deb` |

入れたあとの更新は、アプリの「設定」の一番下の「バージョン」からできます。新しい版があると、「設定」に点が出ます。

### 3. アプリを開く

アプリを起動して「同意して接続する」を押します。Offsave にアドレスの設定はありません。Pinohub のサーバーに接続します。デバイスの名前は、tailnet の名前です（Pinohub v0.3.20 以降。それより前で登録すると「Android」になります）。

- Pinohub が停止していたり、サーバーに接続できなかったりする間も、Android の制限は最後に受け取った内容で続きます。
- Pinohub のサーバーを別のサーバーに変えると、Android では最初の画面が出ます。登録し直すまで、今の制限は続きます。

### 4. Android の監視を有効にする

「設定」→「このデバイスの監視」に、必要な 6 項目の確認が出ます。足りないものは、ボタン 1 つでまとめて付けます。このボタンは [Shizuku](https://shizuku.rikka.app/) を使うので、先に Shizuku のアプリを入れて開始しておきます（付けたあとは止めても構いません）。
「設定の書き込みの権限」は[決済アプリを使うとき](#決済アプリを使うとき)と[白黒表示](#白黒表示android)、「使用状況へのアクセス」は決済アプリを使うときにのみ必須です。

そのあと、「設定」→「友達」で相手を検索して申請し、承認してもらいます。

### 決済アプリを使うとき

PayPay など一部のアプリは、 Offsave が Accessibility を使っていることを検知し動作しなくなります。Offsave は、そのアプリを開いている間のみ、Accessibility を無効化することができます。[Widfull](https://github.com/3pino/widfull)（v0.0.6 以降）の Accessibility も一緒に無効化します。対象のアプリは、「設定」の「一時停止するアプリ」で決めます。一覧はサーバーの全員で 1 つで、誰でも追加・削除できます。追加・削除すると、全員に通知されます。

- 「監視を一時停止するアプリ」を開いているとき、利用時間はカウントされます。
- 「監視を一時停止するアプリ」を開いているとき、制限の表示（ブロック）はできません。
- 別のアプリへの切り替え・画面オフ・30 分経過のいずれかで、監視を再開します。
- 使うデバイスに、「設定の書き込みの権限」と「使用状況へのアクセス」権限が必要です。Shizuku が動いていれば「このデバイスの監視」から付けられます。Shizuku を使わずに PC で付ける場合:
    ```
    adb shell pm grant dev.offsave.app android.permission.WRITE_SECURE_SETTINGS
    ```

## 白黒表示（Android）

「設定」の「白黒表示」で「白黒で表示」をオンにすると、画面が白黒になります。友達には通知されません。

- 「カラーのアプリ」でオンにしたアプリは、開いている間カラーになります。
- 「5 分間カラー」か、クイック設定の「白黒」で、5 分間カラーになります。

### 白黒のまま戻らないとき

| 起きたこと | 戻し方 |
|---|---|
| Offsave が強制停止された | Offsave を開く |
| Offsave のデータを消した | Offsave を開く |
| 「設定の書き込みの権限」が外れた | 権限を付け直すか、色補正をオフにする |
| PC の adb などで、確認の画面なしに Offsave を削除した | 色補正をオフにする |

色補正は、Android の「設定」→「ユーザー補助」→「色と動き」→「色補正」です。場所は機種で違います。

## サーバーを動かす（管理者）

サーバーは [3pino Works Server](https://github.com/3pino/pino-works-server)（3pino のアプリの共通のサーバー）です。Offsave はその `/offsave` の下にあります。動かし方・環境変数・自動更新は、そちらの README を見てください。Offsave 固有の設定は [Offsave の部分の説明](https://github.com/3pino/pino-works-server/blob/master/crates/offsave/README.md)。

- 友達を招待するには、Tailscale の管理画面でサーバー機を[ノード共有](https://tailscale.com/kb/1084/sharing)します（Disnans と同じ）。**共有で入った人は、ACL で許可したポートにしか届きません。** サーバーのポート（8100）を許可してください（足さないと、友達の側は接続が止まったままになります）。旧アドレス（8090）も待ち受けている間は、8090 も許可してください。

```jsonc
// Access Controls（login.tailscale.com/admin/acls）の "acls" に足す。"server" は hosts に書いたサーバー機の名前。
{ "action": "accept", "src": ["autogroup:shared"], "dst": ["server:8100"] }
```

サーバー管理者は、全員のデータを見られ、DB も書き換えられます。相互監視の前提で、管理者を信頼する運用です。

## 既知の限界

検知も通知もできないもの（[設計メモ](development/design/overview.md#7-既知の限界検知も通知もできないもの)）:

- Android: 別プロファイル（Work profile・Private Space・アプリのクローン）の中での利用内容。
- 全 OS: 未登録のデバイスでの利用。
- 決済アプリ用の一時停止（上記）の間は、制限を表示できない。他の方法で監視が外れたときと違い、一時停止・再開は友達に通知されない（一覧の変更は全員に通知され、一時停止中はデバイスの一覧に出る）。
- サイトを数えられるのは、対応ブラウザのみ。対応外のブラウザではサイトの制限が効かず、友達に通知もされない（ブラウザのアプリとしての利用時間は数える）。
- 対応ブラウザのうち、動作を確認したのは Chrome と Firefox（161）。他は未確認。

## 開発

開発・テスト・リリースの手順は [CONTRIBUTING.md](CONTRIBUTING.md)、設計の経緯と決定事項は [development/design/overview.md](development/design/overview.md) にあります。

## ライセンス

MIT
