import assert from 'node:assert/strict';
import test, { type TestContext } from 'node:test';
import { mkdtemp, rm } from 'node:fs/promises';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { randomUUID } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';
import { ChangeStream, SseParser, backoffDelay, parseNotice, wakesDevice } from '../src/events';
import { DesktopApi } from '../src/api';
import { DeviceRunner, type Invocation } from '../src/runner';
import { Receipts } from '../src/storage';

test('SSE framing joins chunks and skips keepalive comments', () => {
  const parser = new SseParser();
  assert.deepEqual(parser.push('event: version\ndata: {"vers'), []);
  assert.deepEqual(parser.push('ion":4}\n\n: keepalive\n\nevent: changed\r\ndata: {"version":5,"resources":[]}\r\n\r\n'), [
    { event: 'version', data: '{"version":4}' },
    { event: 'changed', data: '{"version":5,"resources":[]}' },
  ]);
  assert.deepEqual(parseNotice({ event: 'changed', data: '{"version":6,"resources":["deviceInvocations"],"deviceId":"d"}' }),
    { kind: 'changed', version: 6, resources: ['deviceInvocations'], deviceId: 'd' });
  assert.equal(parseNotice({ event: 'changed', data: '{"version":6}' }), undefined);
});

test('only this device\'s invocation notices, everything notices and connections wake the runner', () => {
  assert.equal(wakesDevice({ kind: 'version', version: 3 }, 9, 'd'), true);
  assert.equal(wakesDevice({ kind: 'changed', version: 10, resources: ['deviceInvocations'], deviceId: 'd' }, 9, 'd'), true);
  assert.equal(wakesDevice({ kind: 'changed', version: 10, resources: ['deviceInvocations'], deviceId: 'other' }, 9, 'd'), false);
  assert.equal(wakesDevice({ kind: 'changed', version: 10, resources: ['today', 'readState'] }, 9, 'd'), false);
  assert.equal(wakesDevice({ kind: 'changed', version: 10, resources: [] }, 9, 'd'), true);
  assert.equal(wakesDevice({ kind: 'changed', version: 9, resources: ['deviceInvocations'], deviceId: 'd' }, 9, 'd'), false);
  assert.deepEqual([0, 1, 2, 4, 5, 9].map(backoffDelay), [1000, 2000, 4000, 16000, 30000, 30000]);
});

test('the stream wakes on connect and on matching notices, and reconnects with backoff', async () => {
  const scripts = [
    ['event: version\ndata: {"version":1}\n\n', 'event: changed\ndata: {"version":2,"resources":["deviceInvocations"],"deviceId":"d"}\n\n',
      'event: changed\ndata: {"version":3,"resources":["deviceInvocations"],"deviceId":"x"}\n\n'],
    [': keepalive\n\nevent: version\ndata: {"version":3}\n\n'],
  ];
  const auth: string[] = [], waits: number[] = [];
  let wakes = 0;
  const stream = new ChangeStream({
    origin: 'http://127.0.0.1', token: () => 'tok', deviceId: () => 'd', wake: () => { wakes++; },
    wait: async ms => { waits.push(ms); await delay(5); },
    fetcher: (async (url: string | URL | Request, init?: RequestInit) => {
      assert.equal(String(url), 'http://127.0.0.1/api/v1/events');
      auth.push(new Headers(init?.headers).get('Authorization')!);
      const script = scripts.shift();
      if (!script) return new Promise<Response>(() => {});
      return new Response(new ReadableStream({ start(c) { for (const part of script) c.enqueue(new TextEncoder().encode(part)); c.close(); } }),
        { headers: { 'content-type': 'text/event-stream' } });
    }) as typeof fetch,
  });
  await delay(60);
  stream.close();
  assert.deepEqual(auth, ['Bearer tok', 'Bearer tok', 'Bearer tok']);
  // version 1, notice 2 for d; not 3 for x; the reconnect's version.
  assert.equal(wakes, 3);
  assert.deepEqual(waits, [1000, 1000]);
});

