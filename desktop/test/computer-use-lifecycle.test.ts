import assert from 'node:assert/strict';
import { test } from 'node:test';
import { ComputerUseLifecycle, PermissionSettingsVisit } from '../src/computer-use-lifecycle';
import type { HelperStatus } from '../src/native/mac-helper';

function fixture() {
  let running = false, failed = false, recording = false, starts = 0, restarts = 0;
  let grant: HelperStatus = { screen: 'denied', accessibility: false, microphone: 'unknown' };
  const helper = {
    async ready() { starts++; running = !failed; return running; },
    async restart() { restarts++; running = !failed; return running; },
    async status() { return grant; },
    running: () => running,
    busy: () => false,
    failure: () => failed ? 'The system refused to launch the helper.' : '',
    failedToStart: () => failed,
  };
  return {
    helper, lifecycle: new ComputerUseLifecycle(helper, () => recording),
    setRecording(value: boolean) { recording = value; },
    setFailure(value: boolean) { failed = value; },
    setGrant(value: HelperStatus) { grant = value; },
    counts: () => ({ starts, restarts }),
  };
}

test('resuming screen access starts the permission owner without requesting grants', async () => {
  const f = fixture();
  assert.equal(f.lifecycle.state()?.status, 'not-started');
  await f.lifecycle.ensure();
  assert.equal(f.lifecycle.state()?.status, 'ready');
  assert.equal((await f.helper.status()).screen, 'denied');
  assert.deepEqual(f.counts(), { starts: 1, restarts: 0 });
});

test('failed startup remains actionable and explicit retry reads the fresh process', async () => {
  const f = fixture(); f.setFailure(true);
  await assert.rejects(f.lifecycle.ensure(), /system refused/);
  assert.equal(f.lifecycle.state()?.status, 'error');
  f.setFailure(false);
  f.setGrant({ screen: 'granted', accessibility: true, microphone: 'unknown' });
  await f.lifecycle.recover();
  assert.equal(f.lifecycle.state()?.status, 'ready');
  assert.equal((await f.helper.status()).screen, 'granted');
  assert.deepEqual(f.counts(), { starts: 1, restarts: 1 });
});

test('permission recovery cannot interrupt any active Rewind phase', async () => {
  const f = fixture(); f.setRecording(true);
  await assert.rejects(f.lifecycle.recover(), /Finish the current Rewind/);
  assert.deepEqual(f.counts(), { starts: 0, restarts: 0 });
  assert.equal(f.lifecycle.recovering(), false);
});

test('repeated retry and periodic refresh share one restart and expose the interlock', async () => {
  const f = fixture();
  let finish!: (value: boolean) => void, restarts = 0;
  f.helper.restart = () => { restarts++; return new Promise(resolve => { finish = resolve; }); };
  const first = f.lifecycle.recover();
  const second = f.lifecycle.recover();
  const refresh = f.lifecycle.ensure();
  assert.equal(first, second);
  assert.equal(f.lifecycle.recovering(), true);
  assert.equal(f.lifecycle.state()?.status, 'starting');
  assert.equal(restarts, 1);
  assert.equal(f.counts().starts, 0);
  finish(true);
  await Promise.all([first, second, refresh]);
  assert.equal(f.lifecycle.recovering(), false);
});

test('rejected recovery releases the interlock and allows a new explicit attempt', async () => {
  const f = fixture(); f.setFailure(true);
  await assert.rejects(f.lifecycle.recover(), /could not restart/);
  assert.equal(f.lifecycle.recovering(), false);
  f.setFailure(false);
  await f.lifecycle.recover();
  assert.deepEqual(f.counts(), { starts: 0, restarts: 2 });
});

