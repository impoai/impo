import assert from 'node:assert/strict';
import test, { type TestContext } from 'node:test';
import { mkdtemp, writeFile, rm, mkdir, readFile, readdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { DesktopRewind } from '../src/rewind';
import { ApiError } from '../src/api';
import { RewindStore, writeRewindManifest } from '../src/rewind-store';

function deferred() { let resolve!: () => void; const promise = new Promise<void>(r => { resolve = r; }); return { promise, resolve }; }
async function fixture(t: TestContext, store?: (directory: string) => RewindStore) {
  const directory = await mkdtemp(join(tmpdir(), 'rewind-recovery-'));
  let owner = 'A', origin = 'https://fixture.invalid', audioDirectory = '', recording = false;
  let request: (path: string, body: any) => Promise<any> = async (_path, body) => ({ batchId: body?.batchId, streamId: body?.streamId, sequence: body?.sequence, status: 'accepted', session: { id: body?.sessionId } });
  const calls: Array<{ owner: string; path: string; body: any }> = [];
  const api: any = { get origin() { return origin; }, async request(path: string, body: any) { calls.push({ owner, path, body }); return request(path, body); } };
  let context: any = { owner: { account: owner, origin }, api, signal: new AbortController().signal };
  const helper: any = {
    async ready() { return true; }, failure() { return ''; },
    async status() { return { screen: 'granted', microphone: 'granted', accessibility: true }; },
    async audioStart(path: string) { audioDirectory = path; recording = true; return this.audioStatus(); },
    async audioStatus() { return { recording, level: 0, system_audio: 'on', microphone: 'on' }; },
    async audioStop() { recording = false; return this.audioStatus(); },
  };
  const instances: DesktopRewind[] = [];
  const create = () => { const rewind = new DesktopRewind({ helper, account: () => context, directory, store: store?.(directory) }); instances.push(rewind); return rewind; };
  t.after(async () => { for (const rewind of instances) await rewind.abandon(); await rm(directory, { recursive: true, force: true }); });
  return { directory, helper, create, calls,
    setRequest: (next: typeof request) => { request = next; },
    switchOwner: (next: string, endpoint = origin) => { owner = next; origin = endpoint; context = { owner: { account: owner, origin }, api, signal: new AbortController().signal }; },
    async part(sequence = 1) { const path = join(audioDirectory, `part-${sequence}-${1793923200000 + sequence * 30000}-${1793923230000 + sequence * 30000}.m4a`); await writeFile(path, Buffer.from('synthetic audio bytes')); return path; },
  };
}
const receipt = (body: any) => ({ batchId: body.batchId, streamId: body.streamId, sequence: body.sequence, status: 'accepted' });
async function recover(rewind: DesktopRewind) {
  await rewind.retryUploads();
}

test('R5: uncertain accepted upload keeps the exact identity and bytes after restart', async t => {
  const f = await fixture(t); let lost = true;
  f.setRequest(async (path, body) => { if (path === '/listening/batches' && lost) { lost = false; throw new Error('Accepted, response lost'); } return { ...receipt(body ?? {}), session: { id: body?.sessionId } }; });
  const first = f.create(); await first.start(1); const path = await f.part(); await first.tick();
  assert.ok(existsSync(path)); await first.abandon();
  await recover(f.create());
  const uploads = f.calls.filter(c => c.path === '/listening/batches');
  assert.equal(uploads.length, 2); assert.deepEqual(uploads[1].body, uploads[0].body);
  assert.equal(existsSync(path), false);
});

test('R6: other accounts and API origins never upload or delete retained audio', async t => {
  const f = await fixture(t), first = f.create(); await first.start(1); const path = await f.part(); await first.abandon();
  f.switchOwner('B'); await recover(f.create());
  assert.equal(f.calls.filter(c => c.path === '/listening/batches').length, 0); assert.ok(existsSync(path));
  f.switchOwner('A', 'https://another.invalid'); await recover(f.create());
  assert.equal(f.calls.filter(c => c.path === '/listening/batches').length, 0); assert.ok(existsSync(path));
});

test('a mismatched accepted receipt never removes its local audio', async t => {
  const f = await fixture(t); f.setRequest(async (path, body) => path === '/listening/batches' ? { ...receipt(body), streamId: 'wrong' } : { session: { id: body?.sessionId } });
  const rewind = f.create(); await rewind.start(1); const path = await f.part(); await rewind.tick();
  assert.ok(existsSync(path)); assert.equal(rewind.state().uploaded, 0);
});

test('R6: abandonment fences an in-flight response and every subsequent part', async t => {
  const f = await fixture(t), entered = deferred(), release = deferred();
  f.setRequest(async (path, body) => { if (path === '/listening/batches') { entered.resolve(); await release.promise; } return { ...receipt(body ?? {}), session: { id: body?.sessionId } }; });
  const rewind = f.create(); await rewind.start(1); const first = await f.part(1), second = await f.part(2);
  const tick = rewind.tick(); await entered.promise; await rewind.abandon(); f.switchOwner('B'); release.resolve(); await tick;
  assert.equal(f.calls.filter(c => c.path === '/listening/batches').length, 1);
  assert.ok(existsSync(first)); assert.ok(existsSync(second));
});

test('an acknowledged session that disappears is never registered again', async t => {
  const f = await fixture(t), rewind = f.create(); await rewind.start(1); const path = await f.part();
  f.setRequest(async () => { throw new ApiError(409, 'Session gone', 'session_unknown'); });
  await rewind.tick(); await rewind.tick();
  assert.equal(f.calls.filter(c => c.path === '/listening/sessions').length, 1);
  assert.ok(existsSync(path));
});

for (const code of ['expired', 'batch_deleted']) test(`410 ${code} only permits exact owned deletion`, async t => {
  const f = await fixture(t), rewind = f.create(); await rewind.start(1); const path = await f.part();
  f.setRequest(async () => { throw new ApiError(410, 'Gone', code); });
  await rewind.tick();
  assert.equal(existsSync(path), code !== 'batch_deleted');
});

test('legacy directories and unknown helper output remain untouched', async t => {
  const f = await fixture(t), legacy = join(f.directory, '00000000-0000-4000-8000-000000000001');
  await mkdir(join(legacy, 'pending'), { recursive: true }); const path = join(legacy, 'pending', 'unfinalized.m4a'); await writeFile(path, 'preserve');
  await recover(f.create());
  assert.equal(await readFile(path, 'utf8'), 'preserve');
});

test('capture stop during an uncertain upload includes the last part before ending', async t => {
  const f = await fixture(t), entered = deferred(), release = deferred();
  f.setRequest(async (path, body) => {
    if (path === '/listening/batches' && body.sequence === 1) { entered.resolve(); await release.promise; }
    return { ...receipt(body ?? {}), session: { id: body?.sessionId } };
  });
  const rewind = f.create(); await rewind.start(1); await f.part(1);
  const tick = rewind.tick(); await entered.promise; await f.part(2);
  const stopping = rewind.stop();
  await new Promise(resolve => setTimeout(resolve, 5));
  assert.equal(f.helper ? rewind.state().status : '', 'idle', 'capture stops without waiting for the upload response');
  release.resolve(); await tick; await stopping;
  const uploads = f.calls.filter(c => c.path === '/listening/batches'); assert.deepEqual(uploads.map(c => c.body.sequence), [1, 2]);
  const finalManifest = f.calls.find(c => c.path === '/listening/sessions' && c.body.batchIds);
  assert.equal(finalManifest?.body.existingOnly, true);
  assert.deepEqual(finalManifest?.body.batchIds.slice().sort(), uploads.map(c => c.body.batchId).sort());
  assert.ok(f.calls.findIndex(c => c.path.endsWith('/end')) > f.calls.findIndex(c => c.path === '/listening/batches' && c.body.sequence === 2));
});

for (const [status, code] of [[404, 'session_unknown'], [410, 'session_deleted']] as const) test(`a ${code} final-manifest target never falls back to a creating registration`, async t => {
  const f = await fixture(t), rewind = f.create(); await rewind.start(1); const path = await f.part();
  f.setRequest(async (path, body) => { if (path === '/listening/sessions' && body.existingOnly) throw new ApiError(status, 'Deleted', code); return { ...receipt(body ?? {}), session: { id: body?.sessionId } }; });
  await rewind.stop(); await rewind.retryUploads();
  const starts = f.calls.filter(c => c.path === '/listening/sessions');
  assert.equal(starts.filter(c => !c.body.existingOnly).length, 1);
  assert.equal(starts.filter(c => c.body.existingOnly).length, 1);
  assert.ok(existsSync(path)); assert.equal(rewind.state().recovery?.blockedSessions, 1);
});

test('an unpersisted initial identity cannot make a server request or start capture', async t => {
  const f = await fixture(t, directory => new RewindStore(directory, () => { throw new Error('Disk full'); }));
  await assert.rejects(f.create().start(1), /Disk full/);
  assert.equal(f.calls.length, 0); assert.equal((await f.helper.audioStatus()).recording, false);
});

test('a part identity write failure cannot publish audio under an ephemeral ID', async t => {
  const f = await fixture(t, directory => new RewindStore(directory, (path, m) => {
    if (m.parts.length) throw new Error('Disk full'); writeRewindManifest(path, m);
  }));
  const rewind = f.create(); await rewind.start(1); const path = await f.part(); await rewind.tick();
  assert.equal(f.calls.filter(c => c.path === '/listening/batches').length, 0); assert.ok(existsSync(path));
});

test('a crash after the end receipt is persisted replays only local cleanup', async t => {
  let interrupted = false;
  class InterruptedStore extends RewindStore {
    override prune(manifest: Parameters<RewindStore['prune']>[0]) {
      if (!interrupted) { interrupted = true; throw new Error('Crash before pruning'); }
      super.prune(manifest);
    }
  }
  const f = await fixture(t, directory => new InterruptedStore(directory));
  const rewind = f.create(); await rewind.start(1); await f.part(); await rewind.stop();
  const before = f.calls.length; await f.create().retryUploads();
  assert.equal(f.calls.length, before, 'a durable end receipt does not need another server request');
});

test('an automatic tick coalesced with explicit recovery does not repeatedly retry a blocked part', async t => {
  const f = await fixture(t), entered = deferred(), release = deferred();
  let attempts = 0;
  f.setRequest(async (path, body) => {
    if (path !== '/listening/batches') return { session: { id: body?.sessionId } };
    attempts++;
    if (attempts === 2) { entered.resolve(); await release.promise; }
    return { ...receipt(body), streamId: 'mismatched' };
  });
  const rewind = f.create(); await rewind.start(1); const path = await f.part(); await rewind.tick();
  const retry = rewind.retryUploads(); await entered.promise;
  const automatic = rewind.tick(); await new Promise(resolve => setImmediate(resolve));
  release.resolve(); await retry; await automatic;
  assert.equal(attempts, 2, 'one explicit retry does not make later automatic passes bypass the block');
  assert.ok(existsSync(path));
});

test('an old server rejecting existingOnly keeps audio until a compatible retry', async t => {
  const f = await fixture(t), rewind = f.create(); await rewind.start(1); const path = await f.part();
  const original = await readFile(path);
  let oldServer = true;
  f.setRequest(async (path, body) => {
    if (path === '/listening/sessions' && body.existingOnly && oldServer) throw new ApiError(400, 'Unknown field', 'invalid_request');
    return { ...receipt(body ?? {}), session: { id: body?.sessionId } };
  });
  await rewind.stop(); await rewind.retryUploads();
  assert.deepEqual(await readFile(path), original);
  assert.equal(f.calls.filter(c => c.path === '/listening/batches').length, 0);
  const updates = f.calls.filter(c => c.path === '/listening/sessions' && c.body.existingOnly);
  assert.equal(updates.length, 2); assert.deepEqual(updates[0].body, updates[1].body);
  oldServer = false; await rewind.retryUploads();
  assert.equal(existsSync(path), false);
  const starts = f.calls.filter(c => c.path === '/listening/sessions');
  assert.equal(starts.filter(c => !c.body.existingOnly).length, 1, 'never fall back to a creating request');
  assert.deepEqual(starts.at(-1)!.body, updates[0].body);
});
