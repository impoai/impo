import assert from 'node:assert/strict';
import test from 'node:test';
import { ImpoClient } from '../src/api/client';
import type { Connector } from '../src/api/types';
import { testSavedCustomConnector } from '../src/custom-connector-control';

const row: Connector = { id: '01234567-89ab-cdef-0123-456789abcdef', toolkit: 'mcp_0123456789abcdef0123456789abcdef', kind: 'custom_mcp', name: 'Synthetic files', featured: false, status: 'connected', revision: 1 };
test('an open custom dialog can retry a transient test failure using the recovered revision', async () => {
  const requests: { method: string; revision?: number }[] = [];
  let serverRevision = 1, attempts = 0;
  const api = new ImpoClient('alice', async () => 'synthetic-only', async (url, init) => {
    const method = init?.method ?? 'GET';
    const body = init?.body ? JSON.parse(String(init.body)) as { expectedRevision: number } : undefined;
    requests.push({ method, ...(body ? { revision: body.expectedRevision } : {}) });
    assert.equal(String(url), `/api/v1/connectors/custom/${row.id}${method === 'POST' ? '/test' : ''}`);
    if (method === 'GET') return Response.json({ ...row, revision: serverRevision, error: 'Synthetic transient failure' });
    assert.equal(body?.expectedRevision, serverRevision);
    serverRevision++; attempts++;
    if (attempts === 1) return Response.json({ error: { code: 'mcp_unreachable', message: 'Synthetic transient failure', retryable: false } }, { status: 422 });
    return Response.json({ connector: { ...row, revision: serverRevision } });
  });
  // This is the dialog's mounted state, retained between two explicit button presses.
  let current = row;
  const failed = await testSavedCustomConnector(api, current.id!, current.revision);
  assert.ok(failed.error); assert.equal(attempts, 1, 'The failed command is never retried automatically');
  if (failed.connector) current = failed.connector;
  assert.equal(current.revision, 2);
  const retried = await testSavedCustomConnector(api, current.id!, current.revision);
  assert.equal(retried.error, undefined); assert.equal(retried.connector?.revision, 3);
  assert.deepEqual(requests, [{ method: 'POST', revision: 1 }, { method: 'GET' }, { method: 'POST', revision: 2 }]);
});

test('a failed status recovery preserves the original error and does not resend a probe', async () => {
  let posts = 0;
  const api = new ImpoClient('alice', async () => 'synthetic-only', async (_url, init) => {
    if (init?.method === 'POST') { posts++; return Response.json({ error: { code: 'mcp_auth_required', message: 'Synthetic rejected credentials' } }, { status: 422 }); }
    throw new Error('Synthetic offline read');
  });
  const result = await testSavedCustomConnector(api, row.id!, row.revision);
  assert.equal(result.connector, undefined); assert.match(String(result.error), /Synthetic rejected credentials/); assert.equal(posts, 1);
});
