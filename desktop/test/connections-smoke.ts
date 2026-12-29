/** Real renderer/preload/main regression coverage; synthetic OAuth never opens a browser. */
import { app, BrowserWindow, session, shell } from 'electron';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

process.env.IMPO_DESKTOP_DEV_URL ||= 'http://127.0.0.1:5186/app/connections';
process.env.IMPO_DESKTOP_API_ORIGIN ||= 'http://127.0.0.1:3041';
const timeout = setTimeout(() => { console.error('Desktop connections smoke timed out'); app.exit(1); }, 60000);

async function main() {
  const directory = await mkdtemp(join(tmpdir(), 'impo-connections-'));
  require('../src/main');
  app.setPath('userData', directory);
  let succeeded = false;
  const originalOpen = shell.openExternal;
  try {
    await app.whenReady();
    let window: BrowserWindow | undefined;
    for (let i = 0; i < 200; i++) {
      window = BrowserWindow.getAllWindows()[0];
      if (window && !window.webContents.isLoading()) break;
      await delay(50);
    }
    assert.ok(window);
    const waitFor = async (condition: string) => {
      for (let i = 0; i < 200; i++) {
        if (await window!.webContents.executeJavaScript(condition)) return;
        await delay(50);
      }
      throw new Error(`UI did not reach: ${condition}\n${await window!.webContents.executeJavaScript('document.body.innerText')}`);
    };
    const authorizationURL = 'https://connect.example.test/google-drive?state=synthetic';
    let redirectURL = authorizationURL;
    let status = 'disconnected';
    let refreshed = 0;
    let failConnect = false;
    const connector = () => ({ toolkit: 'googledrive', name: 'Google Drive', description: 'Synthetic connection', status, featured: true });
    await session.defaultSession.protocol.handle('http', async request => {
      const url = new URL(request.url);
      const path = url.pathname;
      if (url.origin === new URL(process.env.IMPO_DESKTOP_DEV_URL!).origin && path.startsWith('/api/v1/connectors')) {
        if (path.endsWith('/connect')) {
          if (failConnect) return Response.json({ error: { code: 'connector_unavailable', message: 'Connection service is unavailable.' } }, { status: 503 });
          status = 'pending';
          return Response.json({ redirectURL, expiresAt: new Date(Date.now() + 60000).toISOString() });
        }
        if (path.endsWith('/refresh')) {
          refreshed++;
          status = 'connected';
          return Response.json(connector());
        }
        return Response.json({ connectors: [connector()] });
      }
      return session.defaultSession.fetch(request, { bypassCustomProtocolHandlers: true });
    });
    const opened: string[] = [];
    let failBrowser = false;
    shell.openExternal = async url => {
      if (failBrowser) throw new Error('Synthetic browser launch failure');
      opened.push(url);
    };
    const reset = async () => {
      status = 'disconnected';
      await window!.loadURL(process.env.IMPO_DESKTOP_DEV_URL!);
      await waitFor('!!document.querySelector(".connection-row")');
      await window!.webContents.executeJavaScript('document.querySelector(".connection-row").click()');
      await waitFor('Array.from(document.querySelectorAll("button")).some(b => b.textContent.trim() === "Connect")');
    };
    const connect = () => window!.webContents.executeJavaScript('Array.from(document.querySelectorAll("button")).find(b => b.textContent.trim() === "Connect").click()');
    await reset();
    // A browser popup is deliberately unavailable in the Desktop host.
    assert.equal(await window.webContents.executeJavaScript('window.open("about:blank", "_blank")'), null);
    const windowCount = BrowserWindow.getAllWindows().length;
    await connect();
    await waitFor('Array.from(document.querySelectorAll("button")).some(b => b.textContent.trim() === "Disconnect")');
    assert.deepEqual(opened, [authorizationURL]);
    assert.ok(refreshed > 0, 'OAuth completion is reconciled through the owned refresh endpoint');
    assert.equal(BrowserWindow.getAllWindows().length, windowCount);
    assert.equal(await window.webContents.executeJavaScript('location.pathname'), '/app/connections');
    assert.equal(await window.webContents.executeJavaScript('!!document.querySelector("[role=alert]")'), false);
    const output = resolve(__dirname, '../../../../.local/desktop');
    await mkdir(output, { recursive: true });
    await writeFile(join(output, 'connections.png'), (await window.webContents.capturePage()).toPNG());

    failBrowser = true;
    await reset();
    await connect();
    await waitFor('document.body.innerText.includes("Could not open your browser. Try connecting again.")');
    assert.equal(await window.webContents.executeJavaScript('document.body.innerText.includes("Allow pop-up")'), false);
    assert.equal(await window.webContents.executeJavaScript('document.body.innerText.includes("impo:open-external")'), false);
    failBrowser = false;

    redirectURL = 'javascript:alert(1)';
    await reset();
    await connect();
    await waitFor('document.body.innerText.includes("The service returned an invalid sign-in link.")');
    redirectURL = authorizationURL;
    failConnect = true;
    await reset();
    await connect();
    await waitFor('document.body.innerText.includes("Connection service is unavailable.")');
    assert.deepEqual(opened, [authorizationURL], 'Failed connections never launch the browser');

    // Validate at the IPC boundary, independently of the renderer's URL check.
    for (const value of [null, {}, '', 'javascript:alert(1)', 'file:///tmp/test', 'http://example.test', 'mailto:user@example.test', 'https://user:pass@example.test', 'https://example.test/a b', 'https://example.test/\\path', `https://example.test/${'x'.repeat(4096)}`]) {
      await assert.rejects(window.webContents.executeJavaScript(`window.impoDesktop.openExternal(${JSON.stringify(value)})`));
    }
    const untrusted = new BrowserWindow({ show: false, webPreferences: { preload: resolve(__dirname, '../src/preload.js'), contextIsolation: true, sandbox: true, nodeIntegration: false } });
    try {
      await untrusted.loadURL('about:blank');
      await assert.rejects(untrusted.webContents.executeJavaScript(`window.impoDesktop.openExternal(${JSON.stringify(authorizationURL)})`), /Untrusted desktop frame/);
    } finally { untrusted.destroy(); }
    assert.deepEqual(opened, [authorizationURL]);
    succeeded = true;
    console.log('PASS: Desktop connector authorization opens through native IPC while popups are denied; status refresh, browser/API failures, unsafe URLs and untrusted callers verified');
  } catch (error) {
    console.error(error);
  } finally {
    shell.openExternal = originalOpen;
    clearTimeout(timeout);
    await rm(directory, { recursive: true, force: true, maxRetries: 3, retryDelay: 100 });
    app.exit(succeeded ? 0 : 1);
  }
}
void main().catch(error => { console.error(error); clearTimeout(timeout); app.exit(1); });
