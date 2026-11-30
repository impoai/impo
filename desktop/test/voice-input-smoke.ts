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
      const find = `Array.from(document.querySelectorAll('button,a')).find(x=>x.checkVisibility()&&(x.getAttribute('aria-label')||x.querySelector('.row-title')?.textContent.trim()||x.innerText.trim()).replace(/^.+ · (?=Settings$)/,'')===${JSON.stringify(label)})`;
      await wait(`!!(${find})`);
      await window!.webContents.executeJavaScript(`(${find}).click()`, true);
    };
    const shot = async (name: string) => {
      await delay(250);
      await writeFile(join(output, name), (await window!.webContents.capturePage()).toPNG());
    };
    await wait('!!document.querySelector("textarea")');
    // A fresh fixture account is asked for profile links once; that sheet is not under test.
    await delay(500);
    if (await js('Array.from(document.querySelectorAll("button")).some(x=>x.checkVisibility()&&x.innerText.trim()==="Not now")')) await click('Not now');
    // Settings is a page: Back leaves the Appearance panel, then Settings itself.
    const closeSettings = async () => {
      for (let i = 0; i < 4 && await js('location.pathname === "/app/settings"'); i++) { await click('Back'); await delay(100); }
      await wait('!!document.querySelector("textarea, [data-hold-bar]")');
    };
    await click('Settings');
    await click('Appearance');
    await click('Light');
    await closeSettings();
    await js(`(() => {
      if(location.hostname!=='127.0.0.1')throw Error('Fixture only');
      window.__voiceMode='denied';window.__voiceRequests=0;window.__voiceStopped=0;window.__posts=[];
      const fetch0=window.fetch;window.fetch=(input,init)=>{if((init?.method||'GET')==='POST')window.__posts.push(new URL(String(input instanceof Request?input.url:input),location.href).pathname);return fetch0(input,init)};
      window.__voiceStream=()=>({getTracks:()=>[{stop(){window.__voiceStopped++}}]});
      navigator.mediaDevices.getUserMedia=async()=>{
        window.__voiceRequests++;
        if(window.__voiceMode==='pending')return new Promise(resolve=>window.__resolveVoice=()=>resolve(window.__voiceStream()));
        if(window.__voiceMode==='success')return window.__voiceStream();
        throw new DOMException('Synthetic capture failure',({denied:'NotAllowedError',missing:'NotFoundError',busy:'NotReadableError'})[window.__voiceMode]);
      };
      window.__recorder=class {static isTypeSupported(){return true}constructor(stream){this.stream=stream;this.state='inactive';this.mimeType='audio/webm;codecs=opus'}start(){this.state='recording'}stop(){this.state='inactive';queueMicrotask(()=>{this.ondataavailable?.({data:new Blob(['IMPO_ANDROID_FIXTURE_VOICE'],{type:this.mimeType})});this.onstop?.()})}};
      window.MediaRecorder=window.__recorder;
    })()`);
    // Space held on the focused Hold to talk bar is the keyboard's hold (docs/composer.md).
    const bar = 'document.querySelector("[data-hold-bar]")';
    const key = (type: 'keydown' | 'keyup') => js(`(${bar}.focus(), ${bar}.dispatchEvent(new KeyboardEvent(${JSON.stringify(type)},{key:" ",bubbles:true})))`);
    const voiceMode = async () => {
      if (!await js(`!!${bar}`)) await click('Switch to voice');
      await wait(`!!${bar}`);
    };
    const hold = async () => { await voiceMode(); await key('keydown'); };
    const release = () => key('keyup');
    const posts = () => js<string[]>('window.__posts');
    await hold();
    await wait('document.body.innerText.includes("Microphone access is blocked")');
    await release();
    assert.match(await js<string>('document.body.innerText'), /allow Impo/);
    assert.doesNotMatch(await js<string>('document.body.innerText'), /Didn’t catch that/);
    assert.doesNotMatch(await js<string>('document.querySelector(".astryx-banner-description").textContent'), /Computer Use/);
    await click('Open Settings');
    await wait('document.body.innerText.includes("Couldn’t open System Settings")');
    assert.equal(settingsCalls, 1);
    await shot('desktop-denied-light.png');
    await click('Settings');
    await click('Appearance');
    await click('Dark');
    await closeSettings();
    // Settings is a full page, so Chat remounts; the voice mode is remembered and a new hold raises the notice again.
    await wait(`!!${bar}`);
    await hold();
    await wait('document.body.innerText.includes("Microphone access is blocked")');
    await release();
    await js('window.__voiceRequests=1');
    await shot('desktop-denied-dark.png');
    settingsFail = false;
    await click('Open Settings');
    for (let i = 0; i < 30 && settingsCalls < 2; i++) await delay(20);
    assert.equal(settingsCalls, 2);
    microphoneStatus = 'granted';
    await js('window.dispatchEvent(new Event("focus"))');
    await wait('document.body.innerText.includes("Microphone access is ready")');
    assert.equal(await js('window.__voiceRequests'), 1);
    // Main Chat: a released hold is sent at once as a voice message; nothing waits in the field.
    await js('window.__voiceMode="success";window.__posts=[]');
    await hold();
    await wait('!!document.querySelector(".message-composer.is-recording")');
    assert.equal(await js('document.querySelector(".hold-overlay").innerText.split("\\n")[0]'), 'Release to send · Slide up to cancel');
    await shot('desktop-holding-dark.png');
    const said = '(document.body.innerText.match(/Android voice fixture transcript/g)||[]).length';
    const before = await js<number>(said);
    await release();
    // The transcript appears in the conversation as the person's message.
    await wait(`${said} > ${before}`);
    // It scrolls into view even when the reader was above the latest messages.
    await wait('(() => { const mine = Array.from(document.querySelectorAll(\'[aria-label="Your message"]\')).filter(x => x.innerText.includes("Android voice fixture transcript")).pop(); const box = mine?.getBoundingClientRect(); return !!box && box.bottom <= innerHeight && box.top >= 0; })()');
    assert.deepEqual((await posts()).filter(path => /voice/.test(path)), ['/api/v1/conversation/voice-messages']);
    assert.equal(await js(`!!${bar} || !document.querySelector("textarea")?.value`), true);
    await shot('desktop-voice-sent-dark.png');
    await wait('!document.querySelector(".is-recording")');
    for (const [mode, title] of [['missing', 'No microphone was found'], ['busy', 'The microphone could not start']]) {
      await wait(`!!${bar} && !${bar}.disabled`);
      await js(`window.__voiceMode=${JSON.stringify(mode)}`);
      await hold();
      await wait(`document.body.innerText.includes(${JSON.stringify(title)})`);
      await release();
    }
    await js('window.MediaRecorder=undefined');
    await hold();
    await wait('document.body.innerText.includes("Voice input is unavailable here")');
    await release();
    assert.equal(await js('Array.from(document.querySelectorAll("button")).some(x=>x.innerText==="Open Settings")'), false);
    await js('window.MediaRecorder=window.__recorder;window.__voiceMode="pending"');
    const requests = await js<number>('window.__voiceRequests');
    await hold();
    await wait('document.body.innerText.includes("Waiting for microphone")');
    assert.equal(await js('window.__voiceRequests'), requests + 1);
    await js('window.dispatchEvent(new KeyboardEvent("keydown",{key:"Escape",bubbles:true}))');
    await wait('!document.body.innerText.includes("Waiting for microphone")');
    let stopped = await js<number>('window.__voiceStopped');
    await js('window.__resolveVoice()');
    await wait(`window.__voiceStopped>${stopped}`);
    assert.equal(await js('!!document.querySelector(".is-recording")'), false);
    // Releasing before the microphone starts cancels the request; the late stream is stopped.
    await hold();
    await wait('document.body.innerText.includes("Waiting for microphone")');
    await release();
    stopped = await js<number>('window.__voiceStopped');
    await js('window.__resolveVoice()');
    await wait(`window.__voiceStopped>${stopped} && !document.body.innerText.includes("Waiting for microphone")`);
    // A new conversation is created from the transcript, as on iOS.
    await js('window.__voiceMode="success";window.__posts=[];history.pushState(null,"","/app/tasks/new");dispatchEvent(new PopStateEvent("popstate"))');
    await wait(`!!${bar}`);
    await hold();
    await wait('!!document.querySelector(".message-composer.is-recording")');
    await release();
    await wait('/^\\/app\\/tasks\\/[0-9a-f-]{36}$/.test(location.pathname)');
    const taskPosts = await posts();
    assert.ok(taskPosts.includes('/api/v1/voice/transcriptions') && taskPosts.includes('/api/v1/tasks'), taskPosts.join(','));
    // In a task conversation the transcript is sent as the next message.
    await js('window.__posts=[]');
    // The new conversation's first reply holds the composer until it settles.
    let started = false;
    for (let i = 0; i < 40 && !started; i++) {
      await hold();
      await delay(200);
      started = await js<boolean>('!!document.querySelector(".message-composer.is-recording")');
      if (!started) { await release(); await delay(300); }
    }
    assert.ok(started, await js<string>(`JSON.stringify({path:location.pathname,disabled:${bar}?.disabled,notice:document.querySelector(".notice")?.innerText})`));
    await release();
    await wait('window.__posts.some(path=>/\\/api\\/v1\\/tasks\\/[^/]+\\/messages$/.test(path))');
    assert.equal(await js<string[]>('window.__posts.filter(path=>/voice/.test(path))').then(list => list.join(',')), '/api/v1/voice/transcriptions');
    await shot('desktop-task-voice-dark.png');
    await js('history.pushState(null,"","/app/");dispatchEvent(new PopStateEvent("popstate"))');
    await wait(`!!${bar}`);
    // Native restrictions get accurate guidance and no misleading retry control.
    microphoneStatus = 'restricted';
    await js('window.__voiceMode="denied"');
    await hold();
    await wait('document.body.innerText.includes("device administrator")');
    await release();
    assert.equal(await js('Array.from(document.querySelectorAll("button")).some(x=>x.innerText==="Try microphone again")'), false);
    window.setMinimumSize(320, 400);
    window.setContentSize(390, 844);
    await delay(100);
    assert.equal(await js('document.documentElement.scrollWidth>innerWidth'), false);
    await shot('desktop-restricted-mobile-dark.png');
    success = true;
    console.log('Voice hold UI passed: actual preload IPC, denied/settings failure/recheck, Main Chat sends a released hold as a voice message, new task and task conversation send the transcript, missing/busy/unsupported, Escape/early release, late stream cleanup and light/dark.');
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
