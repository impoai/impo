/** Actual main/preload permission wiring with an isolated profile and a fake native helper. */
import { app, BrowserWindow, dialog, shell } from 'electron';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync } from 'node:fs';
import { rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { randomUUID } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';
import { MacHelper, type HelperStatus } from '../src/native/mac-helper';
import * as macPermissions from '../src/native/mac-permissions';
import { DesktopRewind } from '../src/rewind';
import { storageKey } from '../src/storage';
import type { DesktopState } from '../../contracts/desktop';

process.env.IMPO_DESKTOP_DEV_URL ||= 'http://127.0.0.1:5190/app/';
process.env.IMPO_DESKTOP_API_ORIGIN ||= 'http://127.0.0.1:3051';
app.on('window-all-closed', () => {});
process.on('uncaughtException', error => { console.error(error); app.exit(1); });
const timeout = setTimeout(() => { console.error('Computer Use main smoke timed out'); app.exit(1); }, 60_000);

async function main() {
  assert.equal(process.platform, 'darwin', 'This check exercises the macOS bridge');
  // Main must register its Clerk scheme before Electron's first ready event.
  const profile = mkdtempSync(join(tmpdir(), 'impo-computer-use-main-'));
  app.setPath('appData', profile); app.setPath('userData', profile);
  const helperPath = join(profile, 'Fake Computer Use.app');
  const missingHelper = process.env.IMPO_DESKTOP_TEST_MISSING_HELPER === '1';
  if (!missingHelper) mkdirSync(helperPath);
  process.env.IMPO_COMPUTER_USE_APP = helperPath;
  const preferences = { paused: true, files: false, shell: false, screen: true, input: false, open: false, roots: [] };
  const accountDirectory = join(profile, 'Impo Development', 'accounts', storageKey('alice'));
  mkdirSync(accountDirectory, { recursive: true });
  writeFileSync(join(accountDirectory, 'preferences.json'), JSON.stringify(preferences));
  const output = resolve(__dirname, '../../../../.local/computer-use-main');
  mkdirSync(output, { recursive: true });
  const grants: HelperStatus = { screen: 'granted', accessibility: true, microphone: 'denied' };
  let running = false, cached: HelperStatus | null = null, starts = 0, restarts = 0, confirmations = 0, recording = false, statusReads = 0;
  let restartGate: Promise<void> | undefined, releaseRestart: (() => void) | undefined;
  let requestGate: Promise<void> | undefined, releaseRequest: (() => void) | undefined;
  const requests: { what: string; pane: boolean }[] = [], registrations: string[][] = [];
  const readyOptions: ({ retry?: boolean } | undefined)[] = [];
  const originals = new Map<string, unknown>();
  const replace = (name: keyof MacHelper, implementation: unknown) => {
    originals.set(name, MacHelper.prototype[name]);
    (MacHelper.prototype as unknown as Record<string, unknown>)[name] = implementation;
  };
  replace('present', () => true);
  replace('running', () => running);
  replace('busy', () => false);
  replace('failedToStart', () => false);
  replace('failure', () => '');
  replace('cachedStatus', () => cached);
  replace('lastKnownStatus', () => cached);
  replace('ready', async (options?: { retry?: boolean }) => {
    readyOptions.push(options);
    if (!running) { starts++; running = true; }
    return true;
  });
  replace('status', async () => { assert.ok(running); statusReads++; cached = { ...grants }; return cached; });
  replace('request', async (what: string, pane = false) => { assert.ok(running); requests.push({ what, pane }); await requestGate; cached = { ...grants }; return cached; });
  replace('restart', async () => {
    restarts++; running = false; cached = null;
    await restartGate;
    running = true; cached = { ...grants }; return true;
  });
  replace('stop', async () => { running = false; cached = null; });
  for (const method of ['screenshot', 'windows', 'window', 'execute', 'audioStart', 'audioStatus', 'audioStop'] as const) {
    replace(method, () => { throw new Error(`Unsafe native action attempted by smoke: ${method}`); });
  }
  const rewindState = DesktopRewind.prototype.state;
  DesktopRewind.prototype.state = function () { return { ...rewindState.call(this), ...(recording ? { status: 'recording' as const } : {}) }; };
  const showMessageBox = dialog.showMessageBox;
  const permissionMethods = { askScreen: macPermissions.askScreen, askAccessibility: macPermissions.askAccessibility, status: macPermissions.status };
  let parentPermissionRequests = 0, missingHelperStatusReads = 0;
  const forbidParentPermission = () => { parentPermissionRequests++; throw new Error('Parent-app permission request attempted'); };
  Object.assign(macPermissions, { askScreen: forbidParentPermission, askAccessibility: forbidParentPermission,
    ...(missingHelper ? { status: () => { missingHelperStatusReads++; throw new Error('Missing-helper status probed the parent identity'); } } : {}) });
  const showItemInFolder = shell.showItemInFolder;
  const revealed: string[] = [], dragged: string[] = [];
  shell.showItemInFolder = path => { revealed.push(path); };
  dialog.showMessageBox = (async (...args: unknown[]) => {
    const options = args.at(-1) as Electron.MessageBoxOptions;
    assert.equal(options.message, 'Allow these computer capabilities?', 'No unexpected native dialog may be accepted');
    confirmations++; return { response: 1, checkboxChecked: false };
  }) as typeof dialog.showMessageBox;
  const originalFetch = globalThis.fetch, deviceId = randomUUID();
  globalThis.fetch = async (input, init) => {
    const url = new URL(String(input));
    if (url.origin === process.env.IMPO_DESKTOP_API_ORIGIN && url.pathname === '/api/v1/devices/register') {
      const body = JSON.parse(String(init?.body)); registrations.push(body.tools);
      return new Response(JSON.stringify({ deviceId }), { status: 200 });
    }
    if (url.origin === process.env.IMPO_DESKTOP_API_ORIGIN && /\/devices\/[^/]+\/tool-invocations$/.test(url.pathname)) {
      return new Response(JSON.stringify({ invocations: [] }), { status: 200 });
    }
    return originalFetch(input, init);
  };
  let window: BrowserWindow | undefined, success = false, phase = 'startup';
  try {
    require('../src/main');
    await app.whenReady();
    for (let attempt = 0; attempt < 200; attempt++) {
      window = BrowserWindow.getAllWindows()[0];
      if (window && !window.webContents.isLoading()) break;
      await delay(50);
    }
    assert.ok(window);
    const js = <T = unknown>(script: string): Promise<T> => window!.webContents.executeJavaScript(script);
    const state = () => js<DesktopState>('window.impoDesktop.state()');
    const until = async (check: () => boolean | Promise<boolean>, reason: string) => {
      for (let attempt = 0; attempt < 160; attempt++) { if (await check()) return; await delay(50); }
      throw new Error(reason);
    };
    await until(async () => (await js<boolean>('!!window.impoDesktop')) && (await state()).connected, 'Synthetic account did not connect');
    assert.ok(app.getPath('userData').startsWith(profile));
    const initial = await state();
    assert.deepEqual(initial.preferences, preferences);
    if (missingHelper) {
      phase = 'missing bundled helper';
      assert.equal(initial.helper?.status, 'error');
      assert.match(initial.helper?.error || '', /Reinstall Impo/);
      assert.deepEqual(initial.permissions, { screen: 'not determined', accessibility: 'not determined' });
      assert.equal(initial.deviceId, undefined);
      for (const kind of ['screen', 'accessibility', 'microphone']) {
        await assert.rejects(js(`window.impoDesktop.permission(${JSON.stringify(kind)})`), /Reinstall Impo/);
      }
      await assert.rejects(js('window.impoDesktop.refreshPermissions()'), /Reinstall Impo/);
      await assert.rejects(js('window.impoDesktop.revealComputerUse()'), /Reinstall Impo/);
      await assert.rejects(js('window.impoDesktop.configure({paused:false})'), /Reinstall Impo/);
      assert.equal(parentPermissionRequests, 0); assert.equal(starts, 0); assert.equal(requests.length, 0);
      assert.equal(missingHelperStatusReads, 0);
      assert.deepEqual(registrations.at(-1), []);
      assert.deepEqual((await state()).preferences, preferences);
      await writeFile(join(output, 'missing-helper-receipt.json'), JSON.stringify({ checkedAt: new Date().toISOString(),
        actualMainAndPreload: true, isolatedProfile: true, missingHelper: true, reinstallErrors: true,
        parentPermissionRequests, missingHelperStatusReads, permissionsUnknown: true, deviceUnavailable: true,
        helperRequests: requests.length, nativeActions: 0 }, null, 2) + '\n');
      console.log('Actual main/preload missing helper rejects permission, retry and reveal without parent-app fallback');
      success = true;
      return;
    }
    assert.deepEqual(initial.permissions, { screen: 'not determined', accessibility: 'not determined' });
    assert.equal(initial.helper?.status, 'not-started');
    assert.equal(initial.deviceId, undefined);
    assert.equal(starts, 0); assert.equal(requests.length, 0);
    assert.deepEqual(registrations.at(-1), []);
    const info = await js<{ version: string; build?: number }>('window.impoDesktop.appInfo()');
    assert.equal(info.version, app.getVersion()); assert.equal(info.build, undefined);

    // The real preload/main boundary supplies only this installed helper. Native
    // OS dragging and Finder launches are intercepted before either can happen.
    phase = 'owned and foreign drag/reveal';
    let failDrag = false;
    window.webContents.startDrag = item => {
      if (failDrag) throw new Error('Synthetic native drag failure');
      assert.equal(item.file, helperPath); assert.ok(typeof item.icon !== 'string'); assert.equal(item.icon.isEmpty(), false);
      assert.deepEqual(item.icon.getSize(), { width: 64, height: 64 });
      dragged.push(item.file!);
    };
    await js('window.impoDesktop.revealComputerUse("/tmp/not-the-helper.app")');
    await js('window.impoDesktop.startComputerUseDrag("/tmp/not-the-helper.app")');
    await until(() => dragged.length === 1, 'Native drag IPC did not reach main');
    assert.deepEqual(revealed, [helperPath]);
    const untrusted = new BrowserWindow({ show: false, webPreferences: { preload: resolve(__dirname, '../src/preload.js'), contextIsolation: true, sandbox: true, nodeIntegration: false } });
    let untrustedDrags = 0;
    untrusted.webContents.startDrag = () => { untrustedDrags++; };
    try {
      await untrusted.loadURL('about:blank');
      await assert.rejects(untrusted.webContents.executeJavaScript('window.impoDesktop.revealComputerUse()'), /Untrusted desktop frame/);
      await untrusted.webContents.executeJavaScript('window.impoDesktop.startComputerUseDrag()');
      await delay(50); assert.equal(untrustedDrags, 0); assert.equal(dragged.length, 1); assert.equal(revealed.length, 1);
    } finally { untrusted.destroy(); }
    phase = 'drag failure event'; failDrag = true;
    await js('window.__dragError=new Promise(resolve=>{window.__offDrag=window.impoDesktop.onComputerUseDragError(resolve)});void 0');
    await js('window.impoDesktop.startComputerUseDrag()');
    assert.match(await js<string>('window.__dragError'), /Choose Show in Finder/);
    phase = 'drag listener cleanup';
    await js('window.__offDrag()'); failDrag = false;

    // A permission refresh while paused must not enable anything or resume execution.
    phase = 'permission recovery';
    const pausedRefresh = await js<DesktopState>('window.impoDesktop.refreshPermissions()');
    assert.deepEqual(pausedRefresh.preferences, preferences);
    assert.equal(pausedRefresh.permissions.screen, 'authorized');
    assert.equal(pausedRefresh.deviceId, undefined);
    assert.equal(requests.length, 0);
    // Simulate a helper lost between app sessions; resuming an existing screen preference
    // must start it before permissions and registered capabilities can be trusted.
    running = false; cached = null;
    const beforeResumeStarts = starts;
    const resumed = await js<DesktopState>('window.impoDesktop.configure({paused:false})');
    assert.equal(starts, beforeResumeStarts + 1);
    assert.equal(resumed.preferences.paused, false);
    assert.equal(resumed.permissions.screen, 'authorized');
    await until(() => registrations.at(-1)?.includes('impo_desktop_screen') === true, 'Screen tool was not registered after starting the helper');
    assert.deepEqual(registrations.at(-1), ['impo_desktop_screen']);
    assert.equal(confirmations, 0, 'Resuming a previously enabled preference does not add new capabilities');
    await js('window.impoDesktop.configure({input:true})');
    assert.equal(confirmations, 1);
    await until(() => registrations.at(-1)?.includes('impo_desktop_input') === true, 'Approved input tool did not register');

    // Concurrent actual preload calls share one recovery. Tools are withdrawn during it.
    restartGate = new Promise<void>(resolve => { releaseRestart = resolve; });
    const restartCount = restarts;
    await js('window.__recoveries=Promise.all(Array.from({length:5},()=>window.impoDesktop.refreshPermissions())); void 0');
    await until(() => restarts === restartCount + 1, 'Recovery did not start');
    assert.equal((await state()).helper?.status, 'starting');
    assert.equal((await state()).deviceId, undefined);
    await until(() => registrations.at(-1)?.length === 0, 'Recovery did not withdraw registered tools');
    const blockedRewind = await js<string>('window.impoDesktop.rewindStart({hours:1}).then(()=>"unexpected",error=>error.message)');
    assert.match(blockedRewind, /permission check to finish/);
    releaseRestart!(); restartGate = undefined;
    const results = await js<DesktopState[]>('window.__recoveries');
    assert.equal(restarts, restartCount + 1);
    assert.ok(results.every(value => value.preferences.input && value.preferences.screen && !value.preferences.paused));
    await until(() => registrations.at(-1)?.includes('impo_desktop_input') === true, 'Recovery did not restore previously approved capabilities');

    // Screen sharing is a prerequisite, not a latent way to reactivate control.
    const screenOff = await js<DesktopState>('window.impoDesktop.configure({screen:false})');
    assert.equal(screenOff.preferences.input, false);
    await until(() => registrations.at(-1)?.length === 0, 'Disabling screen sharing left a tool available');
    const screenOn = await js<DesktopState>('window.impoDesktop.configure({screen:true})');
    assert.equal(screenOn.preferences.input, false, 'Enabling screen sharing cannot re-enable keyboard/mouse');
    await until(() => JSON.stringify(registrations.at(-1)) === '["impo_desktop_screen"]', 'Screen sharing restoration enabled another capability');
    await js('window.impoDesktop.configure({input:true})');
    await until(() => registrations.at(-1)?.includes('impo_desktop_input') === true, 'Explicitly reapproved input did not register');

    // Removing a grant removes only the resulting capability; refresh never edits choices.
    grants.accessibility = false;
    const denied = await js<DesktopState>('window.impoDesktop.refreshPermissions()');
    assert.equal(denied.permissions.accessibility, 'denied');
    assert.equal(denied.preferences.input, true);
    await until(() => JSON.stringify(registrations.at(-1)) === '["impo_desktop_screen"]', 'Denied accessibility did not withdraw keyboard/mouse');
    await js('window.impoDesktop.configure({input:false})');
    grants.accessibility = true;
    const restored = await js<DesktopState>('window.impoDesktop.refreshPermissions()');
    assert.equal(restored.preferences.input, false, 'A newly observed grant cannot enable an unselected capability');
    await until(() => registrations.at(-1)?.length === 1, 'Unexpected capability set after refresh');
    assert.deepEqual(registrations.at(-1), ['impo_desktop_screen']);

    await js('window.impoDesktop.permission("screen")');
    await js('window.impoDesktop.permission("accessibility")');
    assert.deepEqual(requests, [{ what: 'screen', pane: true }, { what: 'accessibility', pane: true }]);
    assert.ok(readyOptions.slice(-2).every(value => value?.retry === true));

    // Dispatch through the actual installed window handlers without opening OS
    // settings. A return before its native request completes must not kill it.
    phase = 'foreground settings return';
    const savedPreferences = (await state()).preferences;
    requestGate = new Promise<void>(resolve => { releaseRequest = resolve; });
    const beforeReturn = restarts, requestCount = requests.length;
    await js('window.__permission=window.impoDesktop.permission("screen");void 0');
    await until(() => requests.length === requestCount + 1, 'Permission request did not reach the helper');
    window.emit('blur'); window.emit('focus');
    await delay(50); assert.equal(restarts, beforeReturn, 'Foreground check must wait for the outstanding permission request');
    releaseRequest!(); requestGate = undefined;
    await js('window.__permission');
    await until(() => restarts === beforeReturn + 1, 'Returning from screen settings did not refresh the helper process');
    assert.deepEqual((await state()).preferences, savedPreferences);
    window.emit('blur'); window.emit('focus'); await delay(50);
    assert.equal(restarts, beforeReturn + 1, 'Unrelated future focus events cannot repeat the restart');
    await js('window.impoDesktop.permission("accessibility")');
    const beforeAccessibilityRead = statusReads;
    window.emit('blur'); window.emit('focus');
    await until(() => statusReads > beforeAccessibilityRead, 'Accessibility settings return did not refresh helper status');
    assert.equal(restarts, beforeReturn + 1, 'Accessibility refresh must not restart the helper');

    const beforeRecordingCheck = restarts;
    recording = true;
    await js('window.impoDesktop.permission("screen")');
    const beforeRecordingRead = statusReads;
    window.emit('blur'); window.emit('focus');
    await until(() => statusReads > beforeRecordingRead, 'Returning during Rewind must still read the live helper');
    assert.equal(restarts, beforeRecordingCheck, 'Automatic return must not interrupt Rewind');
    const recordingError = await js<string>('window.impoDesktop.refreshPermissions().then(()=>"unexpected",error=>error.message)');
    assert.match(recordingError, /Finish the current Rewind/);
    assert.equal(restarts, beforeRecordingCheck);
    recording = false;
    await js('window.impoDesktop.stop()');
    assert.equal((await state()).preferences.paused, true);
    await writeFile(join(output, 'receipt.json'), JSON.stringify({ checkedAt: new Date().toISOString(), actualMainAndPreload: true,
      isolatedProfile: true, syntheticHelperOnly: true, initialUnknown: true, resumeStartsHelper: true, serializedRecovery: true,
      capabilityWithdrawalAndRestoration: true, explicitPermissionsRoutedToHelper: true, rewindGuards: true, appInfo: info,
      screenDisableClearsInput: true, screenEnableDoesNotRestoreInput: true,
      foregroundSettingsReturn: true, pendingRequestWait: true, oneCheckPerVisit: true, unchangedPreferences: true,
      fixedHelperDragAndReveal: true, untrustedDragAndRevealDenied: true, dragFailureDelivered: true, realOSDragOrSettings: false,
      starts, restarts, confirmations, nativeActions: 0, registrations }, null, 2) + '\n');
    console.log('Actual main/preload Computer Use lifecycle, foreground checks, safe drag/reveal IPC and Rewind guards passed');
    success = true;
  } catch (error) {
    console.error(`Computer Use smoke failed during ${phase}:`, error);
  } finally {
    releaseRestart?.();
    releaseRequest?.();
    clearTimeout(timeout);
    // Destroy only this isolated window; no helper was ever launched by this process.
    window?.destroy();
    globalThis.fetch = originalFetch; dialog.showMessageBox = showMessageBox; shell.showItemInFolder = showItemInFolder;
    Object.assign(macPermissions, permissionMethods);
    DesktopRewind.prototype.state = rewindState;
    for (const [name, original] of originals) (MacHelper.prototype as unknown as Record<string, unknown>)[name] = original;
    await rm(profile, { recursive: true, force: true });
    app.exit(success ? 0 : 1);
  }
}
void main().catch(error => { console.error(error); app.exit(1); });
