import assert from 'node:assert/strict';
import test, { type TestContext } from 'node:test';
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { setTimeout as delay } from 'node:timers/promises';
import { MacHelper, checkQuarantine, defaultHelperPath, type MacHelperOptions } from '../src/native/mac-helper';
import * as permissions from '../src/native/mac-permissions';

async function fixture(t: TestContext, overrides: Partial<MacHelperOptions> = {}) {
  const directory = await mkdtemp(join(tmpdir(), 'impo-helper-policy-'));
  const appPath = join(directory, 'Impo Computer Use.app'), dataDir = join(directory, 'state');
  await mkdir(appPath);
  const calls: string[] = [], tokens = new Map<number, string>();
  let launches = 0, failStatus = false;
  const launch: NonNullable<MacHelperOptions['launch']> = async (_path, args) => {
    const port = 12000 + ++launches;
    const tokenFile = args[args.indexOf('--token-file') + 1], portFile = args[args.indexOf('--port-file') + 1];
    tokens.set(port, (await readFile(tokenFile, 'utf8')).trim());
    calls.push(`launch:${port}`);
    await writeFile(portFile, JSON.stringify({ port }));
  };
  const fetcher: typeof fetch = async (input, init) => {
    const url = new URL(String(input));
    assert.equal(new Headers(init?.headers).get('authorization'), `Bearer ${tokens.get(Number(url.port))}`);
    calls.push(`${url.port}:${init?.method}:${url.pathname}`);
    if (url.pathname === '/status' && failStatus) throw new Error('synthetic helper exited');
    return new Response(JSON.stringify(url.pathname === '/status'
      ? { screen: 'granted', accessibility: true, microphone: 'denied', pid: Number(url.port), version: 'synthetic' }
      : { ok: true }), { status: 200 });
  };
  const helper = new MacHelper({ appPath, dataDir, launch, fetch: fetcher, quarantine: () => ({ result: 'none', detail: '' }), ...overrides });
  t.after(async () => { permissions.useHelper(null); await helper.stop(); await rm(directory, { recursive: true, force: true }); });
  return { helper, calls, launch, tokens, dataDir, launches: () => launches, failStatus: () => { failStatus = true; } };
}

test('a configured helper owns permission identity before startup and after transport failure', async t => {
  const f = await fixture(t);
  permissions.useHelper(f.helper);
  assert.equal(permissions.helperInUse(), true);
  assert.equal(permissions.status('screen'), 'not determined');
  assert.equal(permissions.status('accessibility'), 'not determined');
  assert.equal(await f.helper.ready(), true);
  assert.equal(permissions.status('screen'), 'authorized');
  assert.equal(permissions.status('accessibility'), 'authorized');
  f.failStatus(); await assert.rejects(f.helper.status(), /not answering/);
  assert.equal(permissions.status('screen'), 'not determined');
  assert.equal(permissions.status('accessibility'), 'not determined');
  assert.ok(f.helper.lastKnownStatus()?.accessibility, 'Historical grant must not be presented as current');
  assert.equal(f.calls.some(call => call.endsWith(':/request')), false, 'Checking status must not request OS consent');
});

test('quarantine is inspected without changing attributes and does not override an accepted OS launch', async t => {
  const probes: string[][] = [];
  const run = ((command: string, args: string[]) => {
    probes.push([command, ...args]);
    return { status: 0, stdout: 'synthetic retained metadata', stderr: '' };
  }) as Parameters<typeof checkQuarantine>[1];
  const f = await fixture(t, { quarantine: path => checkQuarantine(path, run, 'darwin') });
  assert.equal(await f.helper.ready(), true);
  assert.equal(f.launches(), 1);
  assert.equal(probes.length, 1);
  assert.deepEqual(probes[0].slice(0, 3), ['xattr', '-p', 'com.apple.quarantine']);
  assert.equal(f.helper.cachedStatus()?.screen, 'granted');
  assert.equal(f.calls.some(call => call.endsWith(':/request')), false);
});

