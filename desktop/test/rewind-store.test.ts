import assert from 'node:assert/strict';
import test from 'node:test';
import { mkdtempSync, mkdirSync, writeFileSync, existsSync, rmSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { RewindStore, partBytesLimit, writeRewindSession } from '../src/rewind-store';
import { RewindAccount } from '../src/rewind';
const owner = { account: 'synthetic-A', origin: 'https://fixture.invalid' };
const start = 1793923200000;
function fixture(t: any, persist = writeRewindSession) {
  const directory = mkdtempSync(join(tmpdir(), 'rewind-store-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  const store = new RewindStore(directory, persist), session = store.create(owner, start, start + 3600000, 'UTC');
  const folder = store.path(owner, session.id);
  const part = (sequence: number, bytes: number | string = 'synthetic audio') => {
    const name = `part-${sequence}-${start + sequence * 30000}-${start + 30000 + sequence * 30000}.m4a`;
    writeFileSync(join(folder, name), typeof bytes === 'number' ? Buffer.alloc(bytes, 7) : bytes); return name;
  };
  return { store, session, folder, part };
}
test('finished parts are listed in sequence order and unfinished helper output is not a part', t => {
  const f = fixture(t);
  f.part(10); f.part(2); mkdirSync(join(f.folder, 'pending')); writeFileSync(join(f.folder, 'pending', 'unfinished.m4a'), 'x'); writeFileSync(join(f.folder, 'notes.txt'), 'x');
  assert.deepEqual(f.store.parts(f.session).map(part => part.sequence), [2, 10]);
  assert.equal(f.store.audio(f.session, f.store.parts(f.session)[0]).toString(), 'synthetic audio');
});
test('an empty or oversized part is never read for upload', t => {
  const f = fixture(t);
  f.part(1, ''); f.part(2, partBytesLimit + 1); f.part(3, partBytesLimit);
  const [empty, oversized, largest] = f.store.parts(f.session);
  assert.throws(() => f.store.audio(f.session, empty));
  assert.throws(() => f.store.audio(f.session, oversized));
  assert.equal(f.store.audio(f.session, largest).length, partBytesLimit);
});
test('the end is written once, inside the session, and survives later progress writes', t => {
  const f = fixture(t);
  assert.equal(f.store.heard(f.session, start + 60000).heardUntil, start + 60000);
  const ended = f.store.end(f.session, start + 90000, 'duration');
  assert.deepEqual(ended.ended, { at: start + 90000, reason: 'duration' });
  assert.deepEqual(f.store.end(f.session, start + 120000, 'manual').ended, ended.ended, 'a session is never ended twice');
  assert.deepEqual(f.store.heard(f.session, start + 30000).ended, ended.ended);
  assert.equal(f.store.read(owner, f.session.id).heardUntil, start + 60000);
  assert.equal(f.store.end(f.store.create(owner, start, start + 3600000, 'UTC'), start + 7200000, 'manual').ended!.at, start + 3600000);
});
test('dropping the audio keeps only the session record, and removing the session leaves nothing', t => {
  const f = fixture(t);
  const name = f.part(1); mkdirSync(join(f.folder, 'pending')); writeFileSync(join(f.folder, 'pending', 'unfinished.m4a'), 'x');
  f.store.removePart(f.session, f.store.parts(f.session)[0]);
  assert.equal(existsSync(join(f.folder, name)), false);
  f.part(2);
  f.store.dropAudio(f.session);
  assert.deepEqual(readdirSync(f.folder), ['session.json']);
  assert.deepEqual(f.store.ids(owner), [f.session.id]);
  f.store.remove(owner, f.session.id);
  assert.equal(existsSync(f.folder), false);
  assert.deepEqual(f.store.ids(owner), []);
  f.store.dropAudio(f.session);
});
test('a failed write publishes no session record', t => {
  const directory = mkdtempSync(join(tmpdir(), 'rewind-store-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  const store = new RewindStore(directory, () => { throw new Error('Disk full'); });
  assert.throws(() => store.create(owner, start, start + 3600000, 'UTC'), /Disk full/);
  const [id] = store.ids(owner);
  assert.throws(() => store.read(owner, id));
});
test('a record of another account is not read as this account\'s', t => {
  const f = fixture(t), file = join(f.folder, 'session.json');
  writeFileSync(file, JSON.stringify({ ...f.session, owner: { ...owner, account: 'B' } }));
  assert.throws(() => f.store.read(owner, f.session.id));
  assert.deepEqual(f.store.ids({ ...owner, account: 'B' }), []);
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
