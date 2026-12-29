import assert from 'node:assert/strict';
import test from 'node:test';
import { ApiError, DesktopApi } from '../src/api';
import { errorReportingConfig, expectedMainError, hangBucket, processGoneMessage, redactEvent, windowHangMessage, windowHangTracker } from '../src/error-reporting';

const dsn = 'https://0123abcd@o1.ingest.us.sentry.io/42';

test('a plain gateway error uses generic user text and keeps the status for diagnostics', async () => {
  const api = new DesktopApi('https://impo.ai', () => 'fixture-token', async () =>
    new Response('504 Gateway Timeout', { status: 504 }));
  await assert.rejects(api.request('/profile'), (error: unknown) => {
    assert.ok(error instanceof ApiError);
    assert.equal(error.message, "Impo couldn't complete the request. Try again.");
    assert.equal(error.status, 504);
    assert.deepEqual(redactEvent({ type: undefined }, error).tags, { 'http.status_code': 504 });
    return true;
  });
});

test('only a packaged release build with a DSN reports, as impo-desktop@<version>', () => {
  assert.deepEqual(errorReportingConfig(true, { impoSentryDsn: dsn }, '0.1.84'),
    { dsn, release: 'impo-desktop@0.1.84', environment: 'production' });
  assert.equal(errorReportingConfig(false, { impoSentryDsn: dsn }, '0.1.84'), undefined);
  for (const metadata of [undefined, null, {}, { impoSentryDsn: '' }, { impoSentryDsn: 'http://0123abcd@o1.ingest.us.sentry.io/42' }, { impoSentryDsn: 42 }])
    assert.equal(errorReportingConfig(true, metadata, '0.1.84'), undefined);
});

test('aborts, expired sign-ins and network drops are not reported; other failures are', () => {
  assert.equal(expectedMainError(new DOMException('aborted', 'AbortError')), true);
  assert.equal(expectedMainError(new DOMException('signal timed out', 'TimeoutError')), true);
  assert.equal(expectedMainError(new ApiError(401, 'Impo API returned 401')), true);
  assert.equal(expectedMainError(new TypeError('fetch failed')), true);
  assert.equal(expectedMainError(new ApiError(500, 'Impo API returned 500')), false);
  assert.equal(expectedMainError(new TypeError("Cannot read properties of undefined (reading 'id')")), false);
  assert.equal(expectedMainError(new Error('fetch failed')), false);
  assert.equal(expectedMainError('fetch failed'), false);
});

test('reports keep error types and stack frames but no message text or personal data', () => {
  const frames = [{ filename: 'app:///build/desktop/src/files.js', function: 'readLocal', lineno: 3, colno: 9 }];
  const mechanism = { type: 'auto.node.onunhandledrejection', handled: false };
  const event = redactEvent({
    type: undefined,
    message: "ENOENT: no such file or directory, open '/Users/person/Notes/diagnosis.txt'",
    logentry: { message: 'Read %s', params: ['/Users/person/Notes/diagnosis.txt'] },
    exception: { values: [{ type: 'Error', value: "ENOENT: no such file or directory, open '/Users/person/Notes/diagnosis.txt'", mechanism, stacktrace: { frames } }, { type: 'TypeError' }] },
    user: { id: 'acct-1', email: 'person@example.com', ip_address: '203.0.113.9' },
  });
  assert.deepEqual(event.exception?.values, [{ type: 'Error', value: '[redacted]', mechanism, stacktrace: { frames } }, { type: 'TypeError' }]);
  assert.equal('message' in event, false);
  assert.equal('logentry' in event, false);
  assert.deepEqual(event.user, { id: 'acct-1' });
  assert.equal(JSON.stringify(event).match(/person|diagnosis|203\.0/i), null);
});

test('a crash event keeps only its process type, exit reason and exit code', () => {
  for (const [process, reason, code] of [['renderer', 'crashed', 11], ['GPU', 'oom', -536870904], ['Sandbox helper', 'launch-failed', 1]] as const) {
    const message = processGoneMessage(process, reason, code);
    assert.equal(redactEvent({ type: undefined, message }).message, message);
  }
  assert.equal(processGoneMessage('renderer', 'crashed', 11), 'renderer process crashed (exit code 11)');
  for (const message of ['renderer process crashed (exit code 11) /Users/person', "renderer process crashed: 'Draft' (exit code 1)", 'my renderer process note'])
    assert.equal('message' in redactEvent({ type: undefined, message }), false);
});

test('a window hang is one warning per kind, closed by one info event with its duration', () => {
  let now = 1_000;
  const hangs = windowHangTracker('main', () => now);
  assert.equal(hangs.responsive(), undefined);
  assert.deepEqual(hangs.unresponsive(), {
    message: 'main window unresponsive', level: 'warning', tags: { 'window.kind': 'main' }, fingerprint: ['window-unresponsive', 'main'],
  });
  now = 4_000;
  assert.equal(hangs.unresponsive(), undefined);
  now = 13_400;
  assert.deepEqual(hangs.responsive(), {
    message: 'main window responsive', level: 'info', tags: { 'window.kind': 'main', 'hang.seconds': '5-30' },
    contexts: { hang: { seconds: 12 } }, fingerprint: ['window-responsive', 'main'],
  });
  assert.equal(hangs.responsive(), undefined);
  assert.deepEqual(windowHangTracker('file-viewer', () => 0).unresponsive()?.fingerprint, ['window-unresponsive', 'file-viewer']);
  assert.deepEqual([0, 4, 5, 29, 30, 119, 120, 900].map(hangBucket), ['0-5', '0-5', '5-30', '5-30', '30-120', '30-120', '120+', '120+']);
});

test('hang messages survive redaction; look-alikes do not', () => {
  for (const message of [windowHangMessage('main', 'unresponsive'), windowHangMessage('file-viewer', 'responsive')])
    assert.equal(redactEvent({ type: undefined, message }).message, message);
  for (const message of ['main window unresponsive: Draft', 'settings window unresponsive', 'main window responsive /Users/person'])
    assert.equal('message' in redactEvent({ type: undefined, message }), false);
});

test('a native crash keeps only fixed crashpad annotations and the crashed page origin', () => {
  const event = redactEvent({
    type: undefined, level: 'fatal', platform: 'native',
    contexts: { electron: {
      crashed_url: 'https://impo.ai/app/chat/conv_123?draft=private', details: { reason: 'crashed', exitCode: 11 },
      'crashpad.process_type': 'renderer', 'crashpad.ver': '44.6.0', 'crashpad.plat': 'OS X',
      'crashpad.switch-1': '--user-data-dir=/Users/person/Library/Application Support/Impo', 'crashpad.num-switches': '9',
      'crashpad.url-chunk-1': 'https://impo.ai/app/chat/conv_123',
    } },
  });
  assert.deepEqual(event.contexts?.electron, {
    crashed_url: 'https://impo.ai', details: { reason: 'crashed', exitCode: 11 },
    'crashpad.process_type': 'renderer', 'crashpad.ver': '44.6.0', 'crashpad.plat': 'OS X',
  });
  assert.equal(JSON.stringify(event).match(/person|conv_123|draft/), null);
  assert.equal(redactEvent({ type: undefined, contexts: { electron: { crashed_url: 'app:///build/web/index.html#/chat/1' } } }).contexts?.electron?.crashed_url, 'app:');
  assert.equal(redactEvent({ type: undefined, contexts: { electron: { crashed_url: 'not a url' } } }).contexts?.electron?.crashed_url, 'unknown');
});
