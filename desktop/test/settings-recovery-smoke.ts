/** Isolated Electron checks for Settings navigation and native connection recovery. No OS permissions. */
import { app, BrowserWindow, Menu } from 'electron';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync } from 'node:fs';
import { mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { storageKey } from '../src/storage';
import { once } from 'node:events';

process.env.IMPO_DESKTOP_DEV_URL ||= 'http://127.0.0.1:5189/app/settings#computer';
process.env.IMPO_DESKTOP_API_ORIGIN ||= 'http://127.0.0.1:3047';
const timeout = setTimeout(() => { console.error('Settings recovery smoke timed out'); app.exit(1); }, 75_000);
app.on('window-all-closed', () => {});

async function main() {
  const profile = mkdtempSync(join(tmpdir(), 'impo-settings-recovery-'));
  app.setPath('appData', profile);
  app.setPath('userData', profile);
  const preferencesFile = join(profile, 'Impo Development', 'accounts', storageKey('alice'), 'preferences.json');
  const preferences = { paused: true, files: false, shell: false, screen: false, input: false, open: false, roots: [join(profile, 'chosen-folder')] };
  mkdirSync(join(profile, 'Impo Development', 'accounts', storageKey('alice')), { recursive: true });
  writeFileSync(preferencesFile, JSON.stringify(preferences));
  const fetchOriginal = globalThis.fetch;
  let nativeProfiles = 0;
  let releaseOldConnect: (() => void) | undefined;
  const oldConnect = new Promise<void>(resolve => { releaseOldConnect = resolve; });
  globalThis.fetch = async (input, init) => {
    if (String(input) === `${process.env.IMPO_DESKTOP_API_ORIGIN}/api/v1/profile`) {
      nativeProfiles++;
      if (nativeProfiles === 1) throw new Error('Synthetic initial computer connection failure');
      if (nativeProfiles === 2) {
        await oldConnect;
        throw new Error('Stale previous-account connection failure');
      }
    }
    return fetchOriginal(input, init);
  };
  require('../src/main');
  const output = resolve(__dirname, '../../../../.local/desktop-settings-recovery');
  await mkdir(output, { recursive: true });
  let window: BrowserWindow | undefined;
  let success = false;
  try {
    await app.whenReady();
    for (let i = 0; i < 200; i++) {
      window = BrowserWindow.getAllWindows()[0];
      if (window && !window.webContents.isLoading()) break;
      await delay(50);
    }
    assert.ok(window);
    const js = <T = unknown>(script: string): Promise<T> => window!.webContents.executeJavaScript(script);
    const wait = async (condition: string) => {
      for (let i = 0; i < 160; i++) { if (await js(condition)) return; await delay(50); }
      throw new Error(`UI did not reach: ${condition}`);
    };
    // Settings rows carry a detail line; match them by their title. `scope` keeps
    // Settings rows apart from sidebar links with the same name.
    const click = async (label: string, scope = 'document') => {
      const find = `Array.from((Array.from(document.querySelectorAll('dialog[open]')).at(-1) || ${scope}).querySelectorAll('button,a')).find(x => x.checkVisibility() && (x.getAttribute('aria-label') || x.querySelector('.row-title')?.textContent.trim() || x.innerText.trim()) === ${JSON.stringify(label)})`;
      await wait(`!!(${find})`);
      const point = await js<{ x: number; y: number }>(`(() => {
        const element = ${find};
        element.scrollIntoView({ block: 'nearest' });
        window.__settingsSmokeClick = new Promise(resolve => element.addEventListener('click', () => requestAnimationFrame(resolve), { once: true }));
        const rect = element.getBoundingClientRect();
        return { x: Math.round(rect.x + rect.width / 2), y: Math.round(rect.y + rect.height / 2) };
      })()`);
      window!.webContents.sendInputEvent({ type: 'mouseDown', ...point, button: 'left', clickCount: 1 });
      window!.webContents.sendInputEvent({ type: 'mouseUp', ...point, button: 'left', clickCount: 1 });
      await js('window.__settingsSmokeClick');
    };
    const page = 'document.querySelector(".settings-page")';
    const settingsIndex = '!!document.querySelector("#settings-title")?.checkVisibility()';
    const openSettings = async () => {
      await wait('Array.from(document.querySelectorAll(\'nav[aria-label="Main navigation"] .sidebar-bottom button\')).some(item=>/(^| · )Settings$/.test(item.getAttribute("aria-label")||item.innerText.trim()))');
      await js('new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))');
      const item = Menu.getApplicationMenu()?.items[0]?.submenu?.items.find(value => value.label === 'Settings…');
      assert.ok(item);
      assert.equal(item.accelerator, 'CommandOrControl+,');
      for (let i = 0; i < 3; i++) item.click();
      await wait(settingsIndex);
    };
    // Settings is a page: Back leaves a panel for the index, then the index for the previous page.
    const closeSettings = async () => {
      while (await js('location.pathname === "/app/settings"')) await nativeNavigation(() => click('Back'));
    };
    const primary = ['Main Chat', 'Today', 'Gadgets', 'Rewind', 'Conversations', 'Triggers', 'About you', 'Connections'];
    const assertSidebar = async () => {
      const navigation = await js<{ primary: string[]; footer: string[]; labels: string[] }>(`(() => {
        const navigation=document.querySelector('nav[aria-label="Main navigation"]');
        const labels=selector=>Array.from(navigation.querySelectorAll(selector)).filter(item=>item.checkVisibility()).map(item=>item.getAttribute('aria-label')||item.innerText.trim());
        return {primary:labels('.nav-links a,.nav-links button'),footer:labels('.sidebar-bottom a,.sidebar-bottom button'),labels:labels('a,button')};
      })()`);
      assert.deepEqual(navigation.primary, primary);
      assert.equal(navigation.footer.length, 2);
      assert.equal(navigation.footer[0], 'Start Rewind');
      assert.match(navigation.footer[1]!, /(^| · )Settings$/);
      for (const removed of ['Browser', 'Admin', 'Impo on your phone', 'Restart to update', 'Account settings']) {
        assert.ok(!navigation.labels.includes(removed), `${removed} must not remain in the primary sidebar`);
      }
    };
    const nativeNavigation = async (action: () => void | Promise<unknown>) => {
      const navigated = once(window!.webContents, 'did-navigate-in-page', { signal: AbortSignal.timeout(5000) });
      await action();
      await navigated;
    };
    await wait('document.body.innerText.includes("Synthetic initial computer connection failure")');
    assert.equal(await js('document.body.innerText.includes("This computer could not connect.")'), true);
    assert.equal(Menu.getApplicationMenu()?.getMenuItemById('history-back')?.enabled, false);
    assert.equal(Menu.getApplicationMenu()?.getMenuItemById('history-forward')?.enabled, false);
    assert.equal(await js('!!document.querySelector(\'button[aria-label="Resume computer access"]\')'), false, 'A failed first read must not invent saved preferences');
    await writeFile(join(output, 'initial-connection-error.png'), (await window.webContents.capturePage()).toPNG());
    await click('Retry connection');
    for (let i = 0; i < 50 && nativeProfiles < 2; i++) await delay(20);
    assert.equal(nativeProfiles, 2);
    await js('for (let i=0;i<5;i++) document.querySelector(\'button[aria-label="Retry connection"]\').click()');
    await delay(1200);
    assert.equal(nativeProfiles, 2, 'Repeated Retry clicks and polling share one in-flight connection');
    assert.equal(await js('document.querySelector(\'button[aria-label="Retry connection"]\').disabled'), true);
    // Switch away and back while the first account's handshake is unresolved.
    // The returning Alice session must wait for its old handshake + cleanup, then connect afresh.
    // A panel opened directly replaces itself with the index.
    await click('Back');
    await wait(`${settingsIndex}&&location.hash===""`);
    // The account row is the first row of the index; its title is the account's name.
    await js('document.querySelector(".settings-index .row").click()');
    await wait('location.hash === "#account"');
    for (const email of ['bob@example.test', 'alice@example.test']) {
      await click('Manage sign-in and security');
      await wait(`document.querySelector('.settings-email')?.textContent === ${JSON.stringify(email)}`);
    }
    await click('Back');
    await wait(settingsIndex);
    await click('This computer', page);
    assert.equal(nativeProfiles, 2, 'A new account cannot race the old native connect/disconnect');
    releaseOldConnect!();
    await wait('document.body.innerText.includes("Computer access is paused.")');
    assert.equal(nativeProfiles, 3, 'Only the final account reconnects');
    assert.equal(await js('document.body.innerText.includes("Stale previous-account connection failure")'), false);
    assert.deepEqual((await js<{ preferences: typeof preferences }>('window.impoDesktop.state()')).preferences, preferences);
    assert.deepEqual(JSON.parse(await readFile(preferencesFile, 'utf8')), preferences, 'Recovery preserves real saved preferences');
    await closeSettings();
    await click('Main Chat');
    await wait('!!document.querySelector("textarea")');
    await assertSidebar();
    await writeFile(join(output, 'sidebar-main-chat.png'), (await window.webContents.capturePage()).toPNG());
    await js(`(() => {
      const input=document.querySelector('textarea');
      input.focus();
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set.call(input,'Keep this unsent desktop draft');
      input.dispatchEvent(new Event('input',{bubbles:true}));
      window.__settingsRecoveryMarker='same-renderer';
    })()`);
    await openSettings();
    await closeSettings();
    await wait('!!document.querySelector("textarea")');
    assert.equal(await js('document.querySelector("textarea").value'), 'Keep this unsent desktop draft');
    assert.equal(await js('window.__settingsRecoveryMarker'), 'same-renderer');
    await click('Today');
    await wait('document.querySelector("h1")?.textContent === "Today"');
    const before = await js<number>('history.length');
    await openSettings();
    await click('Today', page);
    const openedLength = await js<number>('history.length');
    assert.equal(openedLength, before + 2, 'Settings and its Today panel are one history entry each');
    for (let i = 0; i < 3; i++) window.webContents.send('impo:open-settings');
    await delay(150);
    assert.equal(await js('history.length'), openedLength, 'Repeated native Settings requests must not add history entries');
    assert.equal(await js('location.hash'), '#feed', 'Repeated native requests keep the selected settings category');
    await closeSettings();
    assert.equal(await js('location.pathname'), '/app/feed');
    assert.equal(await js('window.__settingsRecoveryMarker'), 'same-renderer', 'Settings must not reload the renderer');
    const back = Menu.getApplicationMenu()!.getMenuItemById('history-back')!;
    const forward = Menu.getApplicationMenu()!.getMenuItemById('history-forward')!;
    console.log('Native history after closing Settings:', {
      back: back.enabled, forward: forward.enabled,
      canGoBack: window.webContents.navigationHistory.canGoBack(),
      canGoForward: window.webContents.navigationHistory.canGoForward(),
      index: window.webContents.navigationHistory.getActiveIndex(),
      entries: window.webContents.navigationHistory.getAllEntries().map(entry => entry.url),
    });
    assert.equal(back.enabled, window.webContents.navigationHistory.canGoBack());
    assert.equal(back.enabled, true);
    await nativeNavigation(() => back.click());
    await wait('location.pathname === "/app/" || location.pathname === "/app"');
    assert.equal(await js('document.querySelector("textarea").value'), 'Keep this unsent desktop draft');
    assert.equal(forward.enabled, window.webContents.navigationHistory.canGoForward());
    assert.equal(forward.enabled, true);
    await nativeNavigation(() => forward.click());
    await wait('location.pathname === "/app/feed"');
    assert.equal(await js('window.__settingsRecoveryMarker'), 'same-renderer');
    const originalPopup = Menu.prototype.popup;
    const contextMenus: { role: string | undefined; enabled: boolean }[][] = [];
    Menu.prototype.popup = function () { contextMenus.push(this.items.map(item => ({ role: item.role, enabled: item.enabled }))); };
    try {
      window.webContents.emit('context-menu', {}, { isEditable: true, editFlags: { canUndo: false, canRedo: false, canCut: false, canCopy: false, canPaste: true, canSelectAll: true }, linkURL: '', mediaType: 'none', selectionText: '' });
      assert.equal(contextMenus.length, 1);
      assert.ok(contextMenus[0]!.some(item => item.role === 'paste' && item.enabled));
      assert.ok(contextMenus[0]!.some(item => item.role === 'copy' && !item.enabled));
    } finally { Menu.prototype.popup = originalPopup; }
    // Existing destinations move into Settings without creating replacement routes.
    const destinations = [{ label: 'Connections', path: '/app/connections', heading: 'Make a little more possible.' },
      { label: 'Triggers', path: '/app/triggers', heading: 'Triggers' }];
    for (const destination of destinations) {
      await openSettings();
      await nativeNavigation(() => click(destination.label, page));
      await wait(`location.pathname===${JSON.stringify(destination.path)}`);
      await wait(`Array.from(document.querySelectorAll('h1,h2')).some(heading=>heading.checkVisibility()&&heading.textContent.trim()===${JSON.stringify(destination.heading)})`);
      assert.equal(await js('window.__settingsRecoveryMarker'), 'same-renderer');
      await assertSidebar();
    }
    await openSettings();
    const headers = { Authorization: 'Bearer instant-dev-alice' };
    const [browserResponse, adminResponse] = await Promise.all([
      fetchOriginal(`${process.env.IMPO_DESKTOP_API_ORIGIN}/api/v1/browser`, { headers }),
      fetchOriginal(`${process.env.IMPO_DESKTOP_API_ORIGIN}/api/v1/admin`, { headers }),
    ]);
    assert.equal(browserResponse.status, 200);
    const browser = await browserResponse.json() as { enabled?: boolean };
    const admin = adminResponse.ok ? await adminResponse.json() as { admin?: boolean } : { admin: false };
    const toolVisible = (label: string) => `Array.from(document.querySelectorAll('.settings-page button,.settings-page a')).some(item=>item.checkVisibility()&&(item.getAttribute('aria-label')||item.querySelector('.row-title')?.textContent.trim()||item.innerText.trim())===${JSON.stringify(label)})`;
    if (browser.enabled) await wait(toolVisible('Browser'));
    if (admin.admin) await wait(toolVisible('Admin'));
    assert.equal(await js(toolVisible('Browser')), browser.enabled === true, 'Browser entry must follow the server capability');
    assert.equal(await js(toolVisible('Admin')), admin.admin === true, 'Admin entry must follow server authorization');
    await writeFile(join(output, 'sidebar-receipt.json'), JSON.stringify({ checkedAt: new Date().toISOString(),
      primary, footer: ['Start Rewind', 'Settings'], destinations,
      browserEnabled: browser.enabled === true, adminAuthorized: admin.admin === true, adminStatus: adminResponse.status,
      originalRendererPreserved: true }, null, 2) + '\n');
    await writeFile(join(output, 'settings-return-context.png'), (await window.webContents.capturePage()).toPNG());
    console.log('Settings page navigation, sidebar, settings tools/gates, native history/context menu, initial failure, single-flight retry and same-account recovery passed');
    success = true;
  } catch (error) {
    console.error(error);
    if (window && !window.isDestroyed()) {
      await writeFile(join(output, 'failure.png'), (await window.webContents.capturePage()).toPNG());
      await writeFile(join(output, 'failure.txt'), await window.webContents.executeJavaScript('document.body.innerText'));
    }
    throw error;
  } finally {
    globalThis.fetch = fetchOriginal;
    releaseOldConnect?.();
    clearTimeout(timeout);
    window?.destroy();
    await rm(profile, { recursive: true, force: true });
    app.exit(success ? 0 : 1);
  }
}
void main().catch(error => { console.error(error); app.exit(1); });
