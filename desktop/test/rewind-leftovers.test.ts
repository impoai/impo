import assert from 'node:assert/strict';
import test, { type TestContext } from 'node:test';
import { mkdtemp, writeFile, rename, rm, mkdir, readFile, readdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { DesktopRewind } from '../src/rewind';
import { RewindStore } from '../src/rewind-store';
import { ApiError } from '../src/api';

function deferred() { let resolve!: () => void; const promise = new Promise<void>(r => { resolve = r; }); return { promise, resolve }; }
const start = 1793923200000;
async function fixture(t: TestContext, store?: (directory: string) => RewindStore) {
  const directory = await mkdtemp(join(tmpdir(), 'rewind-leftovers-'));
  let owner = 'A', origin = 'https://fixture.invalid', audioDirectory = '', recording = false, clock = start;
  let request: (path: string, body: any) => Promise<any> = async (_path, body) => ({ batchId: body?.batchId, streamId: body?.streamId, sequence: body?.sequence, status: 'accepted', session: { id: body?.sessionId, status: 'recording' } });
  const calls: Array<{ owner: string; path: string; body: any; family: string | undefined; method?: string }> = [];
  const api: any = { get origin() { return origin; }, async request(path: string, body: any, _signal: unknown, family?: string, method?: string) { calls.push({ owner, path, body, family, method }); return request(path, body); } };
  let context: any = { owner: { account: owner, origin }, api, signal: new AbortController().signal };
  const helper: any = {
    async ready() { return true; }, failure() { return ''; },
    async status() { return { screen: 'granted', microphone: 'granted', accessibility: true }; },
    async audioStart(path: string) { audioDirectory = path; recording = true; return this.audioStatus(); },
    async audioStatus() { return { recording, level: 0, system_audio: 'on', microphone: 'on' }; },
    async audioStop() { recording = false; return this.audioStatus(); },
  };
  const instances: DesktopRewind[] = [];
  const create = () => { const rewind = new DesktopRewind({ helper, account: () => context, directory, now: () => clock, store: store?.(directory) }); instances.push(rewind); return rewind; };
  t.after(async () => { for (const rewind of instances) await rewind.abandon(); await rm(directory, { recursive: true, force: true }); });
  return { directory, helper, create, calls,
    account: () => context.owner as { account: string; origin: string },
    advance: (ms: number) => { clock += ms; },
    setRequest: (next: typeof request) => { request = next; },
    switchOwner: (next: string, endpoint = origin) => { owner = next; origin = endpoint; context = { owner: { account: owner, origin }, api, signal: new AbortController().signal }; },
    async part(sequence = 1) {
      const path = join(audioDirectory, `part-${sequence}-${start + sequence * 30000}-${start + 30000 + sequence * 30000}.m4a`);
      await writeFile(`${path}.partial`, Buffer.from('synthetic audio bytes'));
      await rename(`${path}.partial`, path);
      return path;
    },
  };
}
const batches = (f: { calls: Array<{ path: string }> }) => f.calls.filter(c => c.path === '/listening/batches');
const ends = (f: { calls: Array<{ path: string; body: any; family: string | undefined }> }) => f.calls.filter(c => c.path.endsWith('/end'));

test('a Rewind that died while recording is ended on the next launch and its audio is deleted, never uploaded', async t => {
  const f = await fixture(t), store = new RewindStore(f.directory);
  const session = store.create(f.account(), start, start + 3_600_000, 'UTC');
  const folder = store.path(f.account(), session.id);
  await writeFile(join(folder, `part-7-${start + 180_000}-${start + 210_000}.m4a`), 'synthetic audio');
  await mkdir(join(folder, 'pending')); await writeFile(join(folder, 'pending', 'unfinished.m4a'), 'synthetic audio');
  store.heard(session, start + 180_000);
  f.advance(600_000);
  await f.create().resume();
  assert.equal(batches(f).length, 0);
  assert.equal(f.calls.filter(c => c.path === '/listening/sessions').length, 0, 'the session is not registered again');
  assert.equal(ends(f).length, 1);
  assert.equal(ends(f)[0].path, `/listening/sessions/${session.id}/end`);
  assert.deepEqual(ends(f)[0].body, { endedAt: new Date(start + 180_000).toISOString(), reason: 'manual' });
  assert.equal(existsSync(folder), false);
});

test('saved audio of an earlier version is deleted and its session is ended with its pinned owner', async t => {
  const f = await fixture(t), store = new RewindStore(f.directory);
  const family = '7d1f0e2a-3b4c-4d5e-8f60-718293a4b5c6';
  const session = store.create(f.account(), start, start + 3_600_000, 'UTC');
  const folder = store.path(f.account(), session.id);
  const name = `part-2-${start + 30_000}-${start + 60_000}.m4a`;
  await writeFile(join(folder, name), 'synthetic audio');
  await writeFile(join(folder, 'session.json'), JSON.stringify({ ...session, registered: true, ownerId: family, issue: 'upload_failed',
    parts: [{ name, sequence: 2, startedAt: new Date(start + 30_000).toISOString(), endedAt: new Date(start + 60_000).toISOString(), batchId: session.id, segmentId: session.id, bytes: 15, sha256: '0'.repeat(64) }] }));
  await f.create().resume();
  assert.equal(batches(f).length, 0);
  assert.equal(ends(f).length, 1);
  assert.equal(ends(f)[0].family, family);
  assert.equal(ends(f)[0].body.endedAt, new Date(start + 60_000).toISOString());
  assert.equal(existsSync(folder), false);
});

test('an end the earlier version already delivered, one older than a day, and unreadable files are removed without a request', async t => {
  const f = await fixture(t), store = new RewindStore(f.directory);
  const delivered = store.create(f.account(), start, start + 3_600_000, 'UTC');
  const deliveredFolder = store.path(f.account(), delivered.id);
  await writeFile(join(deliveredFolder, 'session.json'), JSON.stringify({ ...store.end(delivered, start + 60_000, 'manual'), endAccepted: true }));
  const old = store.end(store.create(f.account(), start, start + 3_600_000, 'UTC'), start + 60_000, 'manual');
  const unreadable = store.create(f.account(), start, start + 3_600_000, 'UTC');
  await writeFile(join(store.path(f.account(), unreadable.id), 'session.json'), '{');
  await writeFile(join(store.path(f.account(), unreadable.id), `part-1-${start}-${start + 30_000}.m4a`), 'synthetic audio');
  f.advance(3_600_000 + 86_400_000 + 1);
  await f.create().resume();
  assert.equal(f.calls.length, 0);
  assert.deepEqual(await readdir(store.ownerDirectory(f.account())), []);
  assert.equal(existsSync(store.path(f.account(), old.id)), false);
});

test('another account or API origin never sends or deletes this account\'s unsent end', async t => {
  const f = await fixture(t), first = f.create(); await first.start(1); await first.tick(); await f.part(); await first.abandon();
  const store = new RewindStore(f.directory), owner = f.account(), [id] = store.ids(owner);
  f.switchOwner('B'); await f.create().resume();
  assert.equal(f.calls.filter(c => c.owner === 'B').length, 0); assert.ok(store.read(owner, id).ended);
  f.switchOwner('A', 'https://another.invalid'); await f.create().resume();
  assert.equal(ends(f).length, 0); assert.ok(store.read(owner, id).ended);
  f.switchOwner('A', owner.origin); await f.create().resume();
  assert.equal(ends(f).length, 1); assert.equal(batches(f).length, 0);
  assert.deepEqual(store.ids(owner), []);
});

test('relaunch sends a stopped offline recording from its original account with the original timestamps', async t => {
  const f = await fixture(t), store = new RewindStore(f.directory);
  const owner = f.account();
  const draft = store.create(owner, start, start + 3_600_000, 'UTC', { audioChoice: 'delete' });
  const directory = store.path(owner, draft.id);
  await writeFile(join(directory, `part-1-${start}-${start + 30_000}.m4a`), 'synthetic audio');
  store.defer(store.end(draft, start + 35_000, 'manual'));
  f.advance(90_000);
  f.switchOwner('B'); await f.create().resume();
  assert.equal(f.calls.length, 0);
  assert.equal(existsSync(directory), true);
  f.switchOwner('A'); await f.create().resume();
  assert.deepEqual(f.calls.map(({ path }) => path), ['/profile', '/listening/sessions', '/listening/batches', `/listening/sessions/${draft.id}/end`]);
  assert.deepEqual(f.calls[0].body, { rewindAudio: 'delete' });
  assert.equal(f.calls[0].method, 'PATCH');
  assert.equal(f.calls[1].body.startedAt, new Date(start).toISOString());
  assert.equal(batches(f).length, 1);
  assert.deepEqual(ends(f)[0].body, { endedAt: new Date(start + 35_000).toISOString(), reason: 'manual' });
  assert.equal(existsSync(directory), false);
});

test('Mac lists a refused local recording only for its original account and retries the original session', async t => {
  const f = await fixture(t), store = new RewindStore(f.directory), rewind = f.create();
  const session = store.create(f.account(), start, start + 3_600_000, 'UTC', {});
  const audio = join(store.path(f.account(), session.id), `part-1-${start}-${start + 30_000}.m4a`);
  await writeFile(audio, 'synthetic audio');
  store.block(store.defer(store.end(session, start + 30_000, 'manual')), 'plan');
  const scope = { account: 'A', id: session.id };
  assert.deepEqual(rewind.localRecordings(scope), [{
    id: session.id, startedAt: start, endedAt: start + 30_000, blocked: true, syncing: false,
  }]);
  f.setRequest(async () => { throw new ApiError(402, 'Synthetic plan limit'); });
  await assert.rejects(rewind.retryLocal(scope));
  assert.equal(existsSync(audio), true);
  f.switchOwner('B');
  assert.deepEqual(rewind.localRecordings(scope), []);
  assert.throws(() => rewind.deleteLocal(scope));
  assert.equal(existsSync(audio), true);
  f.switchOwner('A');
  f.setRequest(async (_path, body) => ({ session: { id: body?.sessionId, status: 'recording' } }));
  await rewind.retryLocal(scope);
  assert.equal(f.calls.filter(call => call.body?.sessionId === session.id).length, 3);
  assert.deepEqual(rewind.localRecordings(scope), []);
});

test('deleting one Mac recording discards its local audio and sends no request', async t => {
  const f = await fixture(t), store = new RewindStore(f.directory), rewind = f.create();
  const session = store.create(f.account(), start, start + 3_600_000, 'UTC', {});
  await writeFile(join(store.path(f.account(), session.id), `part-1-${start}-${start + 30_000}.m4a`), 'synthetic audio');
  rewind.deleteLocal({ account: 'A', id: session.id });
  assert.deepEqual(store.ids(f.account()), []);
  assert.deepEqual(f.calls, []);
});

test('legacy Group audio waits for an explicit retry under the original owner', async t => {
  const f = await fixture(t), store = new RewindStore(f.directory), rewind = f.create();
  const ownerId = '7d1f0e2a-3b4c-4d5e-8f60-718293a4b5c6';
  const session = store.create(f.account(), start, start + 3_600_000, 'UTC', {});
  const directory = store.path(f.account(), session.id);
  await writeFile(join(directory, 'session.json'), JSON.stringify({ ...session, ownerId }));
  await writeFile(join(directory, `part-1-${start}-${start + 30_000}.m4a`), 'synthetic audio');
  await rewind.resume();
  assert.equal(f.calls.length, 0);
  assert.deepEqual(rewind.localRecordings({ account: 'A' }), []);
  const scope = { account: 'A', ownerId, id: session.id };
  assert.equal(rewind.localRecordings(scope)[0].id, session.id);
  await rewind.retryLocal(scope);
  assert.equal(f.calls.length, 3);
  assert.ok(f.calls.every(call => call.family === ownerId));
});

test('abandonment fences an in-flight upload: no later part, no end from the old login, no audio kept', { timeout: 5_000 }, async t => {
  const f = await fixture(t), entered = deferred(), release = deferred();
  f.setRequest(async (path, body) => { if (path === '/listening/batches') { entered.resolve(); await release.promise; } return { session: { id: body?.sessionId, status: 'recording' } }; });
  const rewind = f.create(); await rewind.start(1); await rewind.tick();
  const first = await f.part(1), second = await f.part(2);
  const tick = rewind.tick();
  try {
    await Promise.race([entered.promise, tick.then(() => assert.fail('the first part never reached the upload'))]);
    await rewind.abandon();
    f.switchOwner('B');
  } finally {
    release.resolve();
    await tick;
  }
  assert.equal(batches(f).length, 1);
  assert.equal(ends(f).length, 0);
  assert.equal(existsSync(first), false); assert.equal(existsSync(second), false);
});

test('a stop during an in-flight upload sends each remaining part once, then the end', { timeout: 5_000 }, async t => {
  const f = await fixture(t), entered = deferred(), release = deferred(), stoppedCapture = deferred();
  const audioStop = f.helper.audioStop.bind(f.helper);
  f.helper.audioStop = async () => {
    const status = await audioStop();
    stoppedCapture.resolve();
    return status;
  };
  f.setRequest(async (path, body) => {
    if (path === '/listening/batches' && body.sequence === 1) { entered.resolve(); await release.promise; }
    return { session: { id: body?.sessionId, status: 'recording' } };
  });
  const rewind = f.create(); await rewind.start(1); await rewind.tick(); await f.part(1);
  const tick = rewind.tick();
  let stopping: ReturnType<DesktopRewind['stop']> | undefined;
  try {
    await Promise.race([entered.promise, tick.then(() => assert.fail('the first part never reached the upload'))]);
    await f.part(2);
    stopping = rewind.stop();
    await Promise.race([stoppedCapture.promise, stopping.then(() => assert.fail('the stop finished without stopping capture'))]);
    assert.equal(rewind.state().status, 'ending');
    assert.equal((await f.helper.audioStatus()).recording, false, 'capture stops without waiting for the upload response');
  } finally {
    release.resolve();
    await tick;
    await stopping;
  }
  assert.equal(rewind.state().status, 'idle');
  assert.deepEqual(batches(f).map(c => (c as any).body.sequence), [1, 2]);
  assert.equal(f.calls.filter(c => c.path === '/listening/sessions').length, 1, 'no final part manifest is sent');
  assert.equal(f.calls.at(-1)!.path.endsWith('/end'), true);
  assert.equal(ends(f).length, 1);
});

test('an identity that cannot be saved makes no server request and starts no capture', async t => {
  const f = await fixture(t, directory => new RewindStore(directory, () => { throw new Error('Disk full'); }));
  await assert.rejects(f.create().start(1), /Disk full/);
  assert.equal(f.calls.length, 0); assert.equal((await f.helper.audioStatus()).recording, false);
});

test('files of versions before per-account storage remain untouched', async t => {
  const f = await fixture(t), legacy = join(f.directory, '00000000-0000-4000-8000-000000000001');
  await mkdir(join(legacy, 'pending'), { recursive: true }); const path = join(legacy, 'pending', 'unfinalized.m4a'); await writeFile(path, 'preserve');
  await f.create().resume();
  assert.equal(await readFile(path, 'utf8'), 'preserve');
  assert.equal(f.calls.length, 0);
});
