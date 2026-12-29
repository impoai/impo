import assert from 'node:assert/strict';
import { test } from 'node:test';
import { completeChatMention, mentionTargets } from '../src/ChatMentions';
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

test('choosing Impo consumes only the active query and keeps the caret in the message', () => {
  const agent = { label: 'impo' };
  const pick = (before: string, after = '') => completeChatMention(before + after, before.length, agent);
  assert.deepEqual(pick('@'), { text: '', caret: 0 });
  assert.deepEqual(pick('@im', ' tomorrow'), { text: 'tomorrow', caret: 0 });
  assert.deepEqual(pick('📎 @Kim @im', 'po tomorrow'), { text: '📎 @Kim tomorrow', caret: '📎 @Kim '.length });
  assert.deepEqual(pick('\u{20000}@en', 'o, then @odie'), { text: '\u{20000}, then @odie', caret: 2 });
  assert.deepEqual(pick('@impo said\n@', 'keep this'), { text: '@impo said\nkeep this', caret: '@impo said\n'.length });
});

test('people and gadgets keep their visible mentions even if their name is impo', () => {
  const member = { label: 'impo', member: { userId: 'p1', name: 'impo' } };
  assert.deepEqual(completeChatMention('@', 1, member), { text: '@impo ', caret: 6 });
  const gadget = { label: 'impo', gadget: { pairingId: 'g1', scope: 'family' as const } };
  assert.deepEqual(completeChatMention('📎 Ask @impe tomorrow', '📎 Ask @im'.length, gadget), {
    text: '📎 Ask @impo tomorrow', caret: '📎 Ask @impo '.length,
  });
});
