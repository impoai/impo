/** Real popup, preload and main-process checks; external launches are intercepted. */
import { app, BrowserWindow, ipcMain, Menu, nativeTheme, shell } from 'electron';
import assert from 'node:assert/strict';
import { mkdtempSync } from 'node:fs';
import { mkdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

process.env.IMPO_DESKTOP_DEV_URL ||= 'http://127.0.0.1:5189/app/';
process.env.IMPO_DESKTOP_API_ORIGIN ||= 'http://127.0.0.1:3047';
const timeout = setTimeout(() => { console.error('Mobile download smoke timed out'); app.exit(1); }, 60_000);
process.on('uncaughtException', error => { console.error(error); process.exit(1); });
app.on('window-all-closed', () => {});

async function main() {
  const profile = mkdtempSync(join(tmpdir(), 'impo-mobile-download-'));
  app.setPath('appData', profile);
  app.setPath('userData', profile);
  const output = resolve(__dirname, '../../../../.local/desktop-mobile-download');
  const originalOpen = shell.openExternal;
  const originalTheme = nativeTheme.themeSource;
  const originalHandle = ipcMain.handle;
  const ipcCalls: { url: unknown; contentsId: number; mainFrame: boolean; frameURL?: string }[] = [];
  const opened: string[] = [];
  let failBrowser = true;
  shell.openExternal = async url => {
    if (failBrowser) throw new Error('Synthetic browser launch failure');
    opened.push(url);
  };
  // Observe the real handler rather than replacing its ownership/URL checks.
  ipcMain.handle = (channel, handler) => originalHandle.call(ipcMain, channel, channel === 'impo:open-external'
    ? (event, ...args) => {
      ipcCalls.push({ url: args[0], contentsId: event.sender.id, mainFrame: event.senderFrame === event.sender.mainFrame, frameURL: event.senderFrame?.url });
      return handler(event, ...args);
    } : handler);
  require('../src/main');
  let window: BrowserWindow | undefined;
  let success = false;
  try {
    await mkdir(output, { recursive: true });
    await app.whenReady();
    nativeTheme.themeSource = 'light';
    for (let attempt = 0; attempt < 200; attempt++) {
      window = BrowserWindow.getAllWindows()[0];
      if (window && !window.webContents.isLoading()) break;
      await delay(50);
    }
    assert.ok(window);
    window.showInactive(); window.webContents.focus();
    const js = <T = unknown>(code: string): Promise<T> => window!.webContents.executeJavaScript(code);
    const wait = async (condition: string) => {
      for (let attempt = 0; attempt < 160; attempt++) {
        if (await js(condition)) return;
        await delay(50);
      }
      throw new Error(`UI did not reach: ${condition}`);
    };
    const click = async (label: string) => {
      // Settings rows carry a detail line; match them by their title.
      const find = `Array.from((document.querySelector('dialog[open]')||document).querySelectorAll('button,a')).find(element=>element.checkVisibility()&&(element.getAttribute('aria-label')||element.querySelector('.row-title')?.textContent.trim()||element.innerText.trim())===${JSON.stringify(label)})`;
      await wait(`!!(${find})`);
      const point = await js<{ x: number; y: number }>(`(() => {
        const element=${find};element.scrollIntoView({block:'nearest'});
        const rect=element.getBoundingClientRect();return {x:Math.round(rect.x+rect.width/2),y:Math.round(rect.y+rect.height/2)};
      })()`);
      window!.webContents.sendInputEvent({ type: 'mouseDown', ...point, button: 'left', clickCount: 1 });
      window!.webContents.sendInputEvent({ type: 'mouseUp', ...point, button: 'left', clickCount: 1 });
      await delay(80);
    };
    const popup = 'document.querySelector("dialog[open]")';
    const qrOpen = '!!document.querySelector("dialog[open] .mobile-download-qr")';
    const agentField = 'document.querySelector(\'input[placeholder="Name your agent..."]\')';
    const settingsIndex = '!!document.querySelector("#settings-title")?.checkVisibility()';
    const settingsButton = 'Array.from(document.querySelectorAll(\'nav[aria-label="Main navigation"] .sidebar-bottom button\')).find(item=>item.checkVisibility()&&/(^| · )Settings$/.test(item.getAttribute("aria-label")||item.innerText.trim()))';
    await wait('!!document.querySelector("textarea")');
    await js(`(() => {
      const field=document.querySelector('textarea');
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set.call(field,'Keep this mobile download draft.');
      field.dispatchEvent(new Event('input',{bubbles:true}));
    })()`);
    const chat = await js<{ url: string; timeOrigin: number }>('({url:location.href,timeOrigin:performance.timeOrigin})');
    await wait(`!!${settingsButton}`);
    await click(await js<string>(`${settingsButton}.getAttribute("aria-label")||${settingsButton}.innerText.trim()`));
    await wait(settingsIndex);
    await click('Your agent');
    await wait(`!!${agentField}`);
    await js(`(() => {
      const input=${agentField};window.__mobileSettingsAgentField=input;
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(input,'Keep this unsaved agent name');
      input.dispatchEvent(new Event('input',{bubbles:true}));
    })()`);
    // Back to the index; the agent panel stays mounted with its unsaved edit.
    await click('Back');
    await wait(settingsIndex);
    const original = await js<{ url: string; timeOrigin: number; history: number }>('({url:location.href,timeOrigin:performance.timeOrigin,history:history.length})');
    let loads = 0;
    let navigations = 0;
    window.webContents.on('did-navigate', () => loads++);
    window.webContents.on('did-navigate-in-page', () => navigations++);
    const preserved = async (modals = 1) => {
      assert.deepEqual(await js('({url:location.href,timeOrigin:performance.timeOrigin,history:history.length})'), original);
      assert.equal(await js(`${agentField}?.value`), 'Keep this unsaved agent name');
      assert.equal(await js(`${agentField}===window.__mobileSettingsAgentField`), true, 'QR transitions must keep the Settings form mounted');
      assert.equal(await js('document.querySelectorAll("dialog[open]").length'), modals, 'Only the popup may be open');
      assert.equal(loads, 0, 'The popup must not reload the current conversation');
      assert.equal(navigations, 0, 'The popup must not navigate the current conversation');
      assert.equal(BrowserWindow.getAllWindows().length, 1, 'Downloads must not open another Electron window');
    };
    const assertLayout = async (appearance: 'light' | 'dark') => {
      await wait(`${popup}?.innerText.includes('iPhone')&&${popup}?.innerText.includes('Android')`);
      await delay(250);
      const layout = await js<{ images: number; visible: boolean; bounded: boolean; overflow: boolean; background: string }>(`(() => {
        const dialog=${popup};const rect=dialog.getBoundingClientRect();
        const images=Array.from(dialog.querySelectorAll('img,svg[role="img"]'));
        return {images:images.length,visible:images.every(image=>{const box=image.getBoundingClientRect();return image.checkVisibility()&&(!(image instanceof HTMLImageElement)||(image.complete&&image.naturalWidth>0))&&box.width>=128&&box.height>=128&&box.top>=rect.top&&box.bottom<=rect.bottom;}),
          bounded:rect.left>=0&&rect.top>=0&&rect.right<=innerWidth+1&&rect.bottom<=innerHeight+1,
          overflow:document.documentElement.scrollWidth>innerWidth||dialog.scrollWidth>dialog.clientWidth+1,
          background:getComputedStyle(dialog).backgroundColor};
      })()`);
      assert.equal(layout.images, 2, 'Both platform QR cards must be present');
      assert.equal(layout.visible, true, 'Both QR codes must be visible at a usable size');
      assert.equal(layout.bounded, true);
      assert.equal(layout.overflow, false);
      await writeFile(join(output, `mobile-download-${appearance}.png`), (await window!.webContents.capturePage()).toPNG());
      return layout;
    };
    await click('Impo on your phone');
    await wait(qrOpen);
    assert.equal(opened.length, 0);
    assert.equal(ipcCalls.length, 0, 'Opening the popup must not launch an external link');
    const light = await assertLayout('light');
    await preserved();

    window.webContents.sendInputEvent({ type: 'keyDown', keyCode: 'Escape' });
    window.webContents.sendInputEvent({ type: 'keyUp', keyCode: 'Escape' });
    await wait(`!(${qrOpen})&&${settingsIndex}`);
    await wait('(document.activeElement?.getAttribute("aria-label")||document.activeElement?.textContent.trim())==="Impo on your phone"');
    await preserved(0);

    nativeTheme.themeSource = 'dark';
    await wait('matchMedia("(prefers-color-scheme: dark)").matches');
    await click('Impo on your phone');
    await wait(qrOpen);
    const dark = await assertLayout('dark');
    assert.notEqual(dark.background, light.background, 'The popup must adapt to light and dark appearances');
    const appStore = 'https://apps.apple.com/app/id6816377222';
    const android = 'https://play.google.com/store/apps/details?id=ai.impo.android';
    assert.deepEqual(await js(`Array.from(${popup}.querySelectorAll('a[href]')).map(link=>link.href).sort()`), [appStore, android].sort());
    await click('Open App Store');
    await wait(`${popup}?.querySelector('[role="alert"]')?.textContent.includes('Couldn’t open your browser')`);
    assert.equal(opened.length, 0);
    assert.deepEqual(ipcCalls.map(call => call.url), [appStore]);
    await preserved();
    failBrowser = false;
    await click('Open App Store');
    for (let attempt = 0; attempt < 100 && opened.length < 1; attempt++) await delay(20);
    assert.deepEqual(opened, [appStore]);
    await wait(`!${popup}?.querySelector('[role="alert"]')`);
    await click('Open Google Play');
    for (let attempt = 0; attempt < 100 && opened.length < 2; attempt++) await delay(20);
    assert.deepEqual(opened, [appStore, android]);
    assert.deepEqual(ipcCalls.map(call => call.url), [appStore, appStore, android]);
    assert.ok(ipcCalls.every(call => call.contentsId === window!.webContents.id && call.mainFrame && call.frameURL === original.url));
    await preserved();
    await click('Close');
    await wait(`!(${qrOpen})&&${settingsIndex}`);
    await wait('(document.activeElement?.getAttribute("aria-label")||document.activeElement?.textContent.trim())==="Impo on your phone"');
    await preserved(0);
    const popupNavigations = navigations;
    await click('Impo on your phone');
    await wait(qrOpen);
    const settings = Menu.getApplicationMenu()?.items[0]?.submenu?.items.find(item => item.label === 'Settings…');
    assert.ok(settings);
    assert.equal(settings.accelerator, 'CommandOrControl+,');
    settings.click();
    // Settings is already open: the native request closes the popup and keeps the page.
    await wait(`!document.querySelector("dialog[open]")&&${settingsIndex}`);
    await preserved(0);
    await click('Your agent');
    await wait(`location.hash === "#agent" && !!${agentField}?.checkVisibility()`);
    assert.equal(await js(`${agentField}.value`), 'Keep this unsaved agent name');
    await click('Back');
    await wait(settingsIndex);
    await click('Back');
    await wait('!!document.querySelector("textarea")');
    assert.equal(await js('location.href'), chat.url);
    assert.equal(await js('performance.timeOrigin'), chat.timeOrigin);
    assert.equal(await js('document.querySelector("textarea").value'), 'Keep this mobile download draft.');
    assert.equal(loads, 0);
    await writeFile(join(output, 'receipt.json'), JSON.stringify({ checkedAt: new Date().toISOString(), appearance: { light, dark },
      ipcCalls, externalLaunchesIntercepted: true, draftPreserved: true, settingsFormPreserved: true,
      focusRestored: ['Escape', 'Close'], nativeSettingsReturnedFromPopup: true,
      navigationCount: popupNavigations, reloadCount: loads, fixtureAPI: process.env.IMPO_DESKTOP_API_ORIGIN }, null, 2) + '\n');
    success = true;
    console.log('PASS: Mobile download popup preserves conversation/draft, shows both QR cards in light/dark, restores focus, and uses actual safe preload IPC with browser failure/retry. No OS launch or download.');
  } catch (error) {
    console.error(error);
    if (window && !window.isDestroyed()) {
      await writeFile(join(output, 'failure.png'), (await window.webContents.capturePage()).toPNG());
      await writeFile(join(output, 'failure.txt'), await window.webContents.executeJavaScript('document.body.innerText'));
    }
  } finally {
    shell.openExternal = originalOpen;
    ipcMain.handle = originalHandle;
    nativeTheme.themeSource = originalTheme;
    for (const item of BrowserWindow.getAllWindows()) item.destroy();
    await Promise.race([rm(profile, { recursive: true, force: true, maxRetries: 3, retryDelay: 100 }).catch(() => {}), delay(2_000)]);
    clearTimeout(timeout);
    app.exit(success ? 0 : 1);
  }
}
void main().catch(error => { console.error(error); clearTimeout(timeout); app.exit(1); });
