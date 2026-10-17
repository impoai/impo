import assert from 'node:assert/strict';
import test, { type TestContext } from 'node:test';
import { mkdtemp, mkdir, rm, writeFile, readdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { DesktopApi } from '../src/api';
import { DesktopRewind, parsePartName, type RewindHelper } from '../src/rewind';
import type { HelperAudioStatus, HelperStatus } from '../src/native/mac-helper';

test('part names carry the sequence and the capture range', () => {
  assert.deepEqual(parsePartName('part-3-1760000000000-1760000060000.m4a'), { sequence: 3, startedAt: '2025-10-09T08:53:20.000Z', endedAt: '2025-10-09T08:54:20.000Z' });
  for (const name of ['part-0-1-2.m4a', 'part-1-5-5.m4a', 'part-1.m4a', 'pending', 'part-1-1-2.wav']) assert.equal(parsePartName(name), undefined);
});

type FakeHelper = RewindHelper & {
  directory: string; recording: boolean; microphone: HelperStatus['microphone']; screen: HelperStatus['screen']; stops: number;
  /** The recorder finishing one part: a file named for its range, `seconds` of "audio". */
  part(sequence: number, seconds?: number, bytes?: number): Promise<void>;
};

/** A helper that writes a part whenever the test says so, and an API that counts what arrives. */
async function fixture(t: TestContext) {
  const root = await mkdtemp(join(tmpdir(), 'impo-desktop-rewind-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  let clock = Date.parse('2026-10-16T08:00:00.000Z');
  const helper: FakeHelper = {
    directory: '', recording: false, microphone: 'granted', screen: 'granted', stops: 0,
    async ready() { return true; },
    failure() { return ''; },
    async status(): Promise<HelperStatus> { return { screen: this.screen, accessibility: false, microphone: this.microphone }; },
    async request() { this.microphone = 'granted'; return this.status(); },
    async audioStart(directory: string): Promise<HelperAudioStatus> { this.directory = directory; this.recording = true; return this.audioStatus(); },
    async audioStatus(): Promise<HelperAudioStatus> { return { recording: this.recording, parts: [], sequence: 0, level: 0.2, system_audio: 'on', microphone: 'on', error: '' }; },
    async audioStop(): Promise<HelperAudioStatus> { this.recording = false; this.stops++; return this.audioStatus(); },
    async part(sequence: number, seconds = 60, bytes = 1000) {
      const start = clock - seconds * 1000;
      await writeFile(join(this.directory, `part-${sequence}-${start}-${clock}.m4a`), Buffer.alloc(bytes, 7));
    },
  };
  const calls: { path: string; body: any }[] = [];
  const refuse: { path: RegExp; status: number; code: string; times: number }[] = [];
  const api = new DesktopApi('http://127.0.0.1', () => 'synthetic-token', async (url, options) => {
    const path = new URL(String(url)).pathname.replace('/api/v1', '');
    const body = options?.body ? JSON.parse(String(options.body)) : undefined;
    calls.push({ path, body });
    const rule = refuse.find(r => r.path.test(path) && r.times > 0);
    if (rule) { rule.times--; return new Response(JSON.stringify({ error: { code: rule.code, message: `refused ${rule.code}` } }), { status: rule.status }); }
    if (path === '/listening/sessions') return new Response(JSON.stringify({ session: { id: body.sessionId, status: 'recording' } }), { status: 200 });
    if (path === '/listening/batches') return new Response(JSON.stringify({ batchId: body.batchId, status: 'accepted' }), { status: 200 });
    if (/\/listening\/sessions\/[^/]+\/end$/.test(path)) return new Response(JSON.stringify({ session: { status: 'ended' } }), { status: 200 });
    return new Response(JSON.stringify({ error: { code: 'not_found' } }), { status: 404 });
  });
  const rewind = new DesktopRewind({ helper, api: () => api, directory: join(root, 'rewind'), now: () => clock, sleep: async () => undefined, timeZone: () => 'Asia/Shanghai', microphoneWaitMs: 1000 });
  return { root, helper, calls, refuse, rewind, api, advance: (ms: number) => { clock += ms; } };
}

test('a session registers first, uploads each part as one batch in order, and ends after the last receipt', async t => {
  const f = await fixture(t);
  const started = await f.rewind.start(1);
  assert.equal(started.status, 'recording');
  assert.equal(f.calls[0].path, '/listening/sessions');
  assert.deepEqual(f.calls[0].body, { sessionId: started.sessionId, startedAt: started.startedAt, plannedEndAt: started.plannedEndAt, timeZone: 'Asia/Shanghai', source: 'desktop' });
  assert.equal(Date.parse(started.plannedEndAt!) - Date.parse(started.startedAt!), 3_600_000);
  assert.ok(f.helper.directory.endsWith(started.sessionId!));
  f.advance(60_000); await f.helper.part(1);
  f.advance(60_000); await f.helper.part(2);
  await f.rewind.tick();
  const batches = f.calls.filter(c => c.path === '/listening/batches').map(c => c.body);
  assert.deepEqual(batches.map(b => b.sequence), [1, 2]);
  assert.equal(batches[0].sessionId, started.sessionId);
  assert.equal(batches[0].streamId, batches[1].streamId);
  assert.equal(batches[0].items.length, 1);
  assert.equal(batches[0].items[0].mimeType, 'audio/mp4');
  assert.equal(Date.parse(batches[0].items[0].endedAt) - Date.parse(batches[0].items[0].startedAt), 60_000);
  assert.equal(Buffer.from(batches[0].items[0].audio, 'base64').length, 1000);
  assert.deepEqual(await readdir(f.helper.directory), [], 'accepted parts leave the disk');
  assert.equal(f.rewind.state().uploaded, 2);
  f.advance(30_000); await f.helper.part(3, 30);
  const stopped = await f.rewind.stop('manual');
  assert.equal(f.helper.stops, 1);
  assert.equal(stopped.status, 'idle');
  const end = f.calls.at(-1)!;
  assert.match(end.path, new RegExp(`/listening/sessions/${started.sessionId}/end$`));
  assert.equal(end.body.reason, 'manual');
  assert.equal(f.calls.filter(c => c.path === '/listening/batches').length, 3, 'the last part went up before the end');
  assert.ok(f.calls.indexOf(end) > f.calls.findIndex(c => c.body?.sequence === 3));
  assert.equal(existsSync(f.helper.directory), false);
});

test('a lost upload retries with the same ids; the planned end stops the recorder on its own', async t => {
  const f = await fixture(t);
  const started = await f.rewind.start(1);
  f.refuse.push({ path: /\/listening\/batches$/, status: 503, code: 'unavailable', times: 1 });
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.tick();
  assert.equal(f.rewind.state().uploaded, 0);
  assert.match(f.rewind.state().error ?? '', /refused unavailable/);
  await f.rewind.tick();
  const attempts = f.calls.filter(c => c.path === '/listening/batches').map(c => c.body);
  assert.equal(attempts.length, 2);
  assert.equal(attempts[0].batchId, attempts[1].batchId);
  assert.equal(attempts[0].items[0].segmentId, attempts[1].items[0].segmentId);
  assert.equal(attempts[0].items[0].audio, attempts[1].items[0].audio);
  assert.equal(f.rewind.state().uploaded, 1);
  assert.equal(f.rewind.state().error, undefined);
  f.advance(3_600_000); await f.helper.part(2);
  await f.rewind.tick();
  assert.equal(f.helper.recording, false, 'the planned end stopped the recorder');
  assert.equal(f.rewind.state().status, 'idle');
  const end = f.calls.at(-1)!;
  assert.match(end.path, /\/end$/);
  assert.equal(end.body.reason, 'duration');
  assert.equal(end.body.endedAt, started.plannedEndAt, 'the end is the planned end, not the tick that noticed it');
});

test('an unregistered session registers again; an invalid part is dropped rather than retried forever', async t => {
  const f = await fixture(t);
  const started = await f.rewind.start(1);
  f.refuse.push({ path: /\/listening\/batches$/, status: 409, code: 'session_unknown', times: 1 });
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.tick();
  assert.deepEqual(f.calls.slice(-2).map(c => c.path), ['/listening/batches', '/listening/sessions']);
  assert.equal(f.calls.at(-1)!.body.sessionId, started.sessionId);
  await f.rewind.tick();
  assert.equal(f.rewind.state().uploaded, 1);
  f.refuse.push({ path: /\/listening\/batches$/, status: 400, code: 'invalid_batch', times: 5 });
  f.advance(60_000); await f.helper.part(2);
  await f.rewind.tick(); await f.rewind.tick();
  assert.equal(f.calls.filter(c => c.body?.sequence === 2).length, 1, 'refused for good: one attempt');
  assert.equal(f.rewind.state().pending, 0);
  assert.match(f.rewind.state().error ?? '', /refused invalid_batch/);
  const stopped = await f.rewind.stop();
  assert.equal(stopped.status, 'idle');
});

test('the start fails closed: no session without the grants, a Pro limit is explained, and a recorder that will not start ends the registration', async t => {
  const f = await fixture(t);
  f.helper.screen = 'denied'; f.helper.microphone = 'denied';
  await assert.rejects(f.rewind.start(1), /Screen Recording is off/);
  assert.equal(f.calls.length, 0);
  assert.equal(f.rewind.state().status, 'idle');
  f.helper.screen = 'granted';
  f.refuse.push({ path: /\/listening\/sessions$/, status: 402, code: 'subscription_required', times: 1 });
  await assert.rejects(f.rewind.start(8), /Impo Pro/);
  assert.equal(f.rewind.state().status, 'idle');
  const original = f.helper.audioStart;
  f.helper.audioStart = async () => { throw new Error('no audio source'); };
  await assert.rejects(f.rewind.start(1), /no audio source/);
  assert.deepEqual(f.calls.slice(-2).map(c => c.path.replace(/[0-9a-f-]{36}/, 'id')), ['/listening/sessions', '/listening/sessions/id/end']);
  f.helper.audioStart = original;
  await assert.rejects(f.rewind.start(4 as never), /1, 2, 3 or 8/);
});

test('an abandoned session leaves its parts for the next start, which uploads them as late batches', async t => {
  const f = await fixture(t);
  const first = await f.rewind.start(1);
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.abandon();
  assert.equal(f.helper.recording, false);
  assert.equal(f.rewind.state().status, 'idle');
  assert.equal(f.calls.filter(c => c.path === '/listening/batches').length, 0);
  assert.ok(existsSync(f.helper.directory), 'the part stays on disk');
  await mkdir(join(f.root, 'rewind', 'not-a-session'), { recursive: true });
  const second = await f.rewind.start(1);
  for (let i = 0; i < 20 && f.calls.filter(c => c.path === '/listening/batches').length < 1; i++) await new Promise(r => setTimeout(r, 10));
  const late = f.calls.filter(c => c.path === '/listening/batches').map(c => c.body);
  assert.equal(late.length, 1);
  assert.equal(late[0].sessionId, first.sessionId);
  assert.notEqual(late[0].sessionId, second.sessionId);
  for (let i = 0; i < 20 && existsSync(join(f.root, 'rewind', first.sessionId!)); i++) await new Promise(r => setTimeout(r, 10));
  assert.equal(existsSync(join(f.root, 'rewind', first.sessionId!)), false);
  await f.rewind.stop();
});
