import assert from 'node:assert/strict';
import test from 'node:test';
import { ApiError } from '../src/api';
import { errorReportingConfig, expectedMainError, processGoneMessage, redactEvent } from '../src/error-reporting';

const dsn = 'https://0123abcd@o1.ingest.us.sentry.io/42';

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
