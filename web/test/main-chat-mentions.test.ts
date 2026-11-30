import assert from 'node:assert/strict';
import { test } from 'node:test';
import { IMPO_AGENT_NAME, appendAgentMention, containsAgentMention } from '../../contracts/main-chat-mentions';

test('impo routes both its current and legacy mentions', () => {
  assert.equal(IMPO_AGENT_NAME, 'impo');
  for (const text of ['@impo check this', 'Hey (@IMPO), how is it?', '请@ENO帮我看看。']) {
    assert.equal(containsAgentMention(text), true, text);
  }
  for (const text of ['impo can check this', 'a@impo.com', '@imposter', '@eno-lamp']) {
    assert.equal(containsAgentMention(text), false, text);
  }
});

test('the Agent button leaves a single mention ready for the text that follows', () => {
  for (const [draft, expected] of [
    ['', '@impo '],
    ['Dinner? @', 'Dinner? @impo '],
    ['Dinner? @@', 'Dinner? @@ @impo '],
    ['@ENO', '@ENO '],
    ['Dinner? @impo\n', 'Dinner? @impo\n'],
    ['> @impo said this', '> @impo said this\n@impo '],
  ]) {
    const inserted = appendAgentMention(draft, 'impo');
    assert.equal(inserted, expected);
    assert.equal(appendAgentMention(inserted, 'impo'), inserted);
  }
});