test('an OS launch refusal stays actionable and explicit retry bypasses only automatic cooldown', async t => {
  let attempts = 0, allow = false;
  const f = await fixture(t, {
    quarantine: () => ({ result: 'kept', detail: 'retained metadata' }),
    launch: async (path, args) => { attempts++; if (!allow) throw new Error('LaunchServices refused this bundle'); await f.launch(path, args); },
  });
  assert.equal(await f.helper.ready(), false);
  assert.match(f.helper.failure(), /LaunchServices refused/);
  assert.match(f.helper.failure(), /Privacy & Security/);
  assert.match(f.helper.failure(), /Retry Computer Use/);
  assert.equal(await f.helper.ready(), false);
  assert.equal(attempts, 1, 'Background calls keep the retry delay');
  allow = true;
  const first = f.helper.ready({ retry: true }), duplicate = f.helper.ready({ retry: true });
  assert.equal(first, duplicate, 'Explicit retries coalesce instead of spawning duplicate helpers');
  assert.equal(await first, true);
  assert.equal(attempts, 2);
  assert.equal(f.helper.failure(), '');
});

test('a launcher that never answers cannot leave startup pending indefinitely', async t => {
  const f = await fixture(t, { startTimeoutMs: 20, launch: () => new Promise<void>(() => {}) });
  const before = Date.now();
  assert.equal(await f.helper.ready(), false);
  assert.ok(Date.now() - before < 1000);
  assert.match(f.helper.failure(), /launch timed out/);
  assert.equal(f.helper.busy(), false);
  assert.equal(f.helper.running(), false);
});

test('restart waits for initial launch, quits that exact token, and coalesces duplicate recovery', async t => {
  let release!: () => void;
  const pending = new Promise<void>(resolve => { release = resolve; });
  let attempts = 0;
  const f = await fixture(t, { launch: async (path, args) => { if (++attempts === 1) await pending; await f.launch(path, args); } });
  const initial = f.helper.ready();
  await delay(0);
  const first = f.helper.restart(), duplicate = f.helper.restart();
  assert.equal(first, duplicate);
  assert.equal(attempts, 1);
  release();
  assert.equal(await initial, true);
  assert.equal(await first, true);
  assert.equal(attempts, 2);
  assert.ok(f.calls.indexOf('12001:POST:/quit') < f.calls.indexOf('launch:12002'));
  assert.equal(f.helper.cachedStatus()?.pid, 12002);
  assert.equal(new Set(f.tokens.values()).size, 2, 'A restarted helper receives a new private token');
});

test('stop during startup waits and terminates the helper rather than leaving an orphan', async t => {
  let release!: () => void;
  const pending = new Promise<void>(resolve => { release = resolve; });
  const f = await fixture(t, { launch: async (path, args) => { await pending; await f.launch(path, args); } });
  const initial = f.helper.ready();
  const stopping = f.helper.stop();
  release(); await initial; await stopping;
  assert.equal(f.helper.running(), false);
  assert.ok(f.calls.includes('12001:POST:/quit'));
  await assert.rejects(readFile(join(f.dataDir, 'token')), /ENOENT/);
  await assert.rejects(readFile(join(f.dataDir, 'port')), /ENOENT/);
});

test('packaged helper resolution cannot be redirected by a development environment override', () => {
  const env = { IMPO_COMPUTER_USE_APP: '/untrusted/helper.app' };
  assert.equal(defaultHelperPath('/Applications/Impo.app/Contents/MacOS/Impo', true, '/workspace/desktop', env), '/Applications/Impo.app/Contents/Helpers/Impo Computer Use.app');
  assert.equal(defaultHelperPath('/Electron', false, '/workspace/desktop', env), '/untrusted/helper.app');
  assert.equal(defaultHelperPath('/Electron', false, '/workspace/desktop', {}), '/workspace/desktop/mac/computer-use/build.noindex/Impo Computer Use.app');
});
