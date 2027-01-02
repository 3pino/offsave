# 開発の手引き

最終更新: v0.3.21-beta.1

Offsave の開発・リリースの手順です。利用・運用の説明は [README.md](README.md)、設計の決定事項は [development/design/overview.md](development/design/overview.md)にあります。

## 構成

- `crates/core`: ルールの判定（猶予・一時解除・日付の境界）、利用区間の和集合、サーバーとの型。
- サーバー: [3pino/pino-works-server](https://github.com/3pino/pino-works-server) の `crates/offsave`（axum + SQLite。REST と Pinohub の `up`。デバイスの WebSocket（`/api/ws/device`）は前の版のアプリ向け）。サーバーは `crates/core` をタグで固定して読む。プロトコル（`crates/core/src/protocol.rs`）を変えたら、ここをリリースしてから、サーバーの `offsave-core` のタグを上げて、サーバーをリリースする。
- `app`: Tauri + Svelte の画面。見た目は [@3pino/design-system](https://github.com/3pino/design-system)・[ui-kit-web](https://github.com/3pino/ui-kit-web)・[app-kit-web](https://github.com/3pino/app-kit-web)（Disnans と同じ）。色相は 144（`app/src/app.css`）。アイコンはリポジトリ直下の `icon.svg` から `npm run icons`。
- 戻る操作（Android の戻る・PC の Alt+←）: `ui.pushLayer` で、開いているサブ画面・ダイアログを積む。戻ると、新しいものから 1 つずつ閉じ、何も開いていなければ、ホーム以外のタブからホームへ戻り、ホームなら、アプリが裏に回る。サブ画面を作るときは、`$effect` の中で `ui.pushLayer` を呼び、返り値を返す（`Settings.svelte` を参照）。
- Android のアプリ更新（APK を取ってインストーラーを開く）は、共通の [3pino/tauri-kit](https://github.com/3pino/tauri-kit) の `apk-updater`。取ってよいリポジトリは `app/src-tauri/tauri.conf.json` の `plugins.apk-updater.repo`。権限の確認と付与（`shizuku`）・Pinohub との連携（`pinohub`）も tauri-kit のプラグイン。
- `app/src-tauri/plugins/enforcer`: Android の強制（Kotlin）。`Engine.kt` は `crates/core` の判定の移植で、`crates/core/tests/vectors/engine.json` を両方で試験して一致を保つ。

仕組み:

```
Android ── Pinohub（60 秒ごとのハートビート）──▶ サーバー（SQLite）◀── 友達のデバイス
   │  Accessibility で前面のアプリ・サイトを検知              │  ルール・利用の集計・イベント
   └─ 制限に達したら、全画面で知らせる → 猶予 1 分 → ブロック └─ ハートビートが途絶えたら友達に通知
```

サーバーのアドレスは Pinohub が持つ（このアプリに設定は無い）。デバイスの送信は Pinohub の `up`（`Link.kt`）、画面の REST は Pinohub のアドレスの `/offsave` に直接つなぐ（`app/src/lib/pinohub.svelte.ts`）。接続できない間の表示は app-kit-web の `pinohub`（`connection.svelte.ts`・`connectionCause.ts`）。

## テスト

CI（`.github/workflows/ci.yml`）は、次に加えて `check-docs`・`check-pins`・`check-app offsave`・`release-version check` と、Android・デスクトップのビルドを確認する。

```sh
git config core.hooksPath .githooks                  # 一度だけ。commit の前に check-typos --staged（誤字・画面の言葉）を動かす
npx --yes -p github:3pino/works#v0.29.10 check-typos   # 誤字・文言の決まり（誤字を直したら 3pino/works の scripts/typos.tsv に、Offsave 独自の語は scripts/typos.tsv に足す）
cargo test --workspace && cargo clippy --workspace --all-targets   # 判定ロジック
cd app && npm install && npm run check && npm test                 # 画面の型検査・試験
cd app/src-tauri/gen/android && ./gradlew :tauri-plugin-enforcer:testDebugUnitTest :tauri-plugin-apk-updater:testDebugUnitTest
                                             # Android の判定・追跡（Rust と共通の試験データ）
```

push の前には、`.githooks/pre-push` が CI の検査のうちコンパイルの要らないものを動かします。

判定ロジック（`crates/core/src/engine.rs`）を変えたら、Kotlin の `Engine.kt` も同じに直し、`engine.json` に試験を足します。

## ビルド

Android（x86_64 のエミュレーター向けのデバッグ版）:

```sh
cd app
export ANDROID_HOME=$HOME/Android/Sdk NDK_HOME=$ANDROID_HOME/ndk/<版> JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
npx tauri android build --debug --target x86_64 --apk       # 実機（arm64）は --target aarch64
```

開発用のサーバー（隣に clone した 3pino/pino-works-server で動かす）:

```sh
cd ../pino-works-server && PINO_DEV=1 PINO_DATA_DIR=/tmp/pino-dev cargo run -p pino-works-server
```

接続先は Pinohub が決める。

- PC: 環境変数 `PINOHUB_SERVER_URL=http://127.0.0.1:8100` を付けて起動する。
- Android: Pinohub のサーバーを開発用のサーバーに切り替える（全アプリが切り替わる。エミュレーターからは `http://10.0.2.2:8100`）。

`npx tauri dev`・`npx tauri android dev` の最初の画面には、開発モードのユーザー名の欄がある。Android では空にする（Pinohub の接続は、開発モードの既定のユーザーになる）。

## 開発者 CLI

起動中のデスクトップ版（Windows・Linux）は、Pinohub の `3pino-works` コマンドで操作できます（コマンドの説明は [Pinohub の docs/dev-cli.md](https://github.com/3pino/pinohub/blob/main/docs/dev-cli.md)）。Android 版には入っていません。

```sh
3pino-works dev offsave screenshot offsave.png
3pino-works dev offsave dom '.shell-main' --text
3pino-works dev offsave mobile on
3pino-works dev offsave eval 'document.title'
```

アプリの起動中は、同じデバイスの同じ利用者が動かす他のプログラムも、アプリを操作して内容（友達の利用状況を含む）を取得できます。

## 更新の仕組み

- **Android**: アプリの「設定」の一番下の「バージョン」が、GitHub の最新リリースを見て、APK を取ってインストーラーを開く。新しい版があると、トーストと「設定」の点で知らせる。APK はリリースの鍵で署名してあり、Android のインストーラーが「入っているアプリと同じ鍵」でないと入れない（ダウンロード元もこのリポジトリのリリースに限る）。
- **Windows / Linux（デスクトップ）**: Tauri のアップデーター。`latest.json` を見て、署名（minisign）を確認してから入れる。公開鍵はアプリに入っている。
- **更新の前の保存と復元**: tauri-kit の `tauri-plugin-update-restart`。タブ・設定のサブ画面・ウィンドウの位置と大きさが戻る。戻す内容は `app/src/App.svelte` の `updateRestart` に渡す。終了では `pagehide` が出ないので、終了の前の処理も同じ場所に書く。Android の監視は、更新の後に `BootReceiver` と Accessibility Service の再接続で再開する。
- **サーバー**: pino-works-server の自動更新（そちらの README）。

## リリースの作り方

```sh
npx --yes -p github:3pino/works#v0.29.10 release-version bump X.Y.Z   # 版をそろえる（scripts/version-files.txt の全ファイルと Cargo.lock）
git commit -am "vX.Y.Z" && git push
git tag -a vX.Y.Z -m "..." && git push origin vX.Y.Z   # Actions がビルドし、署名して、Release を公開する
```

署名の鍵（手元の `~/.config/offsave-keys/`、GitHub の Secrets にも同じもの）:

| 鍵 | 用途 | 失うと |
|---|---|---|
| `android.jks`（`android.password`） | APK の署名 | 既存のアプリを更新できない（全員がアンインストールして入れ直し。デバイス管理者の解除も必要） |
| `updater.key`（`updater.password`） | デスクトップの自動更新の署名 | 既存のデスクトップ版が自動更新できない（入れ直し） |

**鍵は必ずバックアップすること**（リポジトリには入れない）。手元でリリース署名の APK を作るときも、同じ鍵を `~/.config/offsave-keys/` から読む。
