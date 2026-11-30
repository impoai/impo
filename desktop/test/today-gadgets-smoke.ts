/** Isolated Electron UI acceptance with synthetic account and microphone data. */
import { app, BrowserWindow } from 'electron';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

process.env.IMPO_DESKTOP_DEV_URL ||= 'http://127.0.0.1:5189/app/gadgets';
process.env.IMPO_DESKTOP_API_ORIGIN ||= 'http://127.0.0.1:3047';
const timeout = setTimeout(() => app.exit(1), 75_000);
app.on('window-all-closed', () => {});

async function main() {
  const profile = await mkdtemp(join(tmpdir(), 'impo-today-gadgets-'));
  // Main derives the development userData path from appData before taking its instance lock.
  app.setPath('appData', profile);
  app.setPath('userData', profile);
  console.log('Starting isolated Today/Gadgets UI fixture');
  require('../src/main');
  console.log('Desktop main loaded');
  const output = resolve(__dirname, '../../../../.local/today-ui');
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
    window.webContents.on('console-message', details => {
      if (details.level === 'error') console.error('Renderer:', details.message);
    });
    const js = <T = unknown>(script: string): Promise<T> => window!.webContents.executeJavaScript(script);
    const wait = async (condition: string) => {
      for (let i = 0; i < 100; i++) { if (await js(condition)) return; await delay(50); }
      throw new Error(`UI did not reach: ${condition}`);
    };
    const click = async (label: string) => {
      const find = `Array.from(document.querySelectorAll('button,a,[role="tab"]')).find(x => x.checkVisibility() && (x.getAttribute('aria-label') || x.querySelector('.row-title')?.textContent.trim() || x.innerText.trim()).replace(/^.+ · (?=Settings$)/, '') === ${JSON.stringify(label)})`;
      await wait(`!!(${find})`);
      await window!.webContents.executeJavaScript(`(${find}).click()`, true);
    };
    const shot = async (name: string) => {
      await delay(300);
      await js('new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)))');
      await writeFile(join(output, name), (await window!.webContents.capturePage()).toPNG());
    };
    await wait('document.querySelector("h1")?.textContent === "Gadgets"');
    await click('Moments');
    await wait('document.querySelector("h1")?.textContent === "Moments"');
    assert.equal(await js('location.pathname'), '/app/feed');
    // Today preferences open the Today panel of the Settings page; history returns to Today.
    await click('Moments preferences');
    await wait('location.pathname === "/app/settings" && location.hash === "#feed" && !!document.querySelector(\'[aria-labelledby="settings-feed-title"]\')?.checkVisibility()');
    assert.equal(await js('document.querySelector("#settings-feed-title")?.textContent'), 'Moments');
    window.webContents.navigationHistory.goBack();
    await wait('location.pathname === "/app/feed" && document.querySelector("h1")?.textContent === "Moments"');
    await click('Gadgets');
    // Gadgets follow the component study: a featured card, study rows and in-page detail, rename and removal views.
    const connected = '.status:not(.attention)';
    const clickRow = (title: string) => js(`Array.from(document.querySelectorAll(".row")).find(x=>x.checkVisibility() && x.querySelector(".row-title")?.textContent === ${JSON.stringify(title)}).click()`);
    await wait(`document.querySelector(".gadget-card ${connected}")?.textContent === "Connected"`);
    const row = (name: string) => `Array.from(document.querySelectorAll("li")).find(x=>x.textContent.includes(${JSON.stringify(name)}))?.textContent ?? ""`;
    assert.match(await js<string>(row('Desk companion')), /Impo Desk · Official · Dev/);
    assert.match(await js<string>(row('Kitchen companion')), /Kitchen Timer · Custom/);
    assert.match(await js<string>(row('Workshop prototype')), /Custom · Not set up/);
    assert.doesNotMatch(await js<string>(row('Workshop prototype')), /developer platform/);
    await window.webContents.executeJavaScript('Array.from(document.querySelectorAll("li")).find(x=>x.textContent.includes("Workshop prototype")).querySelector("button").click()', true);
    await wait('document.querySelector("h1")?.textContent === "Workshop prototype"');
    await click('Device');
    await wait('!!document.querySelector(\'[data-testid="gadget-setup-hint"]\')');
    assert.equal(await js('document.querySelector(\'[data-testid="gadget-setup-hint"]\').textContent'), 'Describe this gadget on the Impo developer platform to give the agent its instructions.');
    assert.equal(await js('document.querySelector(\'[data-testid="gadget-setup-hint"] a\').href'), 'https://impo.ai/developers/');
    window.webContents.navigationHistory.goBack();
    await wait('!location.search && document.querySelector("h1")?.textContent === "Workshop prototype"');
    window.webContents.navigationHistory.goBack();
    await wait('document.querySelector("h1")?.textContent === "Gadgets"');
    await window.webContents.executeJavaScript('Array.from(document.querySelectorAll("li")).find(x=>x.textContent.includes("Desk companion")).querySelector("button").click()', true);
    await wait('document.querySelector("h1")?.textContent === "Desk companion"');
    assert.ok(await js<boolean>(`document.querySelector(".gadget-chat-bar ${connected}").getBoundingClientRect().width < 150`));
    await click('Refresh gadget');
    await click('Device');
    await wait(`!!document.querySelector('[aria-label="Device"][role="tabpanel"] ${connected}')`);
    window.webContents.navigationHistory.goBack();
    await wait('!location.search && document.querySelector("h1")?.textContent === "Desk companion"');
    window.webContents.navigationHistory.goBack();
    await wait('document.querySelector("h1")?.textContent === "Gadgets"');
    window.webContents.navigationHistory.goForward();
    await wait('document.querySelector("h1")?.textContent === "Desk companion"');
    await click('Device');
    await wait('!!document.querySelector("#gadget-device")');
    await clickRow('Rename gadget');
    await wait('location.search === "?view=edit" && !!document.querySelector(".page input")');
    assert.equal(await js('document.querySelector(".page input").value'), 'Desk companion');
    await click('Cancel');
    await wait('location.search === "?view=device"');
    await click('Remove gadget');
    await wait('location.search === "?view=remove" && !!document.querySelector(".gadget-confirmation")');
    assert.match(await js<string>('document.querySelector(".gadget-confirmation").textContent'), /conversation is kept/);
    const confirmRect = await js<{ center: number; column: number; width: number }>('(() => {const r=document.querySelector(".gadget-confirmation").getBoundingClientRect(), c=document.querySelector(".gadget-confirmation").parentElement.getBoundingClientRect();return {center:r.x+r.width/2,column:c.x+c.width/2,width:r.width}})()');
    assert.ok(Math.abs(confirmRect.center - confirmRect.column) < 2 && confirmRect.width <= 470);
    await shot('electron-gadget-remove.png');
    await click('Cancel');
    await wait('location.search === "?view=device"');
    await click('Conversation');
    await wait('!location.search && !!document.querySelector("#gadget-conversation")');
    await shot('electron-gadget-light.png');
    // Media APIs are synthetic only in this isolated fixture window. No OS grant or recording occurs.
    await js(`(() => {
      if(location.hostname !== '127.0.0.1')throw Error('Fixture only');
      navigator.mediaDevices.getUserMedia=async()=>({getTracks:()=>[{stop(){window.__voiceStopped=true}}]});
      window.MediaRecorder=class {static isTypeSupported(){return true}constructor(stream){this.stream=stream;this.state='inactive'}start(){this.state='recording'}stop(){this.state='inactive';this.ondataavailable?.({data:new Blob(['IMPO_ANDROID_FIXTURE_VOICE'],{type:'audio/webm'})});this.onstop?.()}};
    })()`);
    for (const appearance of ['Light', 'Dark']) {
      // The Appearance panel of the Settings page sets the theme for this computer.
      await click('Settings'); await click('Appearance'); await click(appearance);
      await wait(`document.querySelector('[aria-labelledby="settings-theme-label"] [aria-pressed="true"]')?.textContent.trim() === ${JSON.stringify(appearance)}`);
      assert.equal(await js('document.documentElement.style.colorScheme'), appearance.toLowerCase());
      // Back leaves the Appearance panel for the index, then Settings for the conversation.
      for (let i = 0; i < 4 && await js('location.pathname === "/app/settings"'); i++) { await click('Back'); await delay(100); }
      await wait('!!document.querySelector("textarea, [data-hold-bar]")');
      // Hold to talk: Space held on the focused voice bar (docs/composer.md).
      if (!await js('!!document.querySelector("[data-hold-bar]")')) await click('Switch to voice');
      const space = (type: string) => js(`(() => {const bar=document.querySelector("[data-hold-bar]");bar.focus();bar.dispatchEvent(new KeyboardEvent(${JSON.stringify(type)},{key:" ",bubbles:true}))})()`);
      await wait('!!document.querySelector("[data-hold-bar]") && !document.querySelector("[data-hold-bar]").disabled');
      await js('window.__voiceStopped=false');
      await space('keydown');
      // The words fade to the recording ink with the button's color transition.
      await wait('!!document.querySelector(".message-composer.is-recording") && getComputedStyle(document.querySelector(".composer-hold")).color === "rgb(255, 255, 255)"');
      const visual = await js<{ gradient: string; inner: string; ink: string; hint: string }>(`(() => {const composer=document.querySelector('.message-composer');return {gradient:getComputedStyle(composer).backgroundImage,inner:getComputedStyle(composer.firstElementChild).backgroundColor,ink:getComputedStyle(document.querySelector('.composer-hold')).color,hint:document.querySelector('.hold-overlay').innerText.split('\\n')[0]}})()`);
      assert.match(visual.gradient, /linear-gradient/);
      assert.match(visual.gradient, appearance === 'Light' ? /rgb\(5, 104, 207\)/ : /rgb\(18, 63, 120\)/);
      assert.equal(visual.inner, 'rgba(0, 0, 0, 0)');
      assert.equal(visual.ink, 'rgb(255, 255, 255)');
      assert.equal(visual.hint, 'Release to send · Slide up to cancel');
      await shot(`electron-recording-${appearance.toLowerCase()}.png`);
      await space('keyup');
      await wait('!document.querySelector(".is-recording") && window.__voiceStopped === true');
      assert.equal(await js('window.__voiceStopped'), true);
    }
    window.setMinimumSize(320, 400);
    window.setContentSize(390, 844);
    await delay(100);
    assert.equal(await js('document.documentElement.scrollWidth > innerWidth'), false);
    const dock = await js<{ label: string; text: string }[]>('Array.from(document.querySelectorAll(".mobile-dock a")).map(x=>({label:x.getAttribute("aria-label"),text:x.textContent}))');
    assert.ok(dock.some(x => x.label === 'Moments'));
    assert.ok(dock.every(x => !x.text));
    await shot('electron-gadget-mobile-dark.png');
    console.log('Today/Gadgets Electron UI passed: names, connection status, in-page rename and removal, history navigation, icon-only mobile nav and synthetic recording in both appearances.');
    success = true;
  } catch (error) {
    console.error(error);
    throw error;
  } finally {
    if (!success && window && !window.isDestroyed()) await writeFile(join(output, 'electron-focused-failure.png'), (await window.webContents.capturePage()).toPNG());
    window?.destroy();
    await rm(profile, { recursive: true, force: true });
    clearTimeout(timeout);
  }
}
main().then(() => app.exit(0)).catch(error => { console.error(error); app.exit(1); });
