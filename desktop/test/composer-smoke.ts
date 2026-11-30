/** Focused composer checks through the real Electron renderer and preload. */
import { app, BrowserWindow } from 'electron';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { checkComposer } from './composer-checks';

process.env.IMPO_DESKTOP_DEV_URL ||= 'http://127.0.0.1:5186/app/';
process.env.IMPO_DESKTOP_API_ORIGIN ||= 'http://127.0.0.1:3041';
const timeout = setTimeout(() => app.exit(1), 45_000);
app.on('window-all-closed', () => {});

async function main() {
  const profile = await mkdtemp(join(tmpdir(), 'impo-composer-'));
  app.setPath('appData', profile);
  app.setPath('userData', profile);
  require('../src/main');
  let window: BrowserWindow | undefined;
  try {
    await app.whenReady();
    for (let i = 0; i < 200; i++) {
      window = BrowserWindow.getAllWindows()[0];
      if (window && !window.webContents.isLoading()) break;
      await delay(50);
    }
    assert.ok(window);
    const wait = async (condition: string) => {
      for (let i = 0; i < 120; i++) {
        if (await window!.webContents.executeJavaScript(condition)) return;
        await delay(50);
      }
      throw new Error(`UI did not reach: ${condition}`);
    };
    await wait('!!window.impoDesktop && !!document.querySelector(".message-composer textarea") && !document.querySelector("textarea").disabled');
    await checkComposer(window, wait);
    const checkRouteFocus = async () => {
      await wait('!!document.querySelector(".message-composer textarea") && !document.querySelector("textarea").disabled');
      assert.equal(await window!.webContents.executeJavaScript(`(() => {
        const input = document.querySelector('.message-composer textarea');
        const button = document.querySelector('[aria-label="Attach"]');
        const draft = input.value;
        button.focus();
        button.dispatchEvent(new KeyboardEvent('keydown', {key:'/', bubbles:true, cancelable:true}));
        return document.activeElement === input && input.value === draft;
      })()`), true);
    };
    await window.webContents.executeJavaScript('document.querySelector(\'a[href="/app/tasks"]\').click()');
    await wait('!!document.querySelector(\'a[href="/app/tasks/new"]\')');
    await window.webContents.executeJavaScript('document.querySelector(\'a[href="/app/tasks/new"]\').click()');
    await checkRouteFocus();
    await window.webContents.executeJavaScript('document.querySelector(\'a[href="/app/tasks"]\').click()');
    await wait('!!document.querySelector(".task-row")');
    await window.webContents.executeJavaScript('document.querySelector(".task-row").click()');
    await checkRouteFocus();
    await window.webContents.executeJavaScript('document.querySelector(\'a[href="/app/gadgets"]\').click()');
    await wait('document.querySelector("h1")?.textContent === "Gadgets" && document.body.innerText.includes("Kitchen companion")');
    await window.webContents.executeJavaScript('Array.from(document.querySelectorAll("li")).find(row => row.innerText.includes("Kitchen companion")).querySelector("button").click()');
    await checkRouteFocus();
    await window.webContents.executeJavaScript('document.querySelector(\'a[href="/app/"]\').click()');
    await checkRouteFocus();
    const output = resolve(__dirname, '../../../../.local/composer-20261018');
    await mkdir(output, {recursive: true});
    await writeFile(join(output, 'desktop-composer.png'), (await window.webContents.capturePage()).toPNG());
    console.log('Desktop composer passed: single row, narrow layout, slash focus in Main Chat/new/existing/Gadget conversations, editable/modal/IME guards, multiline, attachments and retry.');
  } finally {
    clearTimeout(timeout);
    window?.destroy();
    await rm(profile, {recursive: true, force: true});
  }
}

main().then(() => app.exit(0), error => { console.error(error); app.exit(1); });
