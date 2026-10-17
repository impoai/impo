/** Synthetic Electron UI acceptance. No actual file, screen or input operations. */
import { app, BrowserWindow, dialog } from "electron";
import assert from "node:assert/strict";
import { mkdtempSync } from "node:fs";
import { mkdir, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { setTimeout as delay } from "node:timers/promises";

process.env.IMPO_DESKTOP_DEV_URL ||= "http://127.0.0.1:5187/app/";
process.env.IMPO_DESKTOP_API_ORIGIN ||= "http://127.0.0.1:3047";
const deadline = setTimeout(() => { console.error("Device recovery UI timed out"); app.exit(1); }, 90000);
async function main() {
  const directory = mkdtempSync(join(tmpdir(), "impo-device-recovery-"));
  const screenshots = resolve(__dirname, "../../../../.local/device-recoveries");
  require("../src/main");
  app.setPath("userData", directory);
  await mkdir(screenshots, { recursive: true });
  let window: BrowserWindow | undefined;
  let succeeded = false;
  const screenshot = async (name: string) => {
    window!.showInactive();
    for (let attempt = 0; ; attempt++) {
      await delay(200);
      try {
        await writeFile(join(screenshots, name), (await window!.webContents.capturePage()).toPNG());
        return;
      } catch (error) { if (attempt >= 2) throw error; }
    }
  };
  const fixture = async (input?: object) => {
    const response = await fetch(`${process.env.IMPO_DESKTOP_API_ORIGIN}/fixture/recoveries`, input ? {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(input),
    } : undefined);
    assert.equal(response.status, 200);
    return await response.json() as { calls: { action: string; body: { deviceId: string; clientMessageId: string } }[] };
  };
  const wait = async (condition: string) => {
    for (let count = 0; count < 100; count++) {
      if (window && !window.webContents.isLoading() && await window.webContents.executeJavaScript(condition)) return;
      await delay(100);
    }
    throw new Error(`UI did not reach ${condition}`);
  };
  const click = async (label: string) => {
    const selector = `Array.from(document.querySelectorAll('button,a,[role="switch"],[role="tab"]')).find(element =>
        element.checkVisibility() && (element.getAttribute('aria-label') || element.getAttribute('aria-labelledby')?.split(' ').map(id => document.getElementById(id)?.textContent).join(' ') || element.labels?.[0]?.textContent.trim() || element.textContent.trim()) === ${JSON.stringify(label)})`;
    await wait(`!!(${selector})`);
    await window!.webContents.executeJavaScript(`(${selector}).click()`);
  };
  try {
    await fixture({ mode: "ready" });
    await app.whenReady();
    for (let count = 0; count < 100 && !window; count++) { window = BrowserWindow.getAllWindows()[0]; await delay(100); }
    await wait("!!window.impoDesktop && !!document.querySelector('.device-request')");
    await wait("window.impoDesktop.state().then(state => state.connected)");
    const state = await window!.webContents.executeJavaScript("window.impoDesktop.state()");
    assert.ok(state.registeredDeviceId);
    assert.equal(state.deviceId, undefined);
    await fixture({ deviceId: state.registeredDeviceId });
    await window!.webContents.executeJavaScript("window.dispatchEvent(new Event('focus')); true");
    await wait("document.body.innerText.includes('Resume computer access in Settings')");
    await click("Computer access settings");
    await wait("!!document.querySelector('[aria-labelledby=\"settings-computer-title\"]')?.checkVisibility()");
    dialog.showMessageBox = (async () => ({ response: 1, checkboxChecked: false })) as typeof dialog.showMessageBox;
    dialog.showOpenDialog = (async () => ({ canceled: false, filePaths: [directory] })) as typeof dialog.showOpenDialog;
    await click("Resume computer access");
    await click("Files in chosen folders");
    await delay(100);
    await click("Choose a folder");
    await wait("window.impoDesktop.state().then(state => !!state.deviceId)");
    // Settings is a page: Back replaces the directly opened panel with the index, then leaves Settings.
    for (let i = 0; i < 4 && await window!.webContents.executeJavaScript("location.pathname === '/app/settings'"); i++) { await click("Back"); await delay(100); }
    await wait("Array.from(document.querySelectorAll('button')).some(button => button.textContent === 'Continue')");
    await fixture({ mode: "uncertain", deviceId: state.registeredDeviceId });
    await click("Continue");
    await wait("document.body.innerText.includes('Continue wasn’t confirmed')");
    await window!.loadURL(process.env.IMPO_DESKTOP_DEV_URL!);
    await wait("document.body.innerText.includes('Retry Continue')");
    await screenshot("desktop-unconfirmed.png");
    await click("Retry Continue");
    await wait("document.body.innerText.includes('Continue reading my meeting notes.')");
    const calls = (await fixture()).calls.filter((call) => call.action === "continue");
    assert.equal(calls.length, 2);
    assert.deepEqual(calls[0].body, calls[1].body);
    assert.equal(calls[0].body.deviceId, state.registeredDeviceId);
    await wait("document.body.innerText.includes('Hello Android')");
    await delay(3000);
    await window!.webContents.executeJavaScript("window.dispatchEvent(new Event('focus')); true");
    await wait("!document.querySelector('.device-request')");
    await screenshot("desktop-completed.png");
    console.log("Desktop recovery UI passed: original registration, settings, uncertain reload, same-key retry, chat continuation and completion.");

    await fixture({ mode: "accepted-lost", deviceId: state.registeredDeviceId });
    await window!.webContents.executeJavaScript("window.dispatchEvent(new Event('focus')); true");
    await click("Continue");
    await wait("document.body.innerText.includes('Continue wasn’t confirmed')");
    const lostAcceptanceId = (await fixture()).calls.find((call) => call.action === "continue")!.body.clientMessageId;
    await window!.webContents.executeJavaScript("window.dispatchEvent(new Event('focus')); true");
    await wait(`document.body.innerText.includes(${JSON.stringify(`Recovered lost acceptance in the same page. ${lostAcceptanceId}`)})`);
    assert.equal((await fixture()).calls.filter((call) => call.action === "continue").length, 1);
    await delay(3000);
    await window!.webContents.executeJavaScript("window.dispatchEvent(new Event('focus')); true");
    await wait("!document.querySelector('.device-request')");
    console.log("Desktop lost-acceptance observation passed: polling restored the submitted reply without reloading or another POST.");

    await fixture({ mode: "signal-lost", deviceId: state.registeredDeviceId });
    await window!.webContents.executeJavaScript("window.dispatchEvent(new Event('focus')); true");
    await click("Continue");
    await wait("document.body.innerText.includes('Continue wasn’t confirmed')");
    await window!.webContents.executeJavaScript("window.dispatchEvent(new Event('focus')); true");
    await wait("document.querySelector('.device-request')?.innerText.includes('Continuing…') && document.body.innerText.includes('Retry Continue')");
    await window!.loadURL(process.env.IMPO_DESKTOP_DEV_URL!);
    await wait("document.body.innerText.includes('Retry Continue')");
    await screenshot("desktop-running-unconfirmed.png");
    await click("Retry Continue");
    await wait("!document.body.innerText.includes('Retry Continue')");
    const retryCalls = (await fixture()).calls.filter((call) => call.action === "continue");
    assert.equal(retryCalls.length, 2);
    assert.deepEqual(retryCalls[0].body, retryCalls[1].body);
    console.log("Desktop unconfirmed running admission passed: running and reload preserve the same-key Retry Continue.");

    // A second device adds a turn while the reader remains on earlier messages.
    await window!.webContents.executeJavaScript(`(() => {
      const scroller = document.querySelector('[data-virtuoso-scroller]');
      scroller.scrollTop = scroller.scrollHeight / 2;
      scroller.dispatchEvent(new Event('scroll'));
    })()`);
    await wait("Array.from(document.querySelectorAll('button')).some(button => button.getAttribute('aria-label') === 'Latest messages')");
    const previousTop = await window!.webContents.executeJavaScript("document.querySelector('[data-virtuoso-scroller]').scrollTop");
    const incoming = await fetch(`${process.env.IMPO_DESKTOP_API_ORIGIN}/api/v1/conversation/messages`, {
      method: "POST", headers: { Authorization: "Bearer instant-dev-alice", "Content-Type": "application/json" },
      body: JSON.stringify({ clientMessageId: crypto.randomUUID(), text: "Synthetic message from another device." }),
    });
    assert.equal(incoming.status, 202);
    await window!.webContents.executeJavaScript("window.dispatchEvent(new Event('online')); true");
    await wait("document.body.innerText.includes('2 new messages below')");
    assert.ok(Math.abs(await window!.webContents.executeJavaScript("document.querySelector('[data-virtuoso-scroller]').scrollTop") - previousTop) < 2);
    await delay(700);
    assert.equal(await window!.webContents.executeJavaScript("document.body.innerText.includes('2 new messages below')"), true);
    await screenshot("desktop-new-messages.png");
    await click("2 new messages below");
    await wait("!document.body.innerText.includes('2 new messages below')");

    // Narrow Gadget actions remain reachable; canceling confirmation is read-only.
    window!.setMinimumSize(320, 400);
    window!.setContentSize(320, 700);
    await window!.webContents.executeJavaScript("document.querySelector('a[href=\"/app/gadgets\"]').click()");
    await wait("document.body.innerText.includes('Desk companion')");
    await window!.webContents.executeJavaScript("Array.from(document.querySelectorAll('li')).find(item => item.textContent.includes('Desk companion')).querySelector('button').click()");
    await click("Device");
    await wait("document.location.search === '?view=device' && document.body.innerText.includes('Remove gadget')");
    await window!.webContents.executeJavaScript("Array.from(document.querySelectorAll('.row')).find(row => row.querySelector('.row-title')?.textContent === 'Rename gadget').click()");
    await wait("document.location.search === '?view=edit' && !!document.querySelector('.page input')");
    await click("Cancel");
    await click("Remove gadget");
    await wait("!!document.querySelector('.gadget-confirmation')");
    assert.equal(await window!.webContents.executeJavaScript("document.documentElement.scrollWidth > innerWidth"), false);
    const confirmationFits = await window!.webContents.executeJavaScript(`Array.from(document.querySelectorAll('.gadget-confirmation button')).filter(button => button.checkVisibility()).every(button => {
      const rect = button.getBoundingClientRect(); return rect.left >= 0 && rect.right <= innerWidth && rect.bottom <= innerHeight;
    })`);
    assert.equal(confirmationFits, true);
    await delay(300);
    await screenshot("desktop-gadget-confirm-320.png");
    await click("Cancel");
    await wait("!!document.querySelector('#gadget-device')");
    // The device view is a page: its last action scrolls into view without horizontal overflow.
    const panelFits = await window!.webContents.executeJavaScript(`(() => {
      const panel = document.querySelector('#gadget-device');
      const last = panel.lastElementChild;
      last.scrollIntoView({ block: 'end' });
      const rect = last.getBoundingClientRect();
      return rect.bottom <= innerHeight + 1 && rect.right <= innerWidth && document.documentElement.scrollWidth <= innerWidth;
    })()`);
    assert.equal(panelFits, true);
    await screenshot("desktop-gadget-device-320.png");
    console.log("Desktop chat and Gadget UI passed: fresh-load history, exact unread count, jump, narrow actions, cancelable deletion confirmation and scrollable device details.");

    await fixture({ mode: "empty-history" });
    await window!.loadURL(process.env.IMPO_DESKTOP_DEV_URL!);
    await wait("document.body.innerText.includes('Picking up where you left off')");
    await screenshot("desktop-startup-hydrating.png");
    await wait("document.body.innerText.includes('Recovered after startup without reopening')");
    await delay(200);
    await screenshot("desktop-startup-recovered.png");
    console.log("Desktop startup hydration passed: successful blank history shows loading, then restores its reply without reopening.");
    succeeded = true;
  } catch (error) {
    console.error(error);
    if (window) {
      await screenshot("desktop-failure.png").catch(() => {});
      console.error(await window.webContents.executeJavaScript("document.body.innerText"));
      console.error(await window.webContents.executeJavaScript("Array.from(document.querySelectorAll('[role=\"switch\"],input')).map(element => element.outerHTML)"));
    }
    throw error;
  } finally {
    clearTimeout(deadline);
    await rm(directory, { recursive: true, force: true });
    app.exit(succeeded ? 0 : 1);
  }
}
void main().then(() => app.exit(0), (error) => { console.error(error); app.exit(1); });
