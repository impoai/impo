import assert from 'node:assert/strict';
import test from 'node:test';
import { rewindCompletion, rewindVisible, rewindEmptyText } from '../src/rewind-completion';

test('zero-evidence missing and failed source sessions remain visible', () => {
  for (const fields of [{ missingBatchCount: 2 }, { transcriptionIncomplete: true }]) {
    const session = { status: 'empty', ...fields };
    assert.equal(rewindVisible(session), true);
    assert.equal(rewindEmptyText(session), 'No transcription is available yet.');
    assert.equal(rewindCompletion(session).sourceIncomplete, true);
  }
});
test('audio that never arrived is reported as not saved, with nothing to sync or retry', () => {
  assert.deepEqual(rewindCompletion({ missingBatchCount: 2 }).messages, ["Some audio didn't reach Impo and wasn't saved."]);
  for (const missingBatchCount of [undefined, null, 0]) {
    const completion = rewindCompletion({ transcriptionIncomplete: true, missingBatchCount });
    assert.deepEqual(completion.messages, ["Some audio couldn't be transcribed. This transcription is incomplete."]);
  }
  for (const session of [{ missingBatchCount: 2 }, { transcriptionIncomplete: true }, { chaptersIncomplete: true }])
    assert.doesNotMatch(rewindCompletion(session).messages.join(' '), /sync|retry/i);
});
test('chapter failure does not imply missing source audio, and no speaker pass is reported', () => {
  const completion = rewindCompletion({ chaptersIncomplete: true, ...{ speakers: { status: 'failed', fallbackReason: 'empty_second_pass' } } });
  assert.equal(completion.sourceIncomplete, false); assert.equal(completion.messages.length, 1);
  assert.match(completion.messages[0], /chapters/);
  assert.doesNotMatch(completion.messages.join(' '), /didn't reach|couldn't be transcribed|[Ss]peaker/);
});
test('independent warnings survive alongside a completed summary', () => {
  const completion = rewindCompletion({ transcriptionIncomplete: true, missingBatchCount: 1, chaptersIncomplete: true });
  assert.equal(completion.messages.length, 2);
  assert.match(completion.messages[0], /wasn't saved/);
});
test('legacy null/absent fields stay compatible without inventing a known gap', () => {
  assert.deepEqual(rewindCompletion({}), { sourceIncomplete: false, messages: [] });
  assert.deepEqual(rewindCompletion({ missingBatchCount: null, chaptersIncomplete: null, transcriptionIncomplete: null }), { sourceIncomplete: false, messages: [] });
  assert.equal(rewindVisible({ status: 'empty' }), false);
  assert.equal(rewindVisible({ status: 'failed' }), true);
  assert.equal(rewindEmptyText({ status: 'empty' }), 'No speech was detected.');
});
