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
  const calls: { path: string; body: any; owner: string | null }[] = [];
  const refuse: { path: RegExp; status: number; code: string; times: number }[] = [];
  const api = new DesktopApi('http://127.0.0.1', () => 'synthetic-token', async (url, options) => {
    const path = new URL(String(url)).pathname.replace('/api/v1', '');
    const body = options?.body ? JSON.parse(String(options.body)) : undefined;
    calls.push({ path, body, owner: new Headers(options?.headers).get('Impo-Owner') });
    const rule = refuse.find(r => r.path.test(path) && r.times > 0);
    if (rule) { rule.times--; return new Response(JSON.stringify({ error: { code: rule.code, message: `refused ${rule.code}` } }), { status: rule.status }); }
    if (path === '/listening/sessions') return new Response(JSON.stringify({ session: { id: body.sessionId, status: 'recording' } }), { status: 200 });
    if (path === '/listening/batches') return new Response(JSON.stringify({ batchId: body.batchId, streamId: body.streamId, sequence: body.sequence, status: 'accepted' }), { status: 200 });
    if (/\/listening\/sessions\/[^/]+\/end$/.test(path)) return new Response(JSON.stringify({ session: { status: 'ended' } }), { status: 200 });
    return new Response(JSON.stringify({ error: { code: 'not_found' } }), { status: 404 });
  });
  const alerts: { title: string; body: string }[] = [];
  const context = { owner: { account: 'fixture', origin: api.origin }, api, signal: new AbortController().signal };
  const rewind = new DesktopRewind({ helper, account: () => context, directory: join(root, 'rewind'), now: () => clock, sleep: async () => undefined, timeZone: () => 'Asia/Shanghai', microphoneWaitMs: 1000, ended: alert => alerts.push(alert) });
  const relaunch = () => new DesktopRewind({ helper, account: () => context, directory: join(root, 'rewind'), now: () => clock, sleep: async () => undefined, timeZone: () => 'Asia/Shanghai' });
  return { root, helper, calls, refuse, rewind, api, alerts, relaunch, advance: (ms: number) => { clock += ms; } };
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
  assert.deepEqual(await readdir(f.helper.directory), ['session.json'], 'the durable manifest retains acknowledged part identities');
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

// contracts/family.md: a Rewind belongs to the context it started in, through every retry.
const family = '7d1f0e2a-3b4c-4d5e-8f60-718293a4b5c6';
test('a Family recording sends its pinned owner on every request, after a relaunch too', async t => {
  const f = await fixture(t);
  const started = await f.rewind.start(1, family);
  f.refuse.push({ path: /\/listening\/batches$/, status: 503, code: 'unavailable', times: 1 });
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.tick();
  await f.rewind.abandon();
  // The app restarts; the saved recording keeps going to the Family it started in.
  await f.relaunch().retryUploads();
  const listening = f.calls.filter(c => c.path.startsWith('/listening/'));
  assert.ok(listening.some(c => c.path === '/listening/batches' && c.body.sessionId === started.sessionId));
  assert.ok(listening.some(c => c.path.endsWith('/end')), 'the relaunched upload finished the session');
  assert.deepEqual([...new Set(listening.map(c => c.owner))], [family]);
});

test('a Personal recording sends no owner', async t => {
  const f = await fixture(t);
  await f.rewind.start(1);
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.stop();
  assert.deepEqual([...new Set(f.calls.map(c => c.owner))], [null]);
});

test('a refused Family stops the upload and says so; it never falls back to Personal', async t => {
  const f = await fixture(t);
  await f.rewind.start(1, family);
  f.refuse.push({ path: /\/listening\/batches$/, status: 403, code: 'owner_unavailable', times: 1 });
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.tick();
  assert.match(f.rewind.state().error ?? '', /group you can no longer use/);
  await f.rewind.stop();
  assert.equal(f.calls.filter(c => c.path === '/listening/batches').length, 1, 'no automatic retry');
  assert.ok(f.calls.every(c => c.owner === family));
  assert.ok(existsSync(f.helper.directory), 'the audio stays on this Mac');
  assert.equal(f.rewind.state().recovery?.blockedSessions, 1);
});

test('a Family that is no longer available stops the start', async t => {
  const f = await fixture(t);
  f.refuse.push({ path: /\/listening\/sessions$/, status: 403, code: 'owner_unavailable', times: 1 });
  await assert.rejects(f.rewind.start(1, family), /no longer available/);
  assert.equal(f.helper.recording, false);
});

test('a lost upload retries with the same ids; the planned end stops the recorder on its own', async t => {
  const f = await fixture(t);
  const started = await f.rewind.start(1);
  f.refuse.push({ path: /\/listening\/batches$/, status: 503, code: 'unavailable', times: 1 });
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.tick();
  assert.equal(f.rewind.state().uploaded, 0);
  assert.match(f.rewind.state().error ?? '', /saved on this Mac/);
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
  assert.deepEqual(f.alerts, [{ title: 'Rewind saved', body: 'It stopped after the 1 hour you chose.' }], 'the planned end tells the person once');
});

test('a missing acknowledged session and an invalid part stay recoverable', async t => {
  const f = await fixture(t);
  await f.rewind.start(1);
  f.refuse.push({ path: /\/listening\/batches$/, status: 409, code: 'session_unknown', times: 1 });
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.tick(); await f.rewind.tick();
  assert.equal(f.calls.filter(c => c.path === '/listening/sessions').length, 1);
  assert.equal(f.rewind.state().pending, 1);
  assert.match(f.rewind.state().error ?? '', /no longer on the server/);
  assert.equal((await f.rewind.stop()).status, 'idle', 'delivery failure never extends capture');
  assert.ok(existsSync(f.helper.directory));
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
  await f.rewind.retryUploads();
  assert.ok(f.calls.some(c => c.path.endsWith('/end')), 'a failed capture is finalized by durable recovery');
  f.helper.audioStart = original;
  await assert.rejects(f.rewind.start(4 as never), /1, 2, 3 or 8/);
});

test('an abandoned session recovers without starting the microphone or changing its session', async t => {
  const f = await fixture(t);
  const first = await f.rewind.start(1);
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.abandon();
  assert.equal(f.helper.recording, false);
  assert.equal(f.rewind.state().status, 'idle');
  assert.equal(f.calls.filter(c => c.path === '/listening/batches').length, 0);
  const previousDirectory = f.helper.directory;
  assert.ok(existsSync(previousDirectory), 'the part stays on disk');
  await mkdir(join(f.root, 'rewind', 'not-a-session'), { recursive: true });
  await f.rewind.retryUploads();
  assert.equal(f.helper.recording, false);
  const second = await f.rewind.start(1);
  for (let i = 0; i < 20 && f.calls.filter(c => c.path === '/listening/batches').length < 1; i++) await new Promise(r => setTimeout(r, 10));
  const late = f.calls.filter(c => c.path === '/listening/batches').map(c => c.body);
  assert.equal(late.length, 1);
  assert.equal(late[0].sessionId, first.sessionId);
  assert.notEqual(late[0].sessionId, second.sessionId);
  for (let i = 0; i < 20 && existsSync(previousDirectory); i++) await new Promise(r => setTimeout(r, 10));
  assert.equal(existsSync(previousDirectory), false);
  await f.rewind.stop();
});
