import assert from 'node:assert/strict';
import test, { type TestContext } from 'node:test';
import { mkdtemp, rename, rm, writeFile, readdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { DesktopApi } from '../src/api';
import { DesktopRewind, parsePartName, rewindCopy, type RewindHelper } from '../src/rewind';
import type { HelperAudioStatus, HelperStatus } from '../src/native/mac-helper';

test('part names carry the sequence and the capture range', () => {
  assert.deepEqual(parsePartName('part-3-1760000000000-1760000060000.m4a'), { sequence: 3, startedAt: '2025-10-09T08:53:20.000Z', endedAt: '2025-10-09T08:54:20.000Z' });
  for (const name of ['part-0-1-2.m4a', 'part-1-5-5.m4a', 'part-1.m4a', 'pending', 'part-1-1-2.wav']) assert.equal(parsePartName(name), undefined);
});

type FakeHelper = RewindHelper & {
  directory: string; recording: boolean; sound: { system: string; input: string }; microphone: HelperStatus['microphone']; screen: HelperStatus['screen']; stops: number;
  /** The recorder finishing one part: a file named for its range, `seconds` of "audio". */
  part(sequence: number, seconds?: number, bytes?: number): Promise<void>;
};

/** A helper that writes a part whenever the test says so, and an API that counts what arrives. */
async function fixture(t: TestContext, stopUploadMs?: number) {
  const root = await mkdtemp(join(tmpdir(), 'impo-desktop-rewind-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  let clock = Date.parse('2026-10-16T08:00:00.000Z');
  const calls: { path: string; body: any; owner: string | null }[] = [];
  const network = { offline: false, hangBatches: 0, abandoned: '', callsAtCaptureStart: -1 };
  const helper: FakeHelper = {
    directory: '', recording: false, sound: { system: 'on', input: 'on' }, microphone: 'granted', screen: 'granted', stops: 0,
    async ready() { return true; },
    failure() { return ''; },
    async status(): Promise<HelperStatus> { return { screen: this.screen, accessibility: false, microphone: this.microphone }; },
    async request() { this.microphone = 'granted'; return this.status(); },
    async audioStart(directory: string): Promise<HelperAudioStatus> { network.callsAtCaptureStart = calls.length; this.directory = directory; this.recording = true; return this.audioStatus(); },
    async audioStatus(): Promise<HelperAudioStatus> { return { recording: this.recording, parts: [], sequence: 0, level: 0.2, system_audio: this.sound.system, microphone: this.sound.input, error: '' }; },
    async audioStop(): Promise<HelperAudioStatus> { this.recording = false; this.stops++; return this.audioStatus(); },
    async part(sequence: number, seconds = 60, bytes = 1000) {
      const start = clock - seconds * 1000;
      const path = join(this.directory, `part-${sequence}-${start}-${clock}.m4a`);
      await writeFile(`${path}.partial`, Buffer.alloc(bytes, 7));
      await rename(`${path}.partial`, path);
    },
  };
  const refuse: { path: RegExp; status: number; code: string; times: number }[] = [];
  const api = new DesktopApi('http://127.0.0.1', () => 'synthetic-token', async (url, options) => {
    const path = new URL(String(url)).pathname.replace('/api/v1', '');
    const body = options?.body ? JSON.parse(String(options.body)) : undefined;
    calls.push({ path, body, owner: new Headers(options?.headers).get('Impo-Owner') });
    if (network.offline) throw new TypeError('fetch failed');
    if (path === '/listening/batches' && network.hangBatches-- > 0) return new Promise<Response>((_, reject) => options!.signal!.addEventListener('abort', () => reject(new Error('aborted'))));
    const rule = refuse.find(r => r.path.test(path) && r.times > 0);
    if (rule) { rule.times--; return new Response(JSON.stringify({ error: { code: rule.code, message: `refused ${rule.code}` } }), { status: rule.status }); }
    if (network.abandoned && path === `/listening/sessions/${network.abandoned}`) return new Response(JSON.stringify({ session: { status: 'ended', endReason: 'abandoned', audioRetention: 'keep' } }), { status: 200 });
    if (network.abandoned && body?.sessionId === network.abandoned) return new Response(JSON.stringify({ error: { code: 'batch_deleted', message: 'closed' } }), { status: 410 });
    if (path === '/listening/sessions') return new Response(JSON.stringify({ session: { id: body.sessionId, status: 'recording' } }), { status: 200 });
    if (path === '/listening/batches') return new Response(JSON.stringify({ batchId: body.batchId, streamId: body.streamId, sequence: body.sequence, status: 'accepted' }), { status: 202 });
    if (/\/listening\/sessions\/[^/]+\/end$/.test(path)) return new Response(JSON.stringify({ session: { status: 'ended' } }), { status: 200 });
    return new Response(JSON.stringify({ error: { code: 'not_found' } }), { status: 404 });
  });
  const alerts: { title: string; body: string }[] = [];
  const context = { owner: { account: 'fixture', origin: api.origin }, api, signal: new AbortController().signal };
  const options = { helper, account: () => context, directory: join(root, 'rewind'), now: () => clock, sleep: async () => undefined, timeZone: () => 'Asia/Shanghai', microphoneWaitMs: 1000, stopUploadMs };
  const rewind = new DesktopRewind({ ...options, ended: alert => alerts.push(alert) });
  t.after(() => rewind.abandon());
  const batches = () => calls.filter(c => c.path === '/listening/batches');
  const ends = () => calls.filter(c => c.path.endsWith('/end'));
  return { root, helper, calls, refuse, network, rewind, api, alerts, batches, ends, relaunch: () => new DesktopRewind(options), advance: (ms: number) => { clock += ms; } };
}

test('a session captures before registration, uploads parts after it registers, and ends once on stop', async t => {
  const f = await fixture(t);
  const started = await f.rewind.start(1);
  assert.equal(started.status, 'recording');
  assert.equal(f.network.callsAtCaptureStart, 0, 'capture opens before registration');
  await f.rewind.tick();
  assert.equal(f.calls[0].path, '/listening/sessions');
  assert.deepEqual(f.calls[0].body, { sessionId: started.sessionId, startedAt: started.startedAt, plannedEndAt: started.plannedEndAt, timeZone: 'Asia/Shanghai', source: 'desktop' });
  assert.equal(Date.parse(started.plannedEndAt!) - Date.parse(started.startedAt!), 3_600_000);
  assert.ok(f.helper.directory.endsWith(started.sessionId!));
  f.advance(60_000); await f.helper.part(1);
  f.advance(60_000); await f.helper.part(2);
  await f.rewind.tick();
  const sent = f.batches().map(c => c.body);
  assert.deepEqual(sent.map(b => b.sequence), [1, 2]);
  assert.equal(sent[0].sessionId, started.sessionId);
  assert.equal(sent[0].streamId, sent[1].streamId);
  assert.equal(sent[0].items.length, 1);
  assert.equal(sent[0].items[0].mimeType, 'audio/mp4');
  assert.equal(Date.parse(sent[0].items[0].endedAt) - Date.parse(sent[0].items[0].startedAt), 60_000);
  assert.equal(Buffer.from(sent[0].items[0].audio, 'base64').length, 1000);
  assert.deepEqual(await readdir(f.helper.directory), ['session.json'], 'an uploaded part leaves no audio on this Mac');
  assert.equal(f.rewind.state().uploaded, 2);
  f.advance(30_000); await f.helper.part(3, 30);
  const stopped = await f.rewind.stop('manual');
  assert.equal(f.helper.stops, 1);
  assert.equal(stopped.status, 'idle');
  assert.equal(stopped.error, undefined);
  const end = f.calls.at(-1)!;
  assert.match(end.path, new RegExp(`/listening/sessions/${started.sessionId}/end$`));
  assert.equal(end.body.reason, 'manual');
  assert.deepEqual(f.batches().map(c => c.body.sequence), [1, 2, 3], 'the last part went up before the end');
  assert.equal(f.ends().length, 1);
  assert.equal(f.calls.filter(c => c.path === '/listening/sessions').length, 1, 'no final part manifest is sent');
  assert.deepEqual([...new Set(f.calls.map(c => c.owner))], [null], 'a Personal recording sends no owner');
  assert.equal(existsSync(f.helper.directory), false);
});

for (const [status, code, copy] of [[402, 'subscription_required', rewindCopy.planLimit], [403, 'ai_consent_required', rewindCopy.consent]] as const) {
  test(`registration refused with ${status} stops capture, keeps queued audio and says why`, async t => {
    const f = await fixture(t);
    f.refuse.push({ path: /\/listening\/sessions$/, status, code, times: 1 });
    assert.equal((await f.rewind.start(8)).status, 'recording');
    await f.rewind.tick();
    assert.equal(f.network.callsAtCaptureStart, 0);
    assert.equal(f.helper.recording, false);
    assert.deepEqual(f.rewind.state().status, 'idle');
    assert.ok(f.rewind.state().error?.startsWith(copy));
    await f.rewind.resume();
    assert.equal(f.calls.length, 1, 'a refused start is not queued, repeated or ended later');
    assert.equal(existsSync(join(f.helper.directory, 'session.json')), true);
  });
}

test('a recording started offline queues its parts until registration succeeds', async t => {
  const f = await fixture(t);
  f.network.offline = true;
  const started = await f.rewind.start(1);
  assert.equal(started.status, 'recording');
  assert.equal(f.network.callsAtCaptureStart, 0);
  await f.rewind.tick();
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.tick();
  assert.equal(f.helper.recording, true);
  assert.equal(f.batches().length, 0);
  assert.ok((await readdir(f.helper.directory)).some(name => name.endsWith('.m4a')));
  f.network.offline = false;
  f.advance(10_000);
  await f.rewind.tick();
  assert.equal(f.batches().length, 1);
  assert.equal(f.batches()[0].body.sessionId, started.sessionId);
  const attempts = f.calls.filter(call => call.path === '/listening/sessions');
  assert.ok(attempts.length > 1);
  assert.deepEqual(attempts[0].body, attempts.at(-1)!.body);
  assert.equal(f.rewind.state().error, undefined);
  await f.rewind.stop();
});

test('the start fails closed: no session without the grants, and a recorder that will not start makes no registration', async t => {
  const f = await fixture(t);
  f.helper.screen = 'denied'; f.helper.microphone = 'denied';
  await assert.rejects(f.rewind.start(1), /Screen Recording is off/);
  assert.equal(f.calls.length, 0);
  assert.equal(f.rewind.state().status, 'idle');
  f.helper.screen = 'granted';
  const original = f.helper.audioStart;
  f.helper.audioStart = async () => { throw new Error('no audio source'); };
  await assert.rejects(f.rewind.start(1), /no audio source/);
  await f.rewind.resume();
  assert.equal(f.calls.length, 0, 'capture failure makes no registration or end request');
  f.helper.audioStart = original;
  await assert.rejects(f.rewind.start(4 as never), /1, 2, 3 or 8/);
});

test('while parts fail the recorder says that the audio syncs later and retries the same part', async t => {
  const f = await fixture(t);
  await f.rewind.start(1);
  await f.rewind.tick();
  f.refuse.push({ path: /\/listening\/batches$/, status: 503, code: 'unavailable', times: 1 });
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.tick();
  assert.equal(f.rewind.state().status, 'recording');
  assert.equal(f.rewind.state().uploaded, 0);
  assert.equal(f.rewind.state().pending, 1);
  assert.equal(f.rewind.state().error, rewindCopy.waiting);
  await f.rewind.tick();
  assert.equal(f.batches().length, 1, 'a failed part waits before its next attempt');
  f.advance(10_000);
  await f.rewind.tick();
  const attempts = f.batches().map(c => c.body);
  assert.equal(attempts.length, 2);
  assert.equal(attempts[0].batchId, attempts[1].batchId);
  assert.equal(attempts[0].items[0].segmentId, attempts[1].items[0].segmentId);
  assert.equal(attempts[0].items[0].audio, attempts[1].items[0].audio);
  assert.equal(f.rewind.state().uploaded, 1);
  assert.equal(f.rewind.state().error, undefined);
});

test('a part the server refuses for good is deleted and never sent again', async t => {
  const f = await fixture(t);
  await f.rewind.start(1);
  await f.rewind.tick();
  f.refuse.push({ path: /\/listening\/batches$/, status: 410, code: 'batch_deleted', times: 1 });
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.tick();
  assert.deepEqual(await readdir(f.helper.directory), ['session.json']);
  assert.equal(f.rewind.state().error, rewindCopy.refused);
  f.advance(60_000); await f.rewind.tick();
  assert.equal(f.batches().length, 1);
  const stopped = await f.rewind.stop();
  assert.equal(stopped.error, rewindCopy.dropped(60_000));
  assert.equal(f.ends().length, 1);
});

test('stop keeps the audio that did not arrive, and sends it before the end once the network is back', async t => {
  const f = await fixture(t);
  const started = await f.rewind.start(1);
  await f.rewind.tick();
  f.refuse.push({ path: /\/listening\/batches$/, status: 503, code: 'unavailable', times: 99 });
  f.advance(60_000); await f.helper.part(1);
  f.advance(60_000); await f.helper.part(2);
  const stopped = await f.rewind.stop();
  assert.equal(stopped.status, 'idle');
  assert.ok(stopped.error, 'the page says that the audio waits');
  await f.rewind.resume();
  assert.equal(f.ends().length, 0, 'the end waits for the last part');
  assert.equal((await readdir(f.helper.directory)).filter(name => name.endsWith('.m4a')).length, 2);
  f.refuse.length = 0;
  await f.rewind.resume();
  assert.deepEqual(f.batches().slice(-2).map(c => c.body.sequence), [1, 2]);
  const end = f.calls.at(-1)!;
  assert.match(end.path, new RegExp(`/listening/sessions/${started.sessionId}/end$`));
  assert.equal(end.body.reason, 'manual');
  assert.equal(existsSync(f.helper.directory), false);
});

test('an upload that hangs cannot hold the stop past its limit', async t => {
  const f = await fixture(t, 40);
  await f.rewind.start(1);
  await f.rewind.tick();
  f.network.hangBatches = 1;
  f.advance(60_000); await f.helper.part(1);
  const stopped = await f.rewind.stop();
  assert.equal(stopped.status, 'idle');
  await f.rewind.resume();
  assert.equal(f.ends().length, 1);
  assert.equal(existsSync(f.helper.directory), false);
});

test('audio the server closed a Rewind without becomes a Rewind of its own', async t => {
  const f = await fixture(t);
  const started = await f.rewind.start(1);
  await f.rewind.tick();
  f.network.offline = true;
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.stop(); await f.rewind.resume();
  f.network.abandoned = started.sessionId!; f.network.offline = false;
  await f.rewind.resume();
  const rest = f.calls.filter(c => c.path === '/listening/sessions').at(-1)!.body;
  assert.notEqual(rest.sessionId, started.sessionId);
  assert.equal(Date.parse(rest.plannedEndAt) - Date.parse(rest.startedAt), 60_000, 'it holds only the audio that waited');
  assert.equal(f.batches().at(-1)!.body.sessionId, rest.sessionId);
  assert.match(f.ends().at(-1)!.path, new RegExp(`/listening/sessions/${rest.sessionId}/end$`));
  assert.equal(existsSync(f.helper.directory), false);
});

test('an end request that fails is kept without audio and sent again; one the server refuses is forgotten', async t => {
  const f = await fixture(t);
  await f.rewind.start(1);
  await f.rewind.tick();
  f.advance(60_000); await f.helper.part(1);
  f.refuse.push({ path: /\/end$/, status: 503, code: 'unavailable', times: 1 });
  const stopped = await f.rewind.stop();
  assert.equal(stopped.status, 'idle');
  assert.equal(stopped.error, undefined, 'every part arrived');
  assert.deepEqual(await readdir(f.helper.directory), ['session.json'], 'only the unsent end remains');
  await f.rewind.resume();
  assert.equal(f.ends().length, 2);
  assert.deepEqual(f.ends()[0].body, f.ends()[1].body);
  assert.equal(existsSync(f.helper.directory), false);
  assert.equal(f.batches().length, 1);

  await f.rewind.start(1);
  await f.rewind.tick();
  f.refuse.push({ path: /\/end$/, status: 404, code: 'session_unknown', times: 1 });
  await f.rewind.stop();
  assert.equal(existsSync(f.helper.directory), false);
  await f.rewind.resume();
  assert.equal(f.ends().length, 3);
});

test('the planned end stops the recorder on its own and ends with the planned time', async t => {
  const f = await fixture(t);
  const started = await f.rewind.start(1);
  await f.rewind.tick();
  f.advance(3_600_000); await f.helper.part(1);
  await f.rewind.tick();
  assert.equal(f.helper.recording, false, 'the planned end stopped the recorder');
  assert.equal(f.rewind.state().status, 'idle');
  assert.equal(f.batches().length, 1);
  const end = f.calls.at(-1)!;
  assert.match(end.path, /\/end$/);
  assert.equal(end.body.reason, 'duration');
  assert.equal(end.body.endedAt, started.plannedEndAt, 'the end is the planned end, not the tick that noticed it');
  assert.deepEqual(f.alerts, [{ title: 'Rewind saved', body: 'It stopped after the 1 hour you chose.' }], 'the planned end tells the person once');
});

test('a recorder that stops on its own ends the session and tells the person', async t => {
  const f = await fixture(t);
  await f.rewind.start(1);
  await f.rewind.tick();
  f.advance(60_000); await f.helper.part(1);
  f.helper.recording = false;
  await f.rewind.tick();
  assert.equal(f.rewind.state().status, 'idle');
  assert.equal(f.batches().length, 1);
  assert.equal(f.ends().length, 1);
  assert.equal(f.ends()[0].body.reason, 'manual');
  assert.deepEqual(f.alerts.map(alert => alert.title), ['Rewind stopped']);
  assert.equal(f.rewind.state().error, rewindCopy.stoppedAlone);
});

test('a lost microphone is said on the screen and once in an alert, and the recording goes on', async t => {
  const f = await fixture(t);
  await f.rewind.start(1);
  await f.rewind.tick();
  const recording = f.rewind.state().activity;
  f.helper.sound.input = 'error: no microphone input device';
  await f.rewind.tick();
  assert.equal(f.rewind.state().status, 'recording');
  assert.equal(f.rewind.state().error, rewindCopy.microphoneLost);
  assert.equal(f.rewind.state().activity, recording);
  assert.equal(f.alerts.length, 0, 'a short change makes no alert');
  f.advance(5000); await f.rewind.tick();
  f.advance(5000); await f.rewind.tick();
  assert.deepEqual(f.alerts, [{ title: 'Rewind', body: rewindCopy.microphoneLost }]);
  f.helper.sound.system = 'error: the stream stopped';
  await f.rewind.tick();
  assert.equal(f.rewind.state().error, rewindCopy.nothingRecorded);
  assert.equal(f.rewind.state().activity, 'Not recording');
  f.helper.sound = { system: 'on', input: 'on' };
  await f.rewind.tick();
  assert.equal(f.rewind.state().error, undefined);
  await f.rewind.stop();
});

test('the lost sound of the Mac is said on the screen only when it was recorded before', async t => {
  const f = await fixture(t);
  await f.rewind.start(1);
  await f.rewind.tick();
  const recording = f.rewind.state().activity;
  f.helper.sound.system = 'error: the stream stopped';
  await f.rewind.tick();
  assert.equal(f.rewind.state().status, 'recording');
  assert.equal(f.rewind.state().error, rewindCopy.macSoundLost);
  assert.equal(f.rewind.state().activity, recording);
  await f.rewind.stop();
  await f.rewind.start(1);
  await f.rewind.tick();
  assert.equal(f.rewind.state().error, undefined);
  await f.rewind.stop();
});

test('sign-out or quit without a stop keeps no audio and sends only the end afterwards', async t => {
  const f = await fixture(t);
  const started = await f.rewind.start(1);
  await f.rewind.tick();
  f.advance(60_000); await f.helper.part(1);
  await f.rewind.abandon();
  assert.equal(f.helper.recording, false);
  assert.equal(f.rewind.state().status, 'idle');
  assert.deepEqual(await readdir(f.helper.directory), ['session.json']);
  await f.relaunch().resume();
  assert.equal(f.batches().length, 0);
  assert.equal(f.ends().length, 1);
  assert.match(f.ends()[0].path, new RegExp(`/listening/sessions/${started.sessionId}/end$`));
  assert.equal(existsSync(f.helper.directory), false);
});
