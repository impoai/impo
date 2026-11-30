import assert from 'node:assert/strict';
import type { BrowserWindow } from 'electron';
import { setTimeout as delay } from 'node:timers/promises';

export async function checkComposer(window: BrowserWindow, waitFor: (condition: string) => Promise<void>) {
  const page = window.webContents;
  const checkLayout = async () => {
    const geometry = await page.executeJavaScript(`(() => {
      const composer = document.querySelector('.message-composer'), input = composer.querySelector('textarea');
      // The camera button is hidden at phone width (docs/composer.md); only rendered controls share the row.
      const controls = [...composer.querySelectorAll('button,textarea')].filter(e => e.getClientRects().length).map(e => e.getBoundingClientRect());
      return { height: composer.getBoundingClientRect().height, radius: getComputedStyle(composer).borderRadius,
        lineHeight: getComputedStyle(input).lineHeight, sameRow: controls.every(e => e.top === controls[0].top && e.height >= 44),
        overflow: document.documentElement.scrollWidth > innerWidth };
    })()`);
    assert.deepEqual(geometry, { height: 62, radius: '22px', lineHeight: '24px', sameRow: true, overflow: false });
  };
  await checkLayout();
  const originalSize = window.getSize(), originalMinimum = window.getMinimumSize();
  try {
    window.setMinimumSize(320, 600);
    window.setSize(390, 844);
    await delay(100);
    await checkLayout();
  } finally {
    window.setMinimumSize(originalMinimum[0]!, originalMinimum[1]!);
    window.setSize(originalSize[0]!, originalSize[1]!);
  }
  const shortcutChecks = await page.executeJavaScript(`(() => {
    const input = document.querySelector('.message-composer textarea');
    const button = document.querySelector('[aria-label="Attach"]');
    const press = (target, options = {}) => {
      const event = new KeyboardEvent('keydown', {key: '/', bubbles: true, cancelable: true, ...options});
      target.dispatchEvent(event);
      return event.defaultPrevented;
    };
    button.focus();
    const focused = press(button) && document.activeElement === input && input.value === '';
    const literalSlash = !press(input) && document.activeElement === input;
    const ignored = [{ctrlKey:true}, {metaKey:true}, {altKey:true}, {isComposing:true}, {keyCode:229}, {key:'?'}].every(options => {
      button.focus(); return !press(button, options) && document.activeElement === button;
    });
    const field = document.createElement('input'); document.body.append(field); field.focus();
    const otherField = !press(field) && document.activeElement === field; field.remove();
    const editor = document.createElement('div'); editor.contentEditable = 'true'; document.body.append(editor); editor.focus();
    const richText = !press(editor) && document.activeElement === editor; editor.remove();
    const modal = document.createElement('dialog'); modal.setAttribute('aria-modal', 'true'); document.body.append(modal);
    button.focus();
    const closedDialog = press(button) && document.activeElement === input;
    modal.showModal();
    const dialog = !press(modal) && document.activeElement !== input; modal.close(); modal.remove();
    button.focus(); press(button);
    return {focused, literalSlash, ignored, otherField, richText, closedDialog, dialog};
  })()`);
  assert.deepEqual(shortcutChecks, {focused: true, literalSlash: true, ignored: true, otherField: true, richText: true, closedDialog: true, dialog: true});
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
    await checkLayout();
  } finally {
    page.session.webRequest.onBeforeRequest(null);
  }
}
