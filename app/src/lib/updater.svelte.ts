import { createGithubUpdater } from '@3pino/app-kit-web/updater';
import { ui } from './ui.svelte';

export const updater = createGithubUpdater({ repo: '3pino/offsave', confirm: ui.confirm });
