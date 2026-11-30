import assert from 'node:assert/strict';
import test, { type TestContext } from 'node:test';
import { mkdtemp, mkdir, readFile, rm, symlink, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { randomUUID } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';
import { validateDesktopInput, desktopCapture } from '../../contracts/desktop';
import { DesktopApi } from '../src/api';
import { DeviceRunner, type Invocation, type Execute } from '../src/runner';
import { Receipts } from '../src/storage';
import { readLocal, writeLocal, scopedPath, runCommand } from '../src/files';
import { bundleBuild } from '../src/updater';

test('desktop input validates the exact action shape and bounded payloads', () => {
  assert.deepEqual(validateDesktopInput('impo_desktop_screen', {}), {});
  for (const [name, input] of [
    ['impo_desktop_screen', { path: '/secret' }],
    ['impo_desktop_files', { action: 'write', path: '/a' }],
    ['impo_desktop_files', { action: 'read', path: '/a', content: 'not allowed' }],
    ['impo_desktop_input', { action: 'click', captureId: 'x', x: 10 }],
    ['impo_desktop_input', { action: 'key', captureId: 'x', keys: ['cmd', 'a'], text: 'unexpected' }],
    ['impo_desktop_open', { url: 'file:///secret' }],
    ['impo_desktop_open', { url: 'https://name:password@example.com' }],
    ['impo_desktop_shell', { command: 'x'.repeat(4001), cwd: '/tmp' }],
  ] as const) assert.throws(() => validateDesktopInput(name, input));
  const id = randomUUID();
  assert.deepEqual(desktopCapture({ kind: 'desktop_capture', captureId: randomUUID(), attachmentId: id, path: `/workspace/attachments/${id}/desktop-${id}.png`, width: 100, height: 50, mediaType: 'image/png', expiresAt: new Date().toISOString() }).attachmentId, id);
  assert.throws(() => desktopCapture({ kind: 'desktop_capture', attachmentId: '../../secret' }));
});

test('files reject path escapes, symlinks out of the scope, binary reads and overwrites', async t => {
  const directory = await mkdtemp(join(tmpdir(), 'impo-desktop-files-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const root = join(directory, 'allowed'); await mkdir(root);
  const secret = join(directory, 'secret'); await writeFile(secret, 'private');
  await symlink(secret, join(root, 'link'));
  await assert.rejects(scopedPath(secret, [root]), /outside/);
  await assert.rejects(scopedPath(join(root, 'link'), [root]), /outside/);
  await assert.rejects(scopedPath(join(root, '..', 'secret'), [root], true), /outside/);
  await writeLocal(join(root, 'hello.txt'), 'hello', [root]);
  assert.equal((await readLocal({ action: 'read', path: join(root, 'hello.txt') }, [root])).text, 'hello');
  await assert.rejects(writeLocal(join(root, 'hello.txt'), 'changed', [root]), /EEXIST/);
  assert.equal(await readFile(join(root, 'hello.txt'), 'utf8'), 'hello');
  await writeFile(join(root, 'binary'), Buffer.from([0, 1, 2]));
  await assert.rejects(readLocal({ action: 'read', path: join(root, 'binary') }, [root]), /UTF-8/);
});

test('shell stops the process group on cancellation and excludes provider credentials', async t => {
  if (process.platform === 'win32') return t.skip('POSIX command fixture');
  const directory = await mkdtemp(join(tmpdir(), 'impo-desktop-shell-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  process.env.IMPO_TEST_PROVIDER_SECRET = 'synthetic-secret';
  t.after(() => { delete process.env.IMPO_TEST_PROVIDER_SECRET; });
  const result = await runCommand('printf "%s" "$IMPO_TEST_PROVIDER_SECRET"', directory, [directory], new AbortController().signal);
  assert.equal(result.stdout, '');
  const controller = new AbortController();
  const running = runCommand('sleep 20; touch should-not-exist', directory, [directory], controller.signal);
  await delay(100); controller.abort();
  assert.equal((await running).stopped, true);
  await assert.rejects(readFile(join(directory, 'should-not-exist')), /ENOENT/);
});

async function fixture(t: TestContext) {
  const directory = await mkdtemp(join(tmpdir(), 'impo-desktop-runner-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const invocation: Invocation = { invocationId: randomUUID(), toolCallId: 'call', deviceId: randomUUID(), expiresAt: new Date(Date.now() + 60000).toISOString(), toolName: 'impo_desktop_files', input: { action: 'roots' } };
  const executionId = randomUUID(), receipts = new Receipts(directory);
  const state = { pending: true, lost: false, attempts: 0, results: [] as any[], tools: ['impo_desktop_files'], executions: 0 };
  const api = new DesktopApi('http://127.0.0.1', () => 'synthetic-token', async (url, options) => {
    const path = new URL(String(url)).pathname;
    let data: unknown;
    if (path.endsWith('/register')) data = { deviceId: invocation.deviceId };
    else if (path.endsWith('/tool-invocations')) data = { invocations: state.pending ? [invocation] : [] };
    else if (path.endsWith('/claim')) data = { executionId, expiresAt: invocation.expiresAt };
    else {
      state.attempts++;
      if (state.lost) { state.lost = false; throw new Error('lost acknowledgement'); }
      state.results.push(JSON.parse(String(options?.body))); data = { accepted: true };
    }
    return new Response(JSON.stringify(data), { status: 200 });
  });
  const build = (execute: Execute = async () => { state.executions++; return { roots: ['/synthetic'] }; }) => new DeviceRunner(api, 'installation', receipts, () => state.tools, execute, () => {});
  return { directory, invocation, executionId, receipts, state, api, build };
}
test('lost acknowledgements and restart replay the durable receipt without repeating execution', async t => {
  const f = await fixture(t); f.state.lost = true;
  await assert.rejects(f.build().tick(new AbortController().signal), /lost acknowledgement/);
  assert.equal(f.state.executions, 1);
  await f.build().tick(new AbortController().signal);
  assert.equal(f.state.executions, 1); assert.equal(f.state.results.length, 1);
  assert.equal(f.state.results[0].success, true);
});
test('a crash uncertainty receipt prevents repeating a possible side effect', async t => {
  const f = await fixture(t);
  f.receipts.put(f.invocation.invocationId, { executionId: f.executionId, success: false, error: 'Outcome unknown' });
  await f.build().tick(new AbortController().signal);
  assert.equal(f.state.executions, 0); assert.equal(f.state.results[0].error, 'Outcome unknown');
});
test('revocation prevents posting a saved receipt; account cancellation prevents the next action', async t => {
  const f = await fixture(t), controller = new AbortController();
  const runner = f.build(async () => { f.state.executions++; f.state.tools = []; controller.abort(); return { roots: [] }; });
  await assert.rejects(runner.tick(controller.signal));
  assert.equal(f.state.executions, 1); assert.equal(f.state.results.length, 0);
  await f.build().tick(new AbortController().signal);
  assert.equal(f.state.executions, 1); assert.equal(f.state.results.length, 0);
});
test('corrupt receipt storage fails closed', async t => {
  const f = await fixture(t);
  f.receipts.put(f.invocation.invocationId, { executionId: f.executionId, success: true, output: {} });
  const { readdir } = await import('node:fs/promises');
  const [path] = await readdir(f.directory); await writeFile(join(f.directory, path), '{corrupt');
  await assert.rejects(f.build().tick(new AbortController().signal));
  assert.equal(f.state.executions, 0); assert.equal(f.state.results.length, 0);
});
test('escaped output cannot exceed the API body limit or trigger repeated execution', async t => {
  const f = await fixture(t);
  await f.build(async () => { f.state.executions++; return { text: '\u0001'.repeat(12000) }; }).tick(new AbortController().signal);
  assert.equal(f.state.results[0].success, false);
  assert.match(f.state.results[0].error, /too large/);
  assert.ok(Buffer.byteLength(JSON.stringify(f.state.results[0])) < 64000);
  await f.build().tick(new AbortController().signal);
  assert.equal(f.state.executions, 1);
});

test('a Family invocation reaches the tool with its owner; a Personal or malformed one has none', async t => {
  const f = await fixture(t), family = randomUUID(), seen: (string | undefined)[] = [];
  const run = async (ownerId: unknown) => {
    f.state.pending = true; (f.invocation as any).ownerId = ownerId; f.invocation.invocationId = randomUUID();
    await f.build(async (_n, _i, context) => { seen.push(context.ownerId); f.state.pending = false; return {}; }).tick(new AbortController().signal);
  };
  await run(family.toUpperCase()); await run(undefined); await run('not-an-owner');
  assert.deepEqual(seen, [family, undefined, undefined]);
});
test('a screenshot upload is sent in the invocation owner', async () => {
  const owners: (string | null)[] = [], owner = randomUUID();
  const api = new DesktopApi('http://127.0.0.1', () => 'synthetic-token', async (url, options) => {
    owners.push(new Headers(options?.headers).get('Impo-Owner'));
    return new Response(JSON.stringify({ status: new URL(String(url)).pathname.endsWith('/prepare') ? 'uploaded' : 'ok' }), { status: 200 });
  });
  await api.uploadScreen(Buffer.from('png'), new AbortController().signal, owner);
  await api.uploadScreen(Buffer.from('png'), new AbortController().signal);
  assert.deepEqual(owners, [owner, owner, null, null]);
});

test('update feed uses the bundle build number', () => {
  assert.equal(bundleBuild('<key>CFBundleShortVersionString</key>\n<string>0.1.9</string>\n<key>CFBundleVersion</key>\n\t<string>9</string>'), 9);
  for (const plist of ['', '<key>CFBundleVersion</key><string>0</string>', '<key>CFBundleVersion</key><string>1.2</string>', '<key>CFBundleShortVersionString</key><string>9</string>'])
    assert.equal(bundleBuild(plist), undefined);
});
