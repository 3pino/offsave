// アプリのアップデートの「仕組み」（Tauri のアップデーター・APK の取得・GitHub のリリース）を、土台の UpdateBackend へつなぐ。
// 仕組みは土台（@3pino/app-kit-web/updater の createGithubUpdateBackend）が持つ。ここで決めるのは、リポジトリ名だけ。
// API が上限（403・429）のときは、デバイス側でタグを読む（apk-updater の latest_tag）。
import { createGithubUpdateBackend, releasesUrl, type UpdateBackend } from '@3pino/app-kit-web/updater';

export const REPO = '3pino/offsave';
export const RELEASES_URL = releasesUrl(REPO);

export const tauriUpdateBackend = (): UpdateBackend => createGithubUpdateBackend({ repo: REPO });
