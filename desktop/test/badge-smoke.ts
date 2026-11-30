/** The Dock badge, the page title and the Today item follow Today's unread count (contracts/read-state.md, App badge). */
import { app, BrowserWindow } from 'electron';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtemp, mkdir, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

process.env.IMPO_DESKTOP_DEV_URL ||= 'http://127.0.0.1:5189/app/';
process.env.IMPO_DESKTOP_API_ORIGIN ||= 'http://127.0.0.1:3047';
const fixture = process.env.IMPO_DESKTOP_API_ORIGIN;
const timeout = setTimeout(() => app.exit(1), 90_000);
app.on('window-all-closed', () => {});

async function main() {
  const profile = await mkdtemp(join(tmpdir(), 'impo-badge-'));
  app.setPath('appData', profile);
  app.setPath('userData', profile);
  // Fresh posts so Today has something unread in the last 7 days; main must load before app is ready.
  execFileSync('curl', ['-sf', '-X', 'POST', `${fixture}/fixture/feed-posts`]);
  require('../src/main');
  const output = resolve(__dirname, '../../../../.local/badge-ui');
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
    const wait = async (condition: () => Promise<boolean> | boolean, what: string) => {
      for (let i = 0; i < 160; i++) { if (await condition()) return; await delay(50); }
      throw new Error(`Did not reach: ${what}`);
    };
    const shot = async (name: string) => {
      await delay(250);
      await writeFile(join(output, name), (await window!.webContents.capturePage()).toPNG());
    };
    const todayItem = 'Array.from(document.querySelectorAll("a[href=\'/app/feed\']")).find(x=>x.checkVisibility())';
    await wait(() => js('!!document.querySelector("textarea, [data-hold-bar]")'), 'Main Chat');
    await delay(500);
    if (await js('Array.from(document.querySelectorAll("button")).some(x=>x.checkVisibility()&&x.innerText.trim()==="Not now")'))
      await js('Array.from(document.querySelectorAll("button")).find(x=>x.checkVisibility()&&x.innerText.trim()==="Not now").click()');

    await wait(async () => app.getBadgeCount() > 0, 'a Dock badge');
    const count = app.getBadgeCount();
    assert.equal(await js(`${todayItem}?.getAttribute("aria-label")`), `Moments, ${count} unread`);
    assert.equal(await js(`${todayItem}?.querySelector("[data-testid='unread-Moments']")?.textContent`), String(count));
    assert.match(await js<string>('document.title'), new RegExp(`^\\(${count}\\) `));
    await shot('desktop-today-count.png');

    // Reading Today clears the count everywhere.
    await js(`${todayItem}.click()`);
    await wait(async () => app.getBadgeCount() === 0, 'the Dock badge cleared');
    await wait(async () => !/^\(\d+\+?\) /.test(await js<string>('document.title')), 'the title cleared');
    await js('Array.from(document.querySelectorAll("a")).find(x=>x.checkVisibility()&&x.getAttribute("href")==="/app/").click()');
    await wait(() => js(`!${todayItem}?.hasAttribute("aria-label")`), 'the Moments item without a count');
    await shot('desktop-today-read.png');
    success = true;
  } finally {
    clearTimeout(timeout);
    app.exit(success ? 0 : 1);
  }
}

main().catch(error => { console.error(error); app.exit(1); });
