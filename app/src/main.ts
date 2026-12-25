import { mount } from 'svelte';
import { installDiagCapture } from '@3pino/app-kit-web/diag';
import './app.css';
import App from './App.svelte';

installDiagCapture();

mount(App, { target: document.getElementById('app')! });
