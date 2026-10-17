/** Real preload and renderer, isolated synthetic IPC: never requests OS access or captures a screen. */
import { app, BrowserWindow, ipcMain } from 'electron';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import type { DesktopPreferences, DesktopState } from '../../contracts/desktop';

const startURL = process.env.IMPO_DESKTOP_DEV_URL || 'http://127.0.0.1:5190/app/';
assert.ok(['127.0.0.1', 'localhost'].includes(new URL(startURL).hostname), 'Synthetic IPC is limited to a local fixture');
const timeout = setTimeout(() => { console.error('Computer access smoke timed out'); app.exit(1); }, 75_000);
app.on('window-all-closed', () => {});

async function main() {
  const profile = await mkdtemp(join(tmpdir(), 'impo-computer-access-'));
  app.setPath('appData', profile);
  app.setPath('userData', profile);
  const output = resolve(__dirname, '../../../../.local/computer-access-ui');
  await mkdir(output, { recursive: true });
  const preferences: DesktopPreferences = { paused: true, files: false, shell: false, screen: false, input: false, open: false, roots: ['/synthetic/chosen-folder'] };
  let state: DesktopState = {
    connected: false, preferences: structuredClone(preferences), activity: '',
    permissions: { screen: 'unknown', accessibility: 'unknown' },
    helper: { name: 'Impo Computer Use', status: 'not-started' },
  };
  let recoveries = 0, configurations = 0, permissionRequests = 0, reveals = 0, drags = 0;
  let completeRecovery: (() => void) | undefined;
  let recoveryFailure = true;
  const handle = (name: string, fn: (...args: unknown[]) => unknown) => ipcMain.handle(`impo:${name}`, (_event, ...args) => fn(...args));
  handle('connect', () => undefined);
  handle('disconnect', () => undefined);
  handle('state', () => structuredClone(state));
  handle('app-info', () => ({ version: '0.1.33', build: 33 }));
  handle('update', () => ({ status: 'idle' }));
  handle('configure', value => {
    configurations++;
    state.preferences = { ...state.preferences, ...value as Partial<DesktopPreferences> };
    return structuredClone(state);
  });
  handle('permission', () => { permissionRequests++; });
  handle('reveal-computer-use', () => { reveals++; });
  ipcMain.on('impo:drag-computer-use', () => { drags++; });
  handle('refresh-permissions', async () => {
    recoveries++;
    state.helper = { name: 'Impo Computer Use', status: 'starting' };
    await new Promise<void>(resolve => { completeRecovery = resolve; });
    if (recoveryFailure) {
      state.helper = { name: 'Impo Computer Use', status: 'error', error: 'Computer Use could not start. Choose Retry Computer Use.' };
      throw new Error('Synthetic helper connection failure');
    }
    state.helper = { name: 'Impo Computer Use', status: 'ready' };
    state.permissions = { screen: 'authorized', accessibility: 'authorized' };
    return structuredClone(state);
  });
  let window: BrowserWindow | undefined, passed = false;
  try {
    await app.whenReady();
    window = new BrowserWindow({ width: 1200, height: 950, title: 'Impo computer access fixture', webPreferences: {
      preload: resolve(__dirname, '../src/preload.js'), contextIsolation: true, sandbox: true, nodeIntegration: false,
    } });
    window.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
    window.webContents.session.setPermissionRequestHandler((_contents, _permission, callback) => callback(false));
    window.webContents.session.setPermissionCheckHandler(() => false);
    await window.loadURL(startURL);
    const js = async <T = unknown>(script: string): Promise<T> => {
      try { return await window!.webContents.executeJavaScript(script); }
      catch (error) { throw new Error(`Renderer check failed: ${script}`, { cause: error }); }
    };
    const wait = async (condition: string) => {
      for (let i = 0; i < 160; i++) { if (await js(condition)) return; await delay(50); }
      throw new Error(`UI did not reach: ${condition}`);
    };
    const click = async (label: string) => {
      // Settings rows carry a detail line; match them by their title.
      const find = `Array.from(document.querySelectorAll('button,a')).find(element=>element.checkVisibility()&&(element.getAttribute('aria-label')||element.querySelector('.row-title')?.textContent.trim()||element.innerText.trim())===${JSON.stringify(label)})`;
      await wait(`!!(${find})`);
      const point = await js<{ x: number; y: number }>(`(() => { const element=${find}; element.scrollIntoView({block:'nearest'}); const r=element.getBoundingClientRect(); return {x:Math.round(r.x+r.width/2),y:Math.round(r.y+r.height/2)}; })()`);
      window!.webContents.sendInputEvent({ type: 'mouseDown', ...point, button: 'left', clickCount: 1 });
      window!.webContents.sendInputEvent({ type: 'mouseUp', ...point, button: 'left', clickCount: 1 });
    };
    const settingsIndex = '!!document.querySelector("#settings-title")?.checkVisibility()';
    // Settings is a page: Back leaves a panel for the index, then the index for the previous page.
    const backToIndex = async () => { await click('Back'); await wait(settingsIndex); };
    const closeSettings = async () => {
      for (let i = 0; i < 4 && await js('location.pathname === "/app/settings"'); i++) {
        const before = await js<string>('location.href');
        await click('Back');
        await wait(`location.href !== ${JSON.stringify(before)}`);
      }
    };
    const computerText = `document.querySelector('[aria-labelledby="settings-computer-title"]')?.innerText || ''`;
    const shot = async (name: string) => {
      await delay(150);
      await writeFile(join(output, name), (await window!.webContents.capturePage()).toPNG());
    };
    await wait('!!document.querySelector("textarea")');
    await js(`(() => { const field=document.querySelector('textarea'); Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set.call(field,'Keep this computer access draft.'); field.dispatchEvent(new Event('input',{bubbles:true})); })()`);
    await click('Settings');
    await wait(settingsIndex);
    await click('Appearance');
    await click('Light');
    await backToIndex();
    await wait('document.body.innerText.includes("Impo 0.1.33 (build 33)")');
    await shot('installed-version-light.png');
    await click('This computer');
    await wait(`(${computerText}).includes('Computer access is paused.')`);
    assert.doesNotMatch(await js<string>(computerText), /This computer is available/);
    assert.match(await js<string>(computerText), /Impo Computer Use is included with Impo/);
    assert.equal(recoveries, 0);
    assert.equal(permissionRequests, 0);
    assert.equal(configurations, 0);

    state.preferences.paused = false;
    state.connected = true;
    await wait(`(${computerText}).includes('No computer capabilities are enabled.')`);
    assert.doesNotMatch(await js<string>(computerText), /This computer is available/);
    state.preferences.input = true;
    state.helper = { name: 'Impo Computer Use', status: 'ready' };
    state.permissions = { screen: 'authorized', accessibility: 'authorized' };
    await wait(`(${computerText}).includes('Enable Screen sharing before using the keyboard and mouse.')`);
    assert.doesNotMatch(await js<string>(computerText), /This computer is available/);
    assert.equal(configurations, 0, 'Legacy input state is explained without changing preferences');
    state.preferences.input = false;
    state.preferences.files = true;
    state.preferences.roots = [];
    await wait(`(${computerText}).includes('Choose a folder to make file access or commands available.')`);
    assert.doesNotMatch(await js<string>(computerText), /This computer is available/);
    state.preferences.files = false;
    state.preferences.roots = [...preferences.roots];
    state.preferences.screen = true;
    state.preferences.input = true;
    state.helper = { name: 'Impo Computer Use', status: 'ready' };
    state.permissions = { screen: 'denied', accessibility: 'denied' };
    const expectedPreferences = structuredClone(state.preferences);
    await wait(`(${computerText}).includes('Some enabled capabilities need attention below.')`);
    assert.match(await js<string>(computerText), /0 of 2 allowed/);
    assert.match(await js<string>(computerText), /Let your agent see what is on your screen/);
    await js(`document.querySelector('.computer-permission-guide')?.scrollIntoView({block:'start'})`);
    await shot('permissions-denied-light.png');
    await click('Retry Computer Use');
    const retryButton = `Array.from(document.querySelectorAll('button')).find(button=>button.innerText.includes('Retry Computer Use'))`;
    await wait(`(${retryButton})?.disabled === true`);
    await js(`for(let i=0;i<8;i++)(${retryButton}).click()`);
    await delay(100);
    assert.equal(recoveries, 1, 'Rapid retries share one pending request');
    assert.equal(await js('Array.from(document.querySelectorAll(\'button\')).find(button=>button.innerText.trim()===\'Open Screen Recording Settings\').disabled'), true);
    completeRecovery!();
    await wait(`(${computerText}).includes('Synthetic helper connection failure')`);
    assert.deepEqual(state.preferences, expectedPreferences);
    await shot('helper-failure-light.png');
    await backToIndex();
    await click('Appearance');
    await click('Dark');
    await backToIndex();
    await click('This computer');
    await click('Retry Computer Use');
    await wait(`(${retryButton})?.disabled === true`);
    assert.equal(recoveries, 2);
    recoveryFailure = false;
    completeRecovery!();
    await wait(`(${computerText}).includes('This computer is available to your agent.')`);
    await wait(`!(${computerText}).includes('Synthetic helper connection failure')`);
    assert.deepEqual(state.preferences, expectedPreferences, 'Recovery does not enable or change capabilities');
    assert.equal(configurations, 0);
    assert.equal(permissionRequests, 0, 'Recovery never requests a permission grant');
    await wait(`(${computerText}).includes('Permissions ready')`);
    await shot('permissions-ready-dark.png');

    state.permissions = { screen: 'denied', accessibility: 'denied' };
    await wait(`(${computerText}).includes('0 of 2 allowed')`);
    await click('2. Accessibility');
    await delay(1200);
    assert.equal(await js('Array.from(document.querySelectorAll("button")).find(button=>button.innerText.trim()==="2. Accessibility").getAttribute("aria-pressed")'), 'true', 'Polling preserves a manually selected step');
    await click('1. Screen Recording');
    await click('Open Screen Recording Settings');
    for (let i = 0; i < 40 && !permissionRequests; i++) await delay(25);
    assert.equal(permissionRequests, 1, 'Explicit permission button uses real preload IPC');
    state.permissions.screen = 'authorized';
    await wait('Array.from(document.querySelectorAll("button")).find(button=>button.innerText.trim()==="2. Accessibility").getAttribute("aria-pressed")==="true"');
    assert.equal(await js('!!Array.from(document.querySelectorAll("button")).find(button=>button.innerText.trim()==="1. Screen Recording")?.querySelector("svg")'), true, 'Real grant adds a completed checkmark');
    await click('1. Screen Recording');
    await delay(1200);
    assert.equal(await js('Array.from(document.querySelectorAll("button")).find(button=>button.innerText.trim()==="1. Screen Recording").getAttribute("aria-pressed")'), 'true', 'Completed steps remain manually reviewable');
    state.permissions = { screen: 'denied', accessibility: 'restricted' };
    await click('2. Accessibility');
    await wait(`(${computerText}).includes('Restricted by macOS')`);
    assert.equal(await js('Array.from(document.querySelectorAll("button")).find(button=>button.innerText.trim()==="Open Accessibility Settings").disabled'), true);
    await click('1. Screen Recording');
    await click('Show in Finder');
    for (let i = 0; i < 40 && !reveals; i++) await delay(25);
    assert.equal(reveals, 1);
    await wait('!Array.from(document.querySelectorAll("button")).find(button=>button.innerText.trim()==="Drag Impo Computer Use").disabled');
    await js('void window.impoDesktop.onComputerUseDragError(message=>{window.__computerDragError=message})');
    const dragPoint = await js<{ x: number; y: number }>('(() => { const button=Array.from(document.querySelectorAll("button")).find(button=>button.innerText.trim()==="Drag Impo Computer Use"); button.scrollIntoView({block:"center"}); const r=button.getBoundingClientRect(); return {x:Math.round(r.x+r.width/2),y:Math.round(r.y+r.height/2)}; })()');
    window.webContents.sendInputEvent({ type: 'mouseMove', ...dragPoint });
    window.webContents.sendInputEvent({ type: 'mouseDown', ...dragPoint, button: 'left', clickCount: 1 });
    for (const distance of [4, 12, 28, 48]) {
      window.webContents.sendInputEvent({ type: 'mouseMove', x: dragPoint.x + distance, y: dragPoint.y, button: 'left' });
      await delay(30);
    }
    window.webContents.sendInputEvent({ type: 'mouseUp', x: dragPoint.x + 48, y: dragPoint.y, button: 'left', clickCount: 1 });
    for (let i = 0; i < 40 && !drags; i++) await delay(25);
    assert.equal(drags, 1, 'Actual preload forwards the fixed-target native drag signal');
    window.webContents.send('impo:computer-use-drag-error', 'Synthetic native drag failure');
    await wait('window.__computerDragError==="Synthetic native drag failure"');
    await wait(`(${computerText}).includes('Synthetic native drag failure')`);
    assert.match(await js<string>(computerText), /Choose Show in Finder, then use the \+ button/);
    await click('Show in Finder');
    await wait(`!(${computerText}).includes('Synthetic native drag failure')`);
    await click('Replay guide');
    await js('document.querySelector(".computer-permission-figure").scrollIntoView({block:"center"})');
    await shot('permissions-denied-dark.png');
    assert.equal(await js('getComputedStyle(document.querySelector(".permission-demo-drag")).animationName'), 'permission-demo-drag');
    await window.webContents.debugger.attach('1.3');
    await window.webContents.debugger.sendCommand('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-reduced-motion', value: 'reduce' }] });
    await wait('getComputedStyle(document.querySelector(".permission-demo-drag")).animationName==="none"');
    await shot('permissions-reduced-motion-dark.png');
    window.webContents.debugger.detach();
    window.setMinimumSize(320, 400);
    window.setContentSize(360, 800);
    await delay(150);
    assert.equal(await js('document.documentElement.scrollWidth > innerWidth'), false);
    await js(`(${retryButton}).scrollIntoView({block:'end'})`);
    await shot('permissions-narrow-dark.png');
    await closeSettings();
    await wait('!!document.querySelector("textarea")');
    assert.equal(await js('document.querySelector("textarea").value'), 'Keep this computer access draft.');
    window.destroy();
    window = new BrowserWindow({ width: 1200, height: 950, title: 'Impo browser fixture without native bridge', webPreferences: { contextIsolation: true, sandbox: true, nodeIntegration: false } });
    await window.loadURL(startURL);
    await wait('!!document.querySelector("textarea")');
    assert.equal(await js('typeof window.impoDesktop'), 'undefined');
    await click('Settings');
    await wait(settingsIndex);
    await click('Appearance');
    for (const appearance of ['Light', 'Dark']) {
      await click(appearance);
      assert.equal(await js('Array.from(document.querySelectorAll("button")).some(button=>button.innerText.trim()==="This computer")'), false);
      assert.equal(await js('!!document.querySelector(".computer-permission-guide")'), false);
      assert.doesNotMatch(await js<string>('document.body.innerText'), /Impo 0\.1\.33|Checking installed version|About Impo/);
      await shot(`browser-apps-${appearance.toLowerCase()}.png`);
    }
    window.setMinimumSize(320, 400);
    window.setContentSize(320, 800);
    await delay(150);
    assert.equal(await js('document.documentElement.scrollWidth > innerWidth'), false);
    await shot('browser-apps-narrow-dark.png');
    await writeFile(join(output, 'receipt.json'), JSON.stringify({ checkedAt: new Date().toISOString(), passed: true,
      appInfo: { version: '0.1.33', build: 33 }, recoveries, configurations, permissionRequests, reveals, drags,
      actualPreload: true, helperAndPermissionsSynthetic: true, noOSRequests: true,
      preservedPreferences: state.preferences, draftPreserved: true,
      checks: ['installed version', 'paused state', 'no enabled capabilities', 'legacy input without screen blocker', 'missing folder blocker', 'permission blockers', 'helper failure', 'single-flight retry', 'retry preserves preferences', 'permission IPC', 'manual step stability and automatic advance', 'Finder and native drag IPC', 'reduced motion', 'light and dark', 'narrow without overflow', 'browser without bridge hides all native controls/version'],
    }, null, 2) + '\n');
    passed = true;
    console.log('Computer access UI passed: installed version, truthful blocked states, helper ownership, explicit single-flight recovery, unchanged preferences/draft, real preload IPC, light/dark/narrow. OS access remains synthetic.');
  } finally {
    if (!passed && window && !window.isDestroyed()) {
      await writeFile(join(output, 'failure.png'), (await window.webContents.capturePage()).toPNG());
      await writeFile(join(output, 'failure.txt'), await window.webContents.executeJavaScript('document.body.innerText'));
    }
    window?.destroy();
    await rm(profile, { recursive: true, force: true });
    clearTimeout(timeout);
  }
}
main().then(() => app.exit(0)).catch(error => { console.error(error); app.exit(1); });
