import assert from 'node:assert/strict';
import test from 'node:test';
import { mkdtempSync, writeFileSync, existsSync, rmSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { RewindStore, writeRewindManifest } from '../src/rewind-store';
import { RewindAccount } from '../src/rewind';
const owner = { account: 'synthetic-A', origin: 'https://fixture.invalid' };
const start = 1793923200000;
function fixture(t: any, persist = writeRewindManifest) {
  const directory = mkdtempSync(join(tmpdir(), 'rewind-store-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  const store = new RewindStore(directory, persist), session = store.create(owner, start, start + 3600000, 'UTC');
  const path = join(store.path(owner, session.id), `part-1-${start}-${start + 30000}.m4a`);
  writeFileSync(path, 'synthetic audio');
  return { store, session, path };
}
test('receipt persistence followed by a crash recovers cleanup without changing identity', t => {
  let fail = true;
  const f = fixture(t, (path, m) => { writeRewindManifest(path, m); if (m.parts[0]?.receipt && fail) { fail = false; throw new Error('Crash after receipt commit'); } });
  const sealed = f.store.seal(owner, f.session.id), part = sealed.parts[0];
  assert.throws(() => f.store.acknowledge(sealed, part, { status: 'accepted', batchId: part.batchId, streamId: sealed.streamId, sequence: part.sequence }));
  assert.ok(existsSync(f.path));
  const restarted = new RewindStore(f.store.root), recovered = restarted.read(owner, sealed.id);
  assert.equal(recovered.parts[0].batchId, part.batchId); assert.ok(recovered.parts[0].receipt);
  restarted.cleanup(recovered); assert.equal(existsSync(f.path), false);
  const finished = restarted.close(owner, sealed.id, start + 60000);
  assert.deepEqual(finished.batchIds, [part.batchId], 'the final manifest includes already deleted accepted audio');
});
test('a failed manifest write preserves audio and publishes no part identity', t => {
  const f = fixture(t, (path, m) => { if (m.parts.length) throw new Error('Disk full'); writeRewindManifest(path, m); });
  assert.throws(() => f.store.seal(owner, f.session.id), /Disk full/);
  assert.ok(existsSync(f.path)); assert.deepEqual(f.store.read(owner, f.session.id).parts, []);
});
test('changed bytes cannot reuse an old upload identity or receipt', t => {
  const f = fixture(t), sealed = f.store.seal(owner, f.session.id), part = sealed.parts[0];
  writeFileSync(f.path, 'changed audio');
  assert.throws(() => f.store.audio(sealed, part));
  assert.throws(() => f.store.acknowledge(sealed, part, { status: 'accepted', batchId: part.batchId, streamId: sealed.streamId, sequence: part.sequence }));
  assert.equal(readFileSync(f.path, 'utf8'), 'changed audio');
});
test('corrupt owner metadata is retained instead of being adopted by the current account', t => {
  const f = fixture(t), file = join(f.store.path(owner, f.session.id), 'session.json');
  const data = JSON.parse(readFileSync(file, 'utf8')); data.owner.account = 'B'; writeFileSync(file, JSON.stringify(data));
  assert.throws(() => f.store.read(owner, f.session.id));
  assert.equal(f.store.list(owner).unreadable, 1); assert.ok(existsSync(f.path));
});
test('unknown output prevents final-manifest declaration and recursive cleanup', t => {
  const f = fixture(t), unknown = join(f.store.path(owner, f.session.id), 'unrecognized-audio'); writeFileSync(unknown, 'retain');
  const closed = f.store.close(owner, f.session.id, start + 60000);
  assert.equal(closed.batchIds, undefined); assert.equal(f.store.hasUnknown(closed), true);
  f.store.prune({ ...closed, endAccepted: true }); assert.ok(existsSync(unknown)); assert.ok(existsSync(f.path));
});
test('token renewal keeps its owner and revoked contexts cannot make a request', async () => {
  const headers: string[] = [];
  const account = new RewindAccount(owner.origin, owner.account, 'A-one', async (_url, init) => { headers.push(new Headers(init?.headers).get('Authorization')!); return new Response('{}'); });
  await account.api.request('/profile'); account.refresh('A-two'); await account.api.request('/profile'); account.dispose();
  await assert.rejects(account.api.request('/profile')); assert.throws(() => account.refresh('B'));
  assert.deepEqual(headers, ['Bearer A-one', 'Bearer A-two']); assert.deepEqual(account.owner, owner);
});

test('a new login for the same account cannot reuse the old upload epoch', () => {
  const jwt = (sid: string) => `header.${Buffer.from(JSON.stringify({ sub: owner.account, sid })).toString('base64url')}.signature`;
  const account = new RewindAccount(owner.origin, owner.account, jwt('one'));
  assert.equal(account.acceptsRefresh(jwt('one')), true);
  assert.equal(account.acceptsRefresh(jwt('two')), false);
  assert.throws(() => account.refresh(jwt('two')), /login session changed/);
});
