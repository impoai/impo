/** Real Electron renderer; all account data and messages use the local fixture. */
import { app, BrowserWindow, nativeTheme } from 'electron';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

process.env.IMPO_DESKTOP_DEV_URL ||= 'http://127.0.0.1:5189/app/';
process.env.IMPO_DESKTOP_API_ORIGIN ||= 'http://127.0.0.1:3050';
const timeout = setTimeout(() => app.exit(1), 90_000);
app.on('window-all-closed', () => {});

async function main() {
  const profile = await mkdtemp(join(tmpdir(), 'impo-chat-days-'));
  app.setPath('appData', profile);
  app.setPath('userData', profile);
  require('../src/main');
  const output = resolve(__dirname, '../../../../.local/chat-days');
  await mkdir(output, { recursive: true });
  let window: BrowserWindow | undefined;
  let success = false;
  const checks: Record<string, unknown> = {};
  try {
    await app.whenReady();
    for (let i = 0; i < 100; i++) {
      window = BrowserWindow.getAllWindows()[0];
      if (window && !window.webContents.isLoading()) break;
      await delay(50);
    }
    assert.ok(window);
    window.setContentSize(1280, 900);
    const js = async <T = unknown>(script: string): Promise<T> => { try { return await window!.webContents.executeJavaScript(script); } catch (error) { console.error("Renderer script failed:", script); throw error; } };
    const wait = async (condition: string) => {
      for (let i = 0; i < 160; i++) { if (await js(condition)) return; await delay(50); }
      throw new Error(`UI did not reach: ${condition}`);
    };
    const click = async (label: string) => {
      const find = `Array.from(document.querySelectorAll('button,a')).find(x => x.checkVisibility() && (x.getAttribute('aria-label') || x.innerText.trim()) === ${JSON.stringify(label)})`;
      await wait(`!!(${find})`);
      await window!.webContents.executeJavaScript(`(${find}).click()`, true);
    };
    const shot = async (name: string) => {
      await delay(150);
      await writeFile(join(output, `${name}.png`), (await window!.webContents.capturePage()).toPNG());
    };
    const timeOnly = String.raw`/^\d{1,2}:\d{2}( [AP]M)?$/`;
    const anyLabel = String.raw`/^([A-Z][a-z]+day |\d{1,2}\/\d{1,2}(\/\d{4})? )?\d{1,2}:\d{2}( [AP]M)?$/`;
    const labelTexts = `Array.from(document.querySelectorAll(".time-label")).map(x=>x.textContent)`;
    const top = async () => {
      await js(`document.querySelector('[data-virtuoso-scroller]').scrollTop=0`);
      await delay(200);
    };
    await wait('document.querySelectorAll("[data-message-id]").length > 0');
    await top();
    await wait(`${anyLabel}.test(document.querySelector(".time-label")?.textContent || "")`);
    const first = await js<{ id: string; y: number; count: number }>(`(() => {
      const a=document.querySelector('[data-message-id]');window.__anchor=a;
      return {id:a.dataset.messageId,y:a.getBoundingClientRect().top,count:Number(document.querySelector('.virtual-history').dataset.loadedMessages)};
    })()`);
    await shot('electron-main-light');
    // Start the older request, then submit while it is delayed: appends must not win the anchor.
    await click('Load earlier messages');
    await js(`(() => {const t=document.querySelector('textarea');Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set.call(t,'Time label concurrent reply');t.dispatchEvent(new Event('input',{bubbles:true}));})()`);
    await click('Send message');
    await wait(`Number(document.querySelector('.virtual-history').dataset.loadedMessages) >= ${first.count + 52}`);
    await delay(400);
    const anchored = await js<{ y: number; sameNode: boolean; header: boolean; unread: string; top: number }>(`(() => {
      const a=document.querySelector('[data-message-id="${first.id}"]');return {y:a.getBoundingClientRect().top,sameNode:a===window.__anchor,header:!!a.parentElement.querySelector('.time-label'),unread:document.querySelector('.history-jump')?.textContent,top:document.querySelector('[data-virtuoso-scroller]').scrollTop};
    })()`);
    checks.sameDayPrepend = { before: first, after: anchored };
    assert.ok(Math.abs(first.y - anchored.y) <= 2, `Message body moved ${anchored.y-first.y}px`);
    assert.equal(anchored.sameNode, true);
    assert.match(anchored.unread, /1 new message/);
    assert.ok(anchored.top > 1000, 'Reader stayed in loaded history, away from live reply');
    await shot('electron-prepend-light');
    await top();
    const boundary = await js<{id:string;y:number;label:boolean}>(`(()=>{const a=document.querySelector('[data-message-id]');return {id:a.dataset.messageId,y:a.getBoundingClientRect().top,label:!!a.parentElement.querySelector('.time-label')}})()`);
    await click('Load earlier messages');
    await wait(`!Array.from(document.querySelectorAll('button')).some(x=>x.textContent==='Load earlier messages')`);
    await delay(300);
    const boundaryAfter = await js<{y:number;label:boolean}>(`(()=>{const a=document.querySelector('[data-message-id="${boundary.id}"]');return {y:a.getBoundingClientRect().top,label:!!a.parentElement.querySelector('.time-label')}})()`);
    checks.boundaryPrepend = {before:boundary,after:boundaryAfter};
    assert.ok(Math.abs(boundaryAfter.y - boundary.y) <= 2);
    await top();
    const oldLabel = await js<string>('document.querySelector(".time-label")?.textContent');
    assert.match(oldLabel, /^[A-Z][a-z]+day \d{1,2}:\d{2}( [AP]M)?$/);
    checks.oldLabel = oldLabel;
    nativeTheme.themeSource = 'dark';
    await shot('electron-main-dark');
    // The same renderer handles task and Gadget history.
    await click('Conversations');
    await wait('!!document.querySelector(\'a[href^="/app/tasks/"]:not([href="/app/tasks/new"])\')');
    await js(`document.querySelector('a[href^="/app/tasks/"]:not([href="/app/tasks/new"])').click()`);
    await wait('document.querySelectorAll(".time-label").length >= 3');
    const taskLabels = await js<string[]>(labelTexts);
    checks.taskLabels = taskLabels;
    assert.ok(taskLabels.some(x => x.startsWith('Yesterday ')));
    assert.equal(await js(`${labelTexts}.every(x=>${anyLabel}.test(x))`), true);
    assert.equal(await js(`${labelTexts}.some(x=>${timeOnly}.test(x))`), true);
    assert.equal(await js('document.querySelectorAll(".time-label:not([role=heading])").length'), 0);
    // A corrected date before an undated row must update the following unchanged row.
    await js(`(async()=>{
      const path='/api/v1/tasks/'+location.pathname.split('/').at(-1)+'/conversation';
      const history=await (await fetch(path+'?afterSequence=0',{headers:{Authorization:'Bearer instant-dev-alice'}})).json();
      const changed={...history.messages[2],createdAt:history.messages[0].createdAt};
      window.__correctedTarget=history.messages[4].id;
      window.__correctedNode=document.querySelector('[data-message-id="'+window.__correctedTarget+'"]');
      window.__historyFetch=window.fetch;
      window.fetch=async(...args)=>String(args[0]).startsWith(path+'?')?Response.json({...history,messages:[changed],hasMore:false}):window.__historyFetch(...args);
      window.dispatchEvent(new Event('online'));
    })()`);
    await wait(`(document.querySelector('[data-message-id="'+window.__correctedTarget+'"]').parentElement.querySelector('.time-label')?.textContent || '').startsWith('Yesterday ')`);
    assert.equal(await js(`document.querySelector('[data-message-id="'+window.__correctedTarget+'"]')===window.__correctedNode`), true);
    await js('void(window.fetch=window.__historyFetch)');
    checks.nonAdjacentCorrection=true;
    await click('Gadgets');
    await wait(`document.querySelector('h1')?.textContent === 'Gadgets' && document.querySelector('.gadget-card')?.textContent.includes('Desk companion')`);
    await js(`Array.from(document.querySelectorAll('.gadget-card button')).find(x=>x.textContent.includes('Open gadget')).click()`);
    await wait('document.querySelectorAll(".time-label").length >= 3');
    checks.gadgetLabels = await js(labelTexts);
    await top();
    await shot('electron-gadget-dark');
    // A foreground clock adjustment arms the real midnight timer; it changes labels without replacing message DOM.
    await js(`window.__calendarNode=document.querySelector('[data-message-id]');window.__nativeDate=Date;window.__clockOffset=0;window.Date=class extends window.__nativeDate{constructor(...a){super(...(a.length?a:[window.__nativeDate.now()+window.__clockOffset]))}static now(){return window.__nativeDate.now()+window.__clockOffset}};window.__clockOffset=new window.__nativeDate(new window.__nativeDate().getFullYear(),new window.__nativeDate().getMonth(),new window.__nativeDate().getDate()+1).getTime()-window.__nativeDate.now()-250;window.dispatchEvent(new Event('focus'));`);
    await wait(`!${labelTexts}.some(x=>${timeOnly}.test(x))`);
    assert.equal(await js('window.__calendarNode===document.querySelector("[data-message-id]")'), true);
    checks.foregroundCalendar = await js(labelTexts);
    await js(`window.Date=window.__nativeDate;window.dispatchEvent(new Event('focus'))`);
    await wait(`${labelTexts}.some(x=>${timeOnly}.test(x))`);
    const localLabels = await js<string>(`${labelTexts}.join("|")`);
    // Chromium timezone emulation exercises actual Date/Intl zone conversion, scoped to this test window.
    window.webContents.debugger.attach('1.3');
    await window.webContents.debugger.sendCommand('Emulation.setTimezoneOverride', {timezoneId:'UTC'});
    await js(`window.dispatchEvent(new Event('focus'))`);
    if (new Date().getTimezoneOffset() !== 0) await wait(`${labelTexts}.join("|") !== ${JSON.stringify(localLabels)}`);
    checks.timeZoneLabels = await js('Array.from(document.querySelectorAll(".time-label time")).map(x=>({at:x.dateTime,label:x.textContent}))');
    assert.equal(await js('window.__calendarNode===document.querySelector("[data-message-id]")'), true);
    await window.webContents.debugger.sendCommand('Emulation.setTimezoneOverride', {timezoneId:''});
    window.webContents.debugger.detach();
    await js(`window.dispatchEvent(new Event('focus'))`);
    window.setMinimumSize(320, 400);
    window.setContentSize(360, 780);
    await delay(150);
    assert.equal(await js('document.documentElement.scrollWidth > innerWidth'), false);
    await shot('electron-gadget-narrow-dark');
    nativeTheme.themeSource='light';
    window.setContentSize(320, 700);
    await delay(150);
    assert.equal(await js('document.documentElement.scrollWidth > innerWidth'), false);
    await shot('electron-gadget-narrow-light');
    checks.passed=true;
    await writeFile(join(output, 'electron-receipt.json'), JSON.stringify(checks,null,2));
    console.log('Chat time labels passed: Main Chat, Conversations, Gadgets, anchored older pages/concurrent reply, unknown dates, foreground/timezone refresh and light/dark/narrow.');
    success = true;
  } finally {
    if (!success && window && !window.isDestroyed()) {
      await writeFile(join(output,'electron-failure.png'),(await window.webContents.capturePage()).toPNG());
      await writeFile(join(output,'electron-failure.json'),JSON.stringify(checks,null,2));
    }
    window?.destroy();
    await rm(profile, {recursive:true,force:true});
    clearTimeout(timeout);
  }
}
main().then(()=>app.exit(0)).catch(error=>{console.error(error);app.exit(1)});
