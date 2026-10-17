/** Real preload/renderer recovery checks with synthetic audio and isolated IPC handlers. */
import { app, BrowserWindow, ipcMain } from 'electron';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

process.env.IMPO_DESKTOP_DEV_URL ||= 'http://127.0.0.1:5189/app/';
process.env.IMPO_DESKTOP_API_ORIGIN ||= 'http://127.0.0.1:3047';
const timeout = setTimeout(() => app.exit(1), 90_000);
app.on('window-all-closed', () => {});

async function main() {
  const profile = await mkdtemp(join(tmpdir(), 'impo-voice-recovery-'));
  app.setPath('appData', profile);
  app.setPath('userData', profile);
  require('../src/main');
  const output = resolve(__dirname, '../../../../.local/voice-permission-ui');
  await mkdir(output, { recursive: true });
  let window: BrowserWindow | undefined;
  let success = false;
  let microphoneStatus = 'denied';
  let settingsCalls = 0;
  let settingsFail = true;
  try {
    await app.whenReady();
    for (let i = 0; i < 200; i++) {
      window = BrowserWindow.getAllWindows()[0];
      if (window && !window.webContents.isLoading()) break;
      await delay(50);
    }
    assert.ok(window);
    // Exercise actual contextBridge methods without opening settings or requesting OS consent.
    ipcMain.removeHandler('impo:microphone-status');
    ipcMain.handle('impo:microphone-status', () => microphoneStatus);
    ipcMain.removeHandler('impo:open-microphone-settings');
    ipcMain.handle('impo:open-microphone-settings', () => {
      settingsCalls++;
      if (settingsFail) throw new Error('Synthetic settings failure');
    });
    const js = <T = unknown>(script: string): Promise<T> => window!.webContents.executeJavaScript(script);
    const wait = async (condition: string) => {
      for (let i = 0; i < 120; i++) { if (await js(condition)) return; await delay(50); }
      throw new Error(`UI did not reach: ${condition}`);
    };
    const click = async (label: string) => {
      const find = `Array.from(document.querySelectorAll('button,a')).find(x=>x.checkVisibility()&&(x.getAttribute('aria-label')||x.querySelector('.row-title')?.textContent.trim()||x.innerText.trim())===${JSON.stringify(label)})`;
      await wait(`!!(${find})`);
      await window!.webContents.executeJavaScript(`(${find}).click()`, true);
    };
    const shot = async (name: string) => {
      await delay(250);
      await writeFile(join(output, name), (await window!.webContents.capturePage()).toPNG());
    };
    await wait('!!document.querySelector("textarea")');
    // Settings is a page: Back leaves the Appearance panel, then Settings itself.
    const closeSettings = async () => {
      for (let i = 0; i < 4 && await js('location.pathname === "/app/settings"'); i++) { await click('Back'); await delay(100); }
      await wait('!!document.querySelector("textarea")');
    };
    await click('Settings');
    await click('Appearance');
    await click('Light');
    await closeSettings();
    await js(`(() => {
      if(location.hostname!=='127.0.0.1')throw Error('Fixture only');
      window.__voiceMode='denied';window.__voiceRequests=0;window.__voiceStopped=0;
      window.__voiceStream=()=>({getTracks:()=>[{stop(){window.__voiceStopped++}}]});
      navigator.mediaDevices.getUserMedia=async()=>{
        window.__voiceRequests++;
        if(window.__voiceMode==='pending')return new Promise(resolve=>window.__resolveVoice=()=>resolve(window.__voiceStream()));
        if(window.__voiceMode==='success')return window.__voiceStream();
        throw new DOMException('Synthetic capture failure',({denied:'NotAllowedError',missing:'NotFoundError',busy:'NotReadableError'})[window.__voiceMode]);
      };
      window.__recorder=class {static isTypeSupported(){return true}constructor(stream){this.stream=stream;this.state='inactive';this.mimeType='audio/webm;codecs=opus'}start(){this.state='recording'}stop(){this.state='inactive';queueMicrotask(()=>{this.ondataavailable?.({data:new Blob(['IMPO_ANDROID_FIXTURE_VOICE'],{type:this.mimeType})});this.onstop?.()})}};
      window.MediaRecorder=window.__recorder;
      const field=document.querySelector('textarea');Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set.call(field,'Keep my draft.');field.dispatchEvent(new Event('input',{bubbles:true}));
    })()`);
    await click('Click to talk');
    await wait('document.body.innerText.includes("Microphone access is blocked")');
    assert.match(await js<string>('document.body.innerText'), /allow Impo/);
    assert.doesNotMatch(await js<string>('document.querySelector(".astryx-banner-description").textContent'), /Computer Use/);
    await click('Open Settings');
    await wait('document.body.innerText.includes("Couldn’t open System Settings")');
    assert.equal(settingsCalls, 1);
    assert.equal(await js('document.querySelector("textarea").value'), 'Keep my draft.');
    await shot('desktop-denied-light.png');
    await click('Settings');
    await click('Appearance');
    await click('Dark');
    await closeSettings();
    // Settings is a full page, so Chat remounts and the blocked notice is raised again by a new attempt.
    await click('Click to talk');
    await wait('document.body.innerText.includes("Microphone access is blocked")');
    await js('window.__voiceRequests=1');
    assert.equal(await js('document.querySelector("textarea").value'), 'Keep my draft.');
    await shot('desktop-denied-dark.png');
    settingsFail = false;
    await click('Open Settings');
    for (let i = 0; i < 30 && settingsCalls < 2; i++) await delay(20);
    assert.equal(settingsCalls, 2);
    microphoneStatus = 'granted';
    await js('window.dispatchEvent(new Event("focus"))');
    await wait('document.body.innerText.includes("Microphone access is ready")');
    assert.equal(await js('window.__voiceRequests'), 1);
    assert.equal(await js('document.querySelector("textarea").value'), 'Keep my draft.');
    await js('window.__voiceMode="success"');
    await click('Click to talk');
    await wait('!!document.querySelector(".is-recording")');
    await click('Click to send');
    await wait('document.querySelector("textarea").value.includes("Android voice fixture transcript")');
    assert.match(await js<string>('document.querySelector("textarea").value'), /^Keep my draft\./);
    for (const [mode, title] of [['missing', 'No microphone was found'], ['busy', 'The microphone could not start']]) {
      await js(`window.__voiceMode=${JSON.stringify(mode)}`);
      await click('Click to talk');
      await wait(`document.body.innerText.includes(${JSON.stringify(title)})`);
    }
    await js('window.MediaRecorder=undefined');
    await click('Click to talk');
    await wait('document.body.innerText.includes("Voice input is unavailable here")');
    assert.equal(await js('Array.from(document.querySelectorAll("button")).some(x=>x.innerText==="Open Settings")'), false);
    await js('window.MediaRecorder=window.__recorder;window.__voiceMode="pending"');
    const before = await js<number>('window.__voiceRequests');
    await js('for(let i=0;i<10;i++)document.querySelector(\'button[aria-label="Click to talk"]\').click()');
    await wait('document.body.innerText.includes("Waiting for microphone")');
    assert.equal(await js('window.__voiceRequests'), before + 1);
    await js('window.dispatchEvent(new KeyboardEvent("keydown",{key:"Escape",bubbles:true}))');
    await wait('!document.body.innerText.includes("Waiting for microphone")');
    const stopped = await js<number>('window.__voiceStopped');
    await js('window.__resolveVoice()');
    await wait(`window.__voiceStopped>${stopped}`);
    assert.equal(await js('!!document.querySelector(".is-recording")'), false);
    await click('Click to talk');
    await wait('document.body.innerText.includes("Waiting for microphone")');
    await click('Cancel microphone request');
    await js('window.__resolveVoice()');
    await wait('!document.body.innerText.includes("Waiting for microphone")');
    // Native restrictions get accurate guidance and no misleading retry control.
    microphoneStatus = 'restricted';
    await js('window.__voiceMode="denied"');
    await click('Click to talk');
    await wait('document.body.innerText.includes("device administrator")');
    assert.equal(await js('Array.from(document.querySelectorAll("button")).some(x=>x.innerText==="Try microphone again")'), false);
    window.setMinimumSize(320, 400);
    window.setContentSize(390, 844);
    await delay(100);
    assert.equal(await js('document.documentElement.scrollWidth>innerWidth'), false);
    await shot('desktop-restricted-mobile-dark.png');
    success = true;
    console.log('Voice recovery UI passed: actual preload IPC, denied/settings failure/recheck, preserved draft, no auto-start, explicit retry, missing/busy/unsupported, rapid starts, Escape/cancel, late stream cleanup and light/dark.');
  } finally {
    if (!success && window && !window.isDestroyed()) await shotFailure(window, output);
    window?.destroy();
    await rm(profile, { recursive: true, force: true });
    clearTimeout(timeout);
  }
}
async function shotFailure(window: BrowserWindow, output: string) {
  await writeFile(join(output, 'desktop-voice-failure.png'), (await window.webContents.capturePage()).toPNG());
}
main().then(() => app.exit(0)).catch(error => { console.error(error); app.exit(1); });
