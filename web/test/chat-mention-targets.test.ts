import assert from 'node:assert/strict';
import { test } from 'node:test';
import { mentionTargets } from '../src/ChatMentions';
import type { Gadget } from '../src/api/types';

const odie = { pairingId: 'p-1', name: 'odie' } as Gadget;

test('a Family lists the agent and only the Family\'s gadgets', () => {
  assert.deepEqual(mentionTargets('impo', [odie], true), [
    { label: 'impo' },
    { label: 'odie', gadget: { pairingId: 'p-1', scope: 'family' } },
  ]);
});

test('Personal lists the person\'s own gadgets', () => {
  assert.deepEqual(mentionTargets('impo', [odie], false), [{ label: 'odie', gadget: { pairingId: 'p-1', scope: 'personal' } }]);
});
