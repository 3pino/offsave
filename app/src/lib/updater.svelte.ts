// App self-update state wired to @3pino/app-kit-web/updater.
import { createGithubUpdater } from '@3pino/app-kit-web/updater';
import { ui } from './ui.svelte';

// `confirm` is asked only when an update would interrupt work in progress.
export const updater = createGithubUpdater({ repo: '3pino/offsave', confirm: ui.confirm });