test('only an explicit settings visit followed by leaving and returning checks once', async () => {
  const checks: boolean[] = [];
  const visit = new PermissionSettingsVisit(async restart => { checks.push(restart); });
  visit.blur(); await visit.focus();
  const finished = visit.begin('screen');
  await finished(); await visit.focus();
  assert.deepEqual(checks, [], 'Focus alone cannot restart the helper');
  visit.blur(); await visit.focus();
  visit.blur(); await visit.focus();
  assert.deepEqual(checks, [true]);
  await visit.begin('accessibility')();
  visit.blur(); await visit.focus();
  assert.deepEqual(checks, [true, false], 'Accessibility does not require a helper restart');
});

test('returning before the helper request finishes waits for all pending requests', async () => {
  const checks: boolean[] = [];
  const visit = new PermissionSettingsVisit(async restart => { checks.push(restart); });
  const first = visit.begin('screen'), second = visit.begin('accessibility');
  visit.blur(); await visit.focus(); await first(); await first();
  assert.deepEqual(checks, []);
  await second();
  assert.deepEqual(checks, [true]);
});

test('expired and cancelled settings visits cannot run after delayed completion', async () => {
  let now = 1000, checks = 0;
  const visit = new PermissionSettingsVisit(async () => { checks++; }, () => now);
  let finish = visit.begin('screen');
  visit.blur(); now += 5 * 60_000; await visit.focus(); await finish();
  assert.equal(checks, 0, 'The five-minute checkpoint expires without a background loop');
  finish = visit.begin('screen'); visit.blur(); await visit.focus(); visit.clear(); await finish();
  assert.equal(checks, 0, 'Account changes and quitting clear a pending return');
  await visit.begin('screen')(); visit.blur(); await visit.focus();
  assert.equal(checks, 1);
});

test('failed automatic checks are consumed and leave explicit retry available', async () => {
  let checks = 0;
  const visit = new PermissionSettingsVisit(async () => { checks++; throw new Error('Helper unavailable'); });
  await visit.begin('screen')(); visit.blur();
  await assert.rejects(visit.focus(), /Helper unavailable/);
  visit.blur(); await visit.focus();
  assert.equal(checks, 1);
});

test('recovery waits for the native permission request and coalesces explicit retries', async () => {
  const f = fixture();
  let finish!: () => void, entered!: () => void;
  const started = new Promise<void>(resolve => { entered = resolve; });
  const request = f.lifecycle.requestPermission(() => { entered(); return new Promise(resolve => { finish = resolve; }); });
  await started;
  const first = f.lifecycle.recover(), second = f.lifecycle.recover();
  assert.equal(first, second); assert.equal(f.lifecycle.recovering(), true);
  assert.equal(f.counts().restarts, 0);
  finish(); await Promise.all([request, first, second]);
  assert.equal(f.counts().restarts, 1);
});

test('a Rewind begun during a pending request prevents the later restart', async () => {
  const f = fixture();
  let finish!: () => void, entered!: () => void;
  const started = new Promise<void>(resolve => { entered = resolve; });
  const request = f.lifecycle.requestPermission(() => { entered(); return new Promise(resolve => { finish = resolve; }); });
  await started;
  const recovery = f.lifecycle.recover(); f.setRecording(true); finish();
  await request; await assert.rejects(recovery, /Finish the current Rewind/);
  assert.equal(f.counts().restarts, 0);
  await f.lifecycle.refreshStatus();
  assert.equal(f.counts().starts, 0, 'Reading during Rewind never starts another helper');
});

test('session invalidation cancels queued permissions and deferred restart', async () => {
  const f = fixture();
  let finish!: () => void, entered!: () => void, secondRequest = false;
  const started = new Promise<void>(resolve => { entered = resolve; });
  const first = f.lifecycle.requestPermission(() => { entered(); return new Promise(resolve => { finish = resolve; }); });
  await started;
  const second = f.lifecycle.requestPermission(async () => { secondRequest = true; });
  const recovery = f.lifecycle.recover();
  f.lifecycle.cancelPending(); finish();
  await first;
  await assert.rejects(second, /Computer session changed/);
  await assert.rejects(recovery, /Computer session changed/);
  assert.equal(secondRequest, false); assert.equal(f.counts().restarts, 0);
});