async function fixture(t: TestContext) {
  const directory = await mkdtemp(join(tmpdir(), 'impo-desktop-events-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const deviceId = randomUUID();
  const calls: string[] = [];
  let invocations: Invocation[] = [];
  const api = new DesktopApi('http://127.0.0.1', () => 'synthetic-token', async url => {
    const path = new URL(String(url)).pathname;
    calls.push(path.split('/').at(-1)!);
    const data = path.endsWith('/register') ? { deviceId } : path.endsWith('/tool-invocations') ? { invocations } : {};
    return new Response(JSON.stringify(data), { status: 200 });
  });
  const tools = ['impo_desktop_files'];
  const runner = new DeviceRunner(api, 'installation', new Receipts(directory), () => tools, async () => ({}), () => {});
  return { runner, calls, tools, set: (value: Invocation[]) => { invocations = value; } };
}

test('the runner fetches pending invocations only when registered or woken, never on its own', async t => {
  const f = await fixture(t), signal = new AbortController().signal;
  await f.runner.tick(signal);
  assert.deepEqual(f.calls, ['register', 'tool-invocations']);
  // Idle ticks reach no server.
  assert.equal(f.runner.due(), false);
  await f.runner.tick(signal); await f.runner.tick(signal);
  assert.deepEqual(f.calls, ['register', 'tool-invocations']);
  f.runner.wake();
  assert.equal(f.runner.due(), true);
  await f.runner.tick(signal);
  assert.deepEqual(f.calls, ['register', 'tool-invocations', 'tool-invocations']);
  // A changed tool set registers again and then reads what may wait for it.
  f.tools.push('impo_desktop_open');
  await f.runner.tick(signal);
  assert.deepEqual(f.calls.slice(3), ['register', 'tool-invocations']);
});

test('a failed read is retried after a backoff, not on the next tick', async t => {
  const directory = await mkdtemp(join(tmpdir(), 'impo-desktop-events-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  let fail = true, reads = 0;
  const api = new DesktopApi('http://127.0.0.1', () => 'synthetic-token', async url => {
    const path = new URL(String(url)).pathname;
    if (path.endsWith('/register')) return new Response(JSON.stringify({ deviceId: 'd' }), { status: 200 });
    reads++;
    return fail ? new Response('{}', { status: 503 }) : new Response(JSON.stringify({ invocations: [] }), { status: 200 });
  });
  const runner = new DeviceRunner(api, 'installation', new Receipts(directory), () => ['impo_desktop_files'], async () => ({}), () => {});
  const signal = new AbortController().signal;
  await assert.rejects(runner.tick(signal));
  assert.equal(reads, 1);
  assert.equal(runner.due(), false);
  await runner.tick(signal);
  assert.equal(reads, 1);
  // A notice clears the backoff.
  fail = false; runner.wake();
  await runner.tick(signal);
  assert.equal(reads, 2);
});

test('a deviceInvocations notice during an execution cancels it once the call is no longer pending', async t => {
  const directory = await mkdtemp(join(tmpdir(), 'impo-desktop-events-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const invocation: Invocation = { invocationId: randomUUID(), toolCallId: 'call', deviceId: 'd', expiresAt: new Date(Date.now() + 60000).toISOString(), toolName: 'impo_desktop_files', input: { action: 'roots' } };
  let pending = true, reads = 0;
  const results: any[] = [];
  const api = new DesktopApi('http://127.0.0.1', () => 'synthetic-token', async (url, options) => {
    const path = new URL(String(url)).pathname;
    let data: unknown = {};
    if (path.endsWith('/register')) data = { deviceId: 'd' };
    else if (path.endsWith('/tool-invocations')) { reads++; data = { invocations: pending ? [invocation] : [] }; }
    else if (path.endsWith('/claim')) data = { executionId: randomUUID(), expiresAt: invocation.expiresAt };
    else results.push(JSON.parse(String(options?.body)));
    return new Response(JSON.stringify(data), { status: 200 });
  });
  let started!: () => void;
  const running = new Promise<void>(resolve => { started = resolve; });
  const runner = new DeviceRunner(api, 'installation', new Receipts(directory), () => ['impo_desktop_files'], async (_name, _input, context) => {
    started();
    await new Promise((_resolve, reject) => context.signal.addEventListener('abort', () => reject(context.signal.reason), { once: true }));
    return {};
  }, () => {});
  const tick = runner.tick(new AbortController().signal);
  await running;
  // Idle during the execution: no read until a notice.
  await delay(30);
  assert.equal(reads, 1);
  // A notice while the call is still pending changes nothing.
  runner.wake(); await delay(10);
  assert.equal(reads, 2);
  pending = false; runner.wake();
  await tick;
  assert.equal(reads, 3);
  assert.equal(results.length, 1);
  assert.equal(results[0].success, false);
  assert.match(results[0].error, /Execution stopped/);
});
