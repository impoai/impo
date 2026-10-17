/** Exercise installed Electron handlers, then deny every media callback before OS capture. */
import { app, BrowserWindow, session, type Session, type WebFrameMain } from 'electron';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

process.env.IMPO_DESKTOP_DEV_URL ||= 'http://127.0.0.1:5189/app/';
process.env.IMPO_DESKTOP_API_ORIGIN ||= 'http://127.0.0.1:3047';
app.commandLine.appendSwitch('use-fake-device-for-media-stream');
process.on('uncaughtException', error => { console.error('Uncaught smoke exception:', error); process.exit(1); });
const timeout = setTimeout(() => { console.error('Media permission smoke timed out'); app.exit(1); }, 60_000);
app.on('window-all-closed', () => {});

type RequestHandler = NonNullable<Parameters<Session['setPermissionRequestHandler']>[0]>;
type CheckHandler = NonNullable<Parameters<Session['setPermissionCheckHandler']>[0]>;
interface Decision {
  kind: 'request' | 'check';
  permission: string;
  allowed: boolean;
  contentsId?: number;
  mainFrame: boolean;
  requestingURL?: string;
  mediaTypes?: readonly string[];
}

async function main() {
  const profile = await mkdtemp(join(tmpdir(), 'impo-media-permissions-'));
  app.setPath('appData', profile);
  app.setPath('userData', profile);
  const decisions: Decision[] = [];
  let requestRegistrations = 0;
  let checkRegistrations = 0;
  // Register before importing main so these wrappers are in place before its
  // whenReady startup installs the real production permission handlers.
  const instrumentation = app.whenReady().then(() => {
    const activeSession = session.defaultSession;
    const installRequest = activeSession.setPermissionRequestHandler.bind(activeSession);
    const installCheck = activeSession.setPermissionCheckHandler.bind(activeSession);
    activeSession.setPermissionRequestHandler = handler => {
      assert.ok(handler, 'The application must install a request policy');
      requestRegistrations++;
      const observe: RequestHandler = (contents, permission, callback, details) => {
        handler(contents, permission, allowed => {
          if (permission === 'media' || permission === 'clipboard-sanitized-write') {
            decisions.push({ kind: 'request', permission, allowed, contentsId: contents.id, mainFrame: details.isMainFrame,
              requestingURL: details.requestingUrl, mediaTypes: 'mediaTypes' in details ? details.mediaTypes : undefined });
            // Observe the real policy without reaching OS capture or changing
            // any clipboard format already owned by the user.
            callback(false);
          } else callback(allowed);
        }, details);
      };
      installRequest(observe);
    };
    activeSession.setPermissionCheckHandler = handler => {
      assert.ok(handler, 'The application must install a check policy');
      checkRegistrations++;
      const observe: CheckHandler = (contents, permission, requestingOrigin, details) => {
        const allowed = handler(contents, permission, requestingOrigin, details);
        if (permission !== 'media' && permission !== 'clipboard-sanitized-write') return allowed;
        decisions.push({ kind: 'check', permission, allowed, contentsId: contents?.id, mainFrame: details.isMainFrame,
          requestingURL: details.requestingUrl, mediaTypes: details.mediaType ? [details.mediaType] : undefined });
        return false;
      };
      installCheck(observe);
    };
  });
  require('../src/main');
  let success = false;
  let foreign: BrowserWindow | undefined;
  try {
    await instrumentation;
    let owned: BrowserWindow | undefined;
    for (let attempt = 0; attempt < 200; attempt++) {
      owned = BrowserWindow.getAllWindows()[0];
      if (owned && !owned.webContents.isLoading()) break;
      await delay(50);
    }
    assert.ok(owned);
    assert.equal(requestRegistrations, 1);
    assert.equal(checkRegistrations, 1);
    assert.equal(app.commandLine.hasSwitch('use-fake-device-for-media-stream'), true);
    assert.equal(app.commandLine.hasSwitch('use-fake-ui-for-media-stream'), false);
    const applicationOrigin = new URL(process.env.IMPO_DESKTOP_DEV_URL!).origin;
    assert.equal(new URL(owned.webContents.getURL()).origin, applicationOrigin);

    const check = async (frame: WebFrameMain, name: 'microphone' | 'camera', expected: boolean) => {
      const before = decisions.length;
      const state = await frame.executeJavaScript(`navigator.permissions.query({name:${JSON.stringify(name)}}).then(result=>result.state)`);
      assert.equal(state, 'denied', 'The safety wrapper always denies browser media checks');
      // Chromium can recheck existing PermissionStatus subscriptions while a
      // different permission is queried; inspect only this requested media type.
      const mediaType = name === 'microphone' ? 'audio' : 'video';
      const observed = decisions.slice(before).filter(item => item.permission === 'media' && item.kind === 'check' && item.mediaTypes?.[0] === mediaType && item.requestingURL === frame.url);
      assert.ok(observed.length > 0, `${name} must reach the installed check handler`);
      assert.ok(observed.every(item => item.allowed === expected), `${name} check policy decision`);
    };
    const capture = async (frame: WebFrameMain, constraints: { audio?: boolean; video?: boolean }, expected: boolean, mainFrame: boolean) => {
      const before = decisions.length;
      const result = await frame.executeJavaScript(`navigator.mediaDevices.getUserMedia(${JSON.stringify(constraints)}).then(stream=>{
        stream.getTracks().forEach(track=>track.stop());return {opened:true};
      },error=>({opened:false,name:error.name}))`, true);
      assert.deepEqual(result, { opened: false, name: 'NotAllowedError' }, 'No capture may reach the OS');
      const observed = decisions.slice(before).filter(item => item.permission === 'media' && item.kind === 'request');
      assert.ok(observed.length > 0, 'getUserMedia must reach the installed request handler');
      assert.ok(observed.every(item => item.allowed === expected && item.mainFrame === mainFrame), 'Request policy and Chromium frame attribution must agree');
      assert.ok(observed.every(item => item.requestingURL === frame.url), 'The actual requesting document must be reported');
    };
    await check(owned.webContents.mainFrame, 'microphone', true);
    await check(owned.webContents.mainFrame, 'camera', false);
    await capture(owned.webContents.mainFrame, { audio: true, video: false }, true, true);
    await capture(owned.webContents.mainFrame, { video: true }, false, true);
    await capture(owned.webContents.mainFrame, { audio: true, video: true }, false, true);

    const clipboardBefore = decisions.length;
    const clipboardResult = await owned.webContents.executeJavaScript(`navigator.clipboard.writeText('Impo synthetic permission probe').then(
      ()=>({written:true}),error=>({written:false,name:error.name}))`, true);
    assert.deepEqual(clipboardResult, { written: false, name: 'NotAllowedError' }, 'The safety wrapper must prevent clipboard mutation');
    const clipboardDecisions = decisions.slice(clipboardBefore).filter(item => item.permission === 'clipboard-sanitized-write');
    assert.ok(clipboardDecisions.length > 0, 'Clipboard writes must reach the installed permission policy');
    assert.ok(clipboardDecisions.every(item => item.allowed && item.contentsId === owned!.webContents.id && item.mainFrame
      && item.requestingURL === owned!.webContents.getURL()), 'Owned main-frame copy must remain allowed by the application policy');

    const frameURL = `${applicationOrigin}/app/?media-permission-frame=1`;
    await owned.webContents.executeJavaScript(`new Promise((resolve,reject)=>{
      const frame=document.createElement('iframe');frame.allow='microphone; camera';
      frame.onload=()=>resolve(true);frame.onerror=reject;frame.src=${JSON.stringify(frameURL)};document.body.appendChild(frame);
    })`);
    const child = owned.webContents.mainFrame.frames.find(frame => frame.url === frameURL);
    assert.ok(child);
    await check(child, 'microphone', false);
    await capture(child, { audio: true }, false, false);

    foreign = new BrowserWindow({ show: false, webPreferences: { contextIsolation: true, sandbox: true, nodeIntegration: false } });
    await foreign.loadURL(`${applicationOrigin}/app/?media-permission-window=1`);
    await check(foreign.webContents.mainFrame, 'microphone', false);
    await capture(foreign.webContents.mainFrame, { audio: true }, false, true);
    assert.ok(decisions.some(item => item.kind === 'request' && item.contentsId === foreign!.webContents.id && !item.allowed));
    assert.ok(decisions.filter(item => item.permission === 'media' && item.allowed).every(item => item.contentsId === owned!.webContents.id && item.mainFrame && item.mediaTypes?.length === 1 && item.mediaTypes[0] === 'audio'));

    const output = resolve(__dirname, '../../../../.local/desktop-media-permissions');
    await mkdir(output, { recursive: true });
    await writeFile(join(output, 'receipt.json'), JSON.stringify({
      checkedAt: new Date().toISOString(), requestRegistrations, checkRegistrations,
      allBrowserMediaDecisionsForcedDenied: true, clipboardWriteForcedDenied: true, actualCaptureVerified: false, decisions,
    }, null, 2) + '\n');
    success = true;
    console.log('PASS: Installed Electron permission handlers allow owned main-frame audio and clipboard writes; reject camera/mixed media, same-origin iframes and foreign contents. Safety wrappers prevent OS capture and clipboard mutation.');
  } catch (error) {
    console.error(error);
  } finally {
    for (const window of BrowserWindow.getAllWindows()) window.destroy();
    // Chromium can keep profile files open until exit. Cleanup must never hold
    // the smoke process open indefinitely or disable its overall timeout.
    await Promise.race([rm(profile, { recursive: true, force: true, maxRetries: 3, retryDelay: 100 }).catch(() => {}), delay(2_000)]);
    clearTimeout(timeout);
    app.exit(success ? 0 : 1);
  }
}
void main().catch(error => { console.error(error); clearTimeout(timeout); app.exit(1); });
