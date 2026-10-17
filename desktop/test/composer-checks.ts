import assert from 'node:assert/strict';
import type { BrowserWindow } from 'electron';
import { setTimeout as delay } from 'node:timers/promises';

export async function checkComposer(window: BrowserWindow, waitFor: (condition: string) => Promise<void>) {
  const page = window.webContents;
  const geometry = await page.executeJavaScript(`(() => {
    const composer = document.querySelector('.message-composer'), input = composer.querySelector('textarea');
    return { height: composer.getBoundingClientRect().height, radius: getComputedStyle(composer).borderRadius, lineHeight: getComputedStyle(input).lineHeight };
  })()`);
  assert.deepEqual(geometry, { height: 116, radius: '24px', lineHeight: '24px' });
  await page.executeJavaScript('document.querySelector("textarea").focus()');
  await page.insertText('Composer regression first line\nSecond line\nThird line');
  page.sendInputEvent({ type: 'keyDown', keyCode: 'Return', modifiers: ['shift'] });
  page.sendInputEvent({ type: 'char', keyCode: '\r', modifiers: ['shift'] });
  page.sendInputEvent({ type: 'keyUp', keyCode: 'Return', modifiers: ['shift'] });
  await delay(50);
  const draft = await page.executeJavaScript('document.querySelector("textarea").value');
  assert.equal(draft, 'Composer regression first line\nSecond line\nThird line\n');
  assert.ok(await page.executeJavaScript('document.querySelector("textarea").offsetHeight > 50'));

  // Exercise file paste through the editor without changing the system clipboard.
  await page.executeJavaScript(`(() => {
    const clipboardData = new DataTransfer();
    clipboardData.items.add(new File(['Synthetic attachment'], 'composer-check.txt', {type: 'text/plain'}));
    document.querySelector('textarea').dispatchEvent(new ClipboardEvent('paste', {clipboardData, bubbles: true, cancelable: true}));
  })()`);
  await waitFor('document.querySelector(".composer-attachments")?.innerText.includes("File uploads are unavailable")');
  assert.equal(await page.executeJavaScript('document.querySelector(\'[aria-label="Send message"]\').getAttribute("aria-disabled")'), 'true');
  assert.equal(await page.executeJavaScript('document.querySelector("textarea").value'), draft);
  await page.executeJavaScript('document.querySelector(\'[aria-label="Remove composer-check.txt"]\').click()');
  await waitFor('!document.querySelector(".composer-attachments")');
  let posts = 0;
  page.session.webRequest.onBeforeRequest({ urls: ['<all_urls>'] }, (details, reply) => {
    const message = details.method === 'POST' && new URL(details.url).pathname.endsWith('/messages');
    if (message) posts++;
    reply({ cancel: message && posts === 1 });
  });
  try {
    await page.executeJavaScript(`(() => {
      const input = document.querySelector('textarea');
      input.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter', isComposing: true, bubbles: true, cancelable: true}));
      input.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter', keyCode: 229, bubbles: true, cancelable: true}));
    })()`);
    await delay(50);
    assert.equal(posts, 0, 'IME confirmation must not send a message');
    await page.executeJavaScript('document.querySelector(\'[aria-label="Send message"]\').click()');
    await waitFor('document.body.innerText.includes("Couldn’t confirm your message")');
    assert.equal(await page.executeJavaScript('document.querySelector("textarea").value'), draft);
    await page.executeJavaScript('Array.from(document.querySelectorAll("button")).find(b => b.innerText.trim() === "Retry").click()');
    await waitFor('document.querySelector("textarea")?.value === "" && !document.querySelector(".composer-attachments") && !document.body.innerText.includes("Couldn’t confirm your message")');
    assert.equal(posts, 2, 'Explicit retry uses the retained message');
  } finally {
    page.session.webRequest.onBeforeRequest(null);
  }
}
