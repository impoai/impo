import { EventEmitter } from 'node:events';
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { installWindowRecovery, type WindowFailure } from '../src/window-recovery';

function fixture() {
  const window = Object.assign(new EventEmitter(), { webContents: new EventEmitter(), isDestroyed: () => false });
  let quitting = false, paused = 0, reloaded = 0, failures = 0;
  const prompts: { kind: WindowFailure; signal: AbortSignal; resolve(value: 'reload' | 'dismiss'): void }[] = [];
  const dispose = installWindowRecovery(window, {
    isQuitting: () => quitting, pause: () => { paused++; }, delayMs: 10,
    prompt: (kind, signal) => new Promise(resolve => { prompts.push({ kind, signal, resolve }); }),
    reload: () => { reloaded++; }, failed: () => { failures++; },
  });
  return { window, prompts, dispose, quit: () => { quitting = true; }, counts: () => ({ paused, reloaded, failures }) };
}

test('crashes pause control and coalesce prompts; reload needs a user choice', async () => {
  const f = fixture();
  f.window.webContents.emit('render-process-gone', {}, { reason: 'crashed' });
  f.window.webContents.emit('render-process-gone', {}, { reason: 'oom' });
  assert.equal(f.prompts.length, 1);
  assert.equal(f.counts().paused, 2);
  assert.equal(f.counts().reloaded, 0);
  f.prompts[0].resolve('reload'); await delay(0);
  assert.equal(f.counts().reloaded, 1); f.dispose();
});

test('normal renderer shutdown and app quit do not open recovery dialogs', () => {
  const f = fixture();
  for (const reason of ['clean-exit', 'killed']) f.window.webContents.emit('render-process-gone', {}, { reason });
  f.quit(); f.window.webContents.emit('preload-error');
  assert.equal(f.prompts.length, 0); f.dispose();
});

test('short stalls recover without a prompt or reload', async () => {
  const f = fixture(); f.window.emit('unresponsive'); f.window.emit('responsive');
  await delay(20); assert.equal(f.prompts.length, 0); assert.equal(f.counts().reloaded, 0); f.dispose();
});

test('a recovered stall cancels its pending dialog and cannot discard a draft', async () => {
  const f = fixture(); f.window.emit('unresponsive'); await delay(20);
  assert.equal(f.prompts[0].kind, 'unresponsive');
  f.window.emit('responsive'); assert.equal(f.prompts[0].signal.aborted, true);
  f.prompts[0].resolve('reload'); await delay(0);
  assert.equal(f.counts().reloaded, 0); f.dispose();
});

test('startup failures offer recovery; dismiss and closing never reload', async () => {
  const f = fixture(); f.window.webContents.emit('preload-error');
  assert.equal(f.prompts[0].kind, 'startup'); f.prompts[0].resolve('dismiss'); await delay(0);
  f.window.webContents.emit('preload-error'); f.window.emit('closed');
  assert.equal(f.prompts[1].signal.aborted, true);
  f.prompts[1].resolve('reload'); await delay(0);
  assert.equal(f.counts().reloaded, 0);
  assert.equal(f.window.listenerCount('unresponsive'), 0);
});

test('a crash replaces a cancelled hang prompt before its promise settles', async () => {
  const f = fixture(); f.window.emit('unresponsive'); await delay(20);
  f.window.emit('responsive');
  f.window.webContents.emit('render-process-gone', {}, { reason: 'crashed' });
  assert.equal(f.prompts.length, 2);
  assert.equal(f.prompts[1].kind, 'crash');
  f.prompts[0].resolve('reload'); await delay(0);
  assert.equal(f.counts().reloaded, 0);
  f.prompts[1].resolve('reload'); await delay(0);
  assert.equal(f.counts().reloaded, 1); f.dispose();
});

test('closed cleanup does not access destroyed native window getters', () => {
  let destroyed = false;
  const contents = new EventEmitter();
  const window = Object.assign(new EventEmitter(), { isDestroyed: () => destroyed });
  Object.defineProperty(window, 'webContents', { get() {
    if (destroyed) throw new Error('Object has been destroyed');
    return contents;
  } });
  installWindowRecovery(window as typeof window & { webContents: EventEmitter }, {
    isQuitting: () => false, pause() {}, prompt: async () => 'dismiss', reload() {}, failed() {},
  });
  destroyed = true;
  assert.doesNotThrow(() => window.emit('closed'));
  assert.equal(contents.listenerCount('render-process-gone'), 0);
  assert.equal(contents.listenerCount('preload-error'), 0);
});
