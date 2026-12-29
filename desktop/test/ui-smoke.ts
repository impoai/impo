/** Synthetic local Electron smoke test. Never injects system keyboard or mouse events. */
import { app, BrowserWindow, shell, safeStorage } from 'electron';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile, readFile } from 'node:fs/promises';
import { authStorage } from '../src/auth-storage';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { checkComposer } from './composer-checks';

process.env.IMPO_DESKTOP_DEV_URL ||= 'http://127.0.0.1:5186/app/settings';
process.env.IMPO_DESKTOP_API_ORIGIN ||= 'http://127.0.0.1:3041';
const timeout = setTimeout(() => { console.error('Desktop UI smoke timed out'); app.exit(1); }, 75000);
async function main() {
  const directory = await mkdtemp(join(tmpdir(), 'impo-desktop-ui-'));
  require('../src/main');
  app.setPath('userData', directory);
  let window: BrowserWindow | undefined;
  let succeeded = false;
  try {
    await app.whenReady();
    for (let i = 0; i < 200; i++) {
      window = BrowserWindow.getAllWindows()[0];
      if (window && !window.webContents.isLoading()) {
        const ready = await window.webContents.executeJavaScript('document.body.innerText.includes("This computer") && !!window.impoDesktop');
        if (ready) break;
      }
      await delay(100);
    }
    assert.ok(window);
    window.webContents.on('console-message', (details) => {
      if (details.level === 'error') console.error('Renderer:', details.message);
    });
    assert.match(await window.webContents.executeJavaScript('document.body.innerText'), /This computer/);
    assert.equal(await window.webContents.executeJavaScript('typeof require'), 'undefined');
    // Settings is a page with an index and one visible panel; rows match by title.
    const clickSettingsButton = async (label: string) => {
      await window!.webContents.executeJavaScript(`(() => {
        const button = Array.from(document.querySelectorAll('.top-bar button,.settings-page button,.settings-page a')).find(b =>
          b.checkVisibility() && (b.getAttribute('aria-label') || b.querySelector('.row-title')?.textContent.trim() || b.textContent.trim()) === ${JSON.stringify(label)});
        if (!button) throw new Error('Visible settings control missing');
        button.click();
      })()`);
      await delay(100);
    };
    const closeSettings = async () => {
      for (let i = 0; i < 4 && await window!.webContents.executeJavaScript('location.pathname === "/app/settings"'); i++) await clickSettingsButton('Back');
      assert.equal(await window!.webContents.executeJavaScript('location.pathname === "/app/settings"'), false);
    };
    await clickSettingsButton('Appearance');
    await clickSettingsButton('Dark');
    assert.equal(await window.webContents.executeJavaScript('document.documentElement.style.colorScheme'), 'dark');
    await clickSettingsButton('Light');
    assert.equal(await window.webContents.executeJavaScript('document.documentElement.style.colorScheme'), 'light');
    await clickSettingsButton('System');
    await clickSettingsButton('Back');
    await clickSettingsButton('This computer');
    assert.equal(await window.webContents.executeJavaScript('document.querySelector(\'[aria-labelledby="settings-computer-title"]\').checkVisibility()'), true);
    // Exercise native OAuth transport without opening a browser or signing in.
    const opened: string[] = [];
    const originalOpen = shell.openExternal;
    shell.openExternal = async url => { opened.push(url); };
    await window.webContents.executeJavaScript("window.__testOAuth = null; window.__clerk_internal_electron.oauthTransport.open('https://example.test/sign-in').then(value => window.__testOAuth = value); true;");
    for (let i = 0; i < 50 && !opened.length; i++) await delay(20);
    assert.deepEqual(opened, ['https://example.test/sign-in']);
    app.emit('open-url', { preventDefault() {} }, 'impo-desktop://wrong/');
    await delay(50);
    assert.equal(await window.webContents.executeJavaScript('window.__testOAuth'), null);
    app.emit('open-url', { preventDefault() {} }, 'impo-desktop://app/?probe=synthetic');
    await delay(50);
    assert.deepEqual(await window.webContents.executeJavaScript('window.__testOAuth'), { callbackUrl: 'impo-desktop://app/?probe=synthetic' });
    shell.openExternal = originalOpen;
    const storage = authStorage(), key = '__clerk_client_jwt', probe = 'synthetic-desktop-auth-token';
    await storage.setItem(key, probe);
    assert.equal(await storage.getItem(key), probe);
    if (safeStorage.isEncryptionAvailable() && (process.platform !== 'linux' || safeStorage.getSelectedStorageBackend() !== 'basic_text')) {
      assert.ok(!(await readFile(join(directory, 'clerk-client.json'), 'utf8')).includes(probe));
      assert.equal(await authStorage().getItem(key), probe);
    }
    await storage.removeItem(key);
    assert.equal(await storage.getItem(key), null);
    await writeFile(join(directory, 'clerk-client.json'), '{broken');
    assert.equal(await authStorage().getItem(key), null);
    for (let i = 0; i < 100; i++) {
      if ((await window.webContents.executeJavaScript('window.impoDesktop.state()')).connected) break;
      await delay(100);
    }
    const initial = await window.webContents.executeJavaScript('window.impoDesktop.state()');
    assert.equal(initial.connected, true); assert.equal(initial.preferences.paused, true);
    await window.webContents.executeJavaScript('window.impoDesktop.configure({paused: false})');
    await window.webContents.executeJavaScript('window.impoDesktop.stop()');
    assert.equal((await window.webContents.executeJavaScript('window.impoDesktop.state()')).preferences.paused, true);
    // Unpackaged builds never contact the update feed, and no update control appears.
    assert.deepEqual(await window.webContents.executeJavaScript('window.impoDesktop.update()'), { status: 'unavailable' });
    await assert.rejects(window.webContents.executeJavaScript('window.impoDesktop.installUpdate()'));
    assert.equal(await window.webContents.executeJavaScript('document.body.innerText.includes("Restart to update")'), false);
    const directoryOut = resolve(__dirname, '../../../../.local/desktop'); await mkdir(directoryOut, { recursive: true });
    await delay(1500);
    await writeFile(join(directoryOut, 'desktop-settings.png'), (await window.webContents.capturePage()).toPNG());
    // Exercise the shared Web/Desktop Notes reader with real layout and IntersectionObserver.
    const fixture = process.env.IMPO_DESKTOP_API_ORIGIN!;
    const notesFixture = async (mode?: string) => {
      const response = await fetch(`${fixture}/fixture/echo-notes${mode ? `?mode=${mode}` : ''}`, { method: mode ? 'POST' : 'GET' });
      assert.equal(response.status, 200);
      return await response.json() as { requests: { cursor: string | null; failed: boolean }[] };
    };
    const waitForPage = async (condition: string) => {
      for (let i = 0; i < 100; i++) {
        if (await window!.webContents.executeJavaScript(condition)) return;
        await delay(100);
      }
      await writeFile(join(directoryOut, 'ui-failure.png'), (await window!.webContents.capturePage()).toPNG());
      await writeFile(join(directoryOut, 'ui-failure.json'), JSON.stringify(await window!.webContents.executeJavaScript(`(() => {
        const sentinel = document.querySelector('[data-testid="echo.notes-next"]');
        const ancestors = [];
        for (let node = sentinel; node; node = node.parentElement) ancestors.push({tag: node.tagName, class: node.className, rect: node.getBoundingClientRect().toJSON(), overflow: getComputedStyle(node).overflowY, scrollTop: node.scrollTop});
        return {path: location.href, text: document.body.innerText, ancestors};
      })()`), null, 2));
      throw new Error(`UI did not reach: ${condition}`);
    };
    await notesFixture('paged-error');
    await closeSettings();
    await window.webContents.executeJavaScript('document.querySelector(\'a[href="/app/feed"]\').click()', true);
    await waitForPage('!!document.querySelector(\'a[href="/app/settings#feed"]\')');
    await window.webContents.executeJavaScript('document.querySelector(\'a[href="/app/settings#feed"]\').click()', true);
    await waitForPage('location.pathname === "/app/settings" && location.hash === "#feed" && !!document.querySelector(\'[aria-labelledby="settings-feed-title"]\')?.checkVisibility()');
    window.webContents.navigationHistory.goBack();
    await waitForPage('location.pathname === "/app/feed"');
    await window.webContents.executeJavaScript('document.querySelector(\'a[href="/app/rewind"]\').click()');
    await waitForPage('!!document.querySelector(\'[data-testid="echo.notes-next"]\')');
    await window.webContents.executeJavaScript('document.querySelector(\'[data-testid="echo.notes-next"]\').scrollIntoView({block:"end"})');
    await waitForPage('!!document.querySelector(\'[role="alert"]\')');
    assert.equal(await window.webContents.executeJavaScript('document.querySelectorAll(".rewind-library .row").length'), 6);
    assert.equal(await window.webContents.executeJavaScript('document.body.innerText.includes("Load earlier notes")'), false);
    const failedRequests = (await notesFixture()).requests.length;
    await delay(700);
    assert.equal((await notesFixture()).requests.length, failedRequests, 'A failed page must not loop');
    await writeFile(join(directoryOut, 'notes-page-error.png'), (await window.webContents.capturePage()).toPNG());
    await window.webContents.executeJavaScript('Array.from(document.querySelectorAll("button")).find(b => b.textContent.includes("Try again")).click()');
    await waitForPage('document.querySelectorAll(".rewind-library .row").length === 12');
    const anchorTop = await window.webContents.executeJavaScript('document.querySelectorAll(".rewind-library .row")[9].scrollIntoView({block:"end"}); document.querySelectorAll(".rewind-library .row")[9].getBoundingClientRect().top');
    await waitForPage('document.querySelectorAll(".rewind-library .row").length === 15');
    const newTop = await window.webContents.executeJavaScript('document.querySelectorAll(".rewind-library .row")[9].getBoundingClientRect().top');
    assert.ok(Math.abs(anchorTop - newTop) < 2, 'Appending notes must preserve the visible row');
    assert.equal(await window.webContents.executeJavaScript('!!document.querySelector(\'[data-testid="echo.notes-next"]\')'), false);
    const requests = (await notesFixture()).requests;
    const cursors = requests.filter(r => !r.failed && r.cursor).map(r => r.cursor);
    assert.equal(cursors.length, 2); assert.equal(new Set(cursors).size, 2);
    await delay(700); assert.equal((await notesFixture()).requests.length, requests.length, 'The final page must stop loading');
    await window.webContents.executeJavaScript('document.querySelectorAll(".rewind-library .row")[14].scrollIntoView({block:"end"})');
    await writeFile(join(directoryOut, 'notes-final-page.png'), (await window.webContents.capturePage()).toPNG());
    const originalSize = window.getSize();
    const originalMinimum = window.getMinimumSize();
    await notesFixture('paged');
    window.setMinimumSize(320, 400);
    window.setContentSize(390, 844);
    await window.loadURL(new URL('/app/rewind', process.env.IMPO_DESKTOP_DEV_URL!).href);
    assert.equal(await window.webContents.executeJavaScript('innerWidth'), 390);
    await waitForPage('document.querySelectorAll(".rewind-library .row").length >= 4');
    for (const count of [10, 15]) {
      await window.webContents.executeJavaScript('document.querySelector(\'[data-testid="echo.notes-next"]\')?.scrollIntoView({block:"end"})');
      await waitForPage(`document.querySelectorAll(".rewind-library .row").length >= ${count}`);
    }
    assert.equal(await window.webContents.executeJavaScript('document.documentElement.scrollWidth > innerWidth'), false);
    assert.equal(await window.webContents.executeJavaScript('!!document.querySelector(\'[data-testid="echo.notes-next"]\')'), false);
    await window.webContents.executeJavaScript('document.querySelectorAll(".rewind-library .row")[14].scrollIntoView({block:"end"})');
    await writeFile(join(directoryOut, 'notes-mobile-final-page.png'), (await window.webContents.capturePage()).toPNG());
    window.setMinimumSize(originalMinimum[0]!, originalMinimum[1]!);
    window.setSize(originalSize[0]!, originalSize[1]!);
    await notesFixture('reset');
    assert.equal(await window.webContents.executeJavaScript('location.pathname'), '/app/rewind', 'Legacy Echo URLs resolve to Rewind');
    const clickTab = async (label: string) => {
      await window!.webContents.executeJavaScript(`(() => {
        const tabs = Array.from(document.querySelectorAll('[role="tab"]'));
        const tab = tabs.find(b => b.innerText.trim() === ${JSON.stringify(label)});
        if (!tab) throw new Error('Missing tab ' + ${JSON.stringify(label)} + ': ' + tabs.map(b => b.textContent).join(', '));
        tab.click();
      })()`);
      await delay(100);
    };
    // Rewind is one library: the Rewind mark and heading, then rows grouped by day.
    await waitForPage('!!document.querySelector(".page .rewind-mark") && document.querySelectorAll(".rewind-library .row").length > 0');
    // Rewind on this Mac: the recorder's control is the Desktop app's alone and fails closed.
    const rewindState = await window.webContents.executeJavaScript('window.impoDesktop.rewindState()');
    assert.equal(rewindState.status, 'idle');
    assert.equal(rewindState.available, process.platform === 'darwin', 'the dev helper bundle makes the recorder available on macOS');
    if (rewindState.available) {
      await waitForPage('document.body.innerText.includes("Rewind on this Mac")');
      assert.equal(await window.webContents.executeJavaScript('!!Array.from(document.querySelectorAll("button")).find(b => b.textContent.includes("Start Rewind on this Mac"))'), true);
      await writeFile(join(directoryOut, 'rewind-desktop.png'), (await window.webContents.capturePage()).toPNG());
      await assert.rejects(window.webContents.executeJavaScript('window.impoDesktop.rewindStart({hours: 4})'), /1, 2, 3 or 8/);
      // a start with the microphone undecided would wait on the system's dialog; only a decided helper is driven
      if (rewindState.permissions.microphone !== 'unknown') {
        // the fixture API has no sessions, and a helper without Screen Recording has no source: either way the start is refused and nothing records
        await assert.rejects(window.webContents.executeJavaScript('window.impoDesktop.rewindStart({hours: 1})'));
        assert.equal((await window.webContents.executeJavaScript('window.impoDesktop.rewindState()')).status, 'idle');
      }
    } else {
      assert.equal(await window.webContents.executeJavaScript('document.body.innerText.includes("Rewind on this Mac")'), false);
    }
    await window.webContents.executeJavaScript(`document.querySelector('a[href="/app/triggers"]').click()`);
    await waitForPage('document.body.innerText.includes("New trigger")');
    // A trigger opens as a page on the same route; Back returns to the list.
    await window.webContents.executeJavaScript(`Array.from(document.querySelectorAll('button')).find(b => b.innerText.trim() === "New trigger").click()`);
    await waitForPage('location.search === "?edit=new" && document.querySelector("h1")?.textContent === "New trigger" && document.body.innerText.includes("Trigger enabled")');
    await window.webContents.executeJavaScript(`document.querySelector('button[aria-label="Back"]').click()`);
    await waitForPage('location.pathname === "/app/triggers" && !location.search && document.body.innerText.includes("Make time for what matters")');
    await window.webContents.executeJavaScript(`document.querySelector('a[href="/app/tasks"]').click()`);
    await waitForPage('document.querySelector("h1")?.textContent === "Conversations" && !!document.querySelector(".task-row")');
    const checkConversations = async () => {
      const rows = await window!.webContents.executeJavaScript(`Array.from(document.querySelectorAll('.task-row')).map(row => {
        const title = row.querySelector('h3'), style = getComputedStyle(title);
        return { text: title.textContent, height: title.getBoundingClientRect().height, lineHeight: parseFloat(style.lineHeight), scrollHeight: title.scrollHeight, width: row.getBoundingClientRect().width };
      })`);
      assert.equal(rows.length, 2, 'Bound gadget conversations stay in Gadgets');
      assert.ok(rows.some((row: { text: string }) => row.text === 'Plan a quiet weekend'));
      const long = rows.find((row: { text: string }) => row.text.startsWith('Desk companion (gadget) — research notes.'));
      assert.ok(long, 'An ordinary conversation with a gadget-like title remains visible');
      assert.ok(long.height <= long.lineHeight * 2 + 1, 'Long titles display at most two lines');
      assert.ok(long.scrollHeight > long.height, 'The fixture actually exercises title clipping');
      assert.equal(await window!.webContents.executeJavaScript('document.documentElement.scrollWidth <= innerWidth'), true);
      assert.equal(await window!.webContents.executeJavaScript(`!!document.querySelector('.page a[href="/app/triggers"]')`), true, 'Conversations ends with the Triggers row');
    };
    await checkConversations();
    await writeFile(join(directoryOut, 'conversations-desktop.png'), (await window.webContents.capturePage()).toPNG());
    window.setMinimumSize(320, 600);
    window.setSize(390, 844);
    await delay(150);
    await checkConversations();
    await writeFile(join(directoryOut, 'conversations-mobile.png'), (await window.webContents.capturePage()).toPNG());
    window.setMinimumSize(originalMinimum[0]!, originalMinimum[1]!);
    window.setSize(originalSize[0]!, originalSize[1]!);
    await window.webContents.executeJavaScript('Array.from(document.querySelectorAll(".task-row")).find(row => row.textContent.includes("research notes.")).click()');
    await waitForPage('!!document.querySelector(".message-composer")');
    await waitForPage('document.body.innerText.includes("LongUnbrokenWord")');
    await checkComposer(window, waitForPage);
    await window.webContents.executeJavaScript(`document.querySelector('a[href="/app/gadgets"]').click()`);
    await waitForPage('document.querySelector("h1")?.textContent === "Gadgets" && document.body.innerText.includes("Desk companion")');
    await window.webContents.executeJavaScript('Array.from(document.querySelectorAll("li")).find(b => b.innerText.includes("Kitchen companion")).querySelector("button").click()');
    await waitForPage('document.body.innerText.includes("Kitchen companion remembers your last conversation.")');
    assert.match(await window.webContents.executeJavaScript('document.body.innerText'), /Offline.*You can keep talking/);
    const route = await window.webContents.executeJavaScript('location.pathname');
    await clickTab('Device');
    await waitForPage('document.body.innerText.includes("Capabilities")');
    await clickTab('Conversation');
    await waitForPage('document.body.innerText.includes("Kitchen companion remembers your last conversation.")');
    await writeFile(join(directoryOut, 'gadget-conversation.png'), (await window.webContents.capturePage()).toPNG());
    assert.equal(await window.webContents.executeJavaScript('location.pathname'), route);
    // Personal browser: card, Live View frame inside Electron, owned text input and agent handoff.
    const browserFixture = async (mode?: string) => {
      const response = await fetch(`${fixture}/fixture/browser${mode ? `?mode=${mode}` : ''}`, { method: mode ? 'POST' : 'GET' });
      assert.equal(response.status, 200);
      return await response.json() as { url: string; inputs: { type: string; text?: string }[]; status: string; controlMode: string };
    };
    const clickTestId = async (id: string) => {
      await window!.webContents.executeJavaScript(`(() => {
        const node = document.querySelector('[data-testid="${id}"]');
        if (!node) throw new Error('Missing ${id}');
        node.click();
      })()`);
      await delay(100);
    };
    await window.webContents.executeJavaScript('document.querySelector(\'a[href="/app/"]\').click()');
    await waitForPage('!!document.querySelector(\'[data-testid="browser-card"]\')');
    await window.webContents.executeJavaScript('document.querySelector(\'[data-testid="browser-card"]\').scrollIntoView({block:"center"})');
    await writeFile(join(directoryOut, 'browser-card.png'), (await window.webContents.capturePage()).toPNG());
    assert.equal(await window.webContents.executeJavaScript('(() => { const d = document.querySelector("dialog[open]"); return !d || d.scrollHeight <= d.clientHeight + 1; })()'), true);
    await clickTestId('browser-card-open');
    await waitForPage('!!document.querySelector(\'dialog[open] [data-testid="browser-viewer"]\') && document.body.innerText.includes("You\'re in control")');
    const viewerSource = await window.webContents.executeJavaScript('document.querySelector(\'[data-testid="browser-viewer"]\').src');
    assert.equal(new URL(viewerSource).pathname, '/fixture/browser-view');
    for (let i = 0; i < 50 && !window.webContents.mainFrame.frames.some(frame => frame.url === viewerSource); i++) await delay(100);
    assert.ok(window.webContents.mainFrame.frames.some(frame => frame.url === viewerSource), 'Electron renders the Live View frame');
    await clickTestId('browser-keyboard');
    await waitForPage('!!document.querySelector(\'[data-testid="browser-text"] input, input[data-testid="browser-text"]\')');
    await window.webContents.executeJavaScript(`(() => {
      const input = document.querySelector('[data-testid="browser-text"] input, input[data-testid="browser-text"]');
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(input, '你好 browser');
      input.dispatchEvent(new Event('input', { bubbles: true }));
    })()`);
    await window.webContents.executeJavaScript('Array.from(document.querySelectorAll("dialog[open] button")).find(b => b.getAttribute("aria-label") === "Send text").click()');
    for (let i = 0; i < 50 && !(await browserFixture()).inputs.length; i++) await delay(100);
    assert.deepEqual((await browserFixture()).inputs.at(-1), { type: 'text', text: '你好 browser' });
    assert.equal(await window.webContents.executeJavaScript('(() => { const b = document.querySelector(\'[data-testid="browser-keyboard"]\').getBoundingClientRect(); return b.bottom <= innerHeight && b.height > 0; })()'), true, 'Controls stay visible with text input open');
    await writeFile(join(directoryOut, 'browser-human.png'), (await window.webContents.capturePage()).toPNG());
    await browserFixture('agent');
    await waitForPage('!!document.querySelector(\'[data-testid="browser-take"]\') && !!document.querySelector(\'[data-testid="browser-stop"]\')');
    assert.equal(await window.webContents.executeJavaScript('getComputedStyle(document.querySelector(\'[data-testid="browser-viewer"]\')).pointerEvents'), 'none', 'Watching blocks direct input');
    await writeFile(join(directoryOut, 'browser-agent.png'), (await window.webContents.capturePage()).toPNG());
    await clickTestId('browser-take');
    await waitForPage('document.body.innerText.includes("You\'re in control") && !!document.querySelector(\'[data-testid="browser-stop"]\')');
    assert.equal(await window.webContents.executeJavaScript('getComputedStyle(document.querySelector(\'[data-testid="browser-viewer"]\')).pointerEvents'), 'auto');
    await clickTestId('browser-done');
    await waitForPage('!!document.querySelector(\'[data-testid="browser-take"]\')');
    assert.equal((await browserFixture()).controlMode, 'agent', 'Done returns control to the agent');
    await clickTestId('browser-done');
    await waitForPage('!document.querySelector(\'[data-testid="browser-viewer"]\')');
    const sidebarRows = 'Array.from(document.querySelectorAll(\'nav[aria-label="Main navigation"] .sidebar-pages .sidebar-page-title\')).map(n => n.textContent.trim())';
    assert.deepEqual(await window.webContents.executeJavaScript(sidebarRows), ['Main Chat', 'Gadgets', 'Rewind', 'Photo Recap', 'More']);
    await clickTestId('sidebar-more');
    await waitForPage('!!document.querySelector(\'[data-testid="sidebar-browser"]\')');
    assert.deepEqual(await window.webContents.executeJavaScript(sidebarRows), ['Moments', 'Triggers', 'Connections', 'Browser']);
    await clickTestId('sidebar-browser');
    await waitForPage('!!document.querySelector(\'dialog[open] [data-testid="browser-viewer"]\')');
    await writeFile(join(directoryOut, 'browser-sidebar.png'), (await window.webContents.capturePage()).toPNG());
    await clickTestId('browser-done');
    await waitForPage('!document.querySelector(\'[data-testid="browser-viewer"]\')');
    await clickTestId('sidebar-more-back');
    await waitForPage('!!document.querySelector(\'[data-testid="sidebar-more"]\')');
    await browserFixture('human');
    await window.webContents.executeJavaScript('Array.from(document.querySelectorAll(\'nav[aria-label="Main navigation"] .sidebar-bottom button\')).find(b => /(^| · )Settings$/.test(b.getAttribute("aria-label") || b.textContent.trim())).click()');
    await waitForPage('document.body.innerText.includes("This computer")');
    // The account row is the first row of the index; its title is the account's name.
    await window.webContents.executeJavaScript('document.querySelector(".settings-index .row").click()');
    await delay(100);
    // The same React account switch must reset native capability grants.
    await clickSettingsButton('Manage sign-in and security');
    await delay(1800);
    assert.equal((await window.webContents.executeJavaScript('window.impoDesktop.state()')).preferences.input, false);
    assert.equal((await window.webContents.executeJavaScript('window.impoDesktop.state()')).preferences.paused, true);
    succeeded = true;
    console.log('PASS: desktop settings, isolated preload, OAuth callbacks, encrypted auth storage, device registration, stop, iOS navigation, Memories tabs, Notes pagination and retry, legacy links, gadget conversation filtering, long titles at desktop/mobile widths, full conversation access, offline gadget conversation, device details, personal browser, account switch and screenshots');
  } catch (error) {
    console.error(error);
  } finally {
    clearTimeout(timeout);
    await rm(directory, { recursive: true, force: true, maxRetries: 3, retryDelay: 100 });
    app.exit(succeeded ? 0 : 1);
  }
}
void main().catch(error => { console.error(error); clearTimeout(timeout); app.exit(1); });
