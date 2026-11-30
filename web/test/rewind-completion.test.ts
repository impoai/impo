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
test('upload guidance is only for known missing declared batches', () => {
  assert.match(rewindCompletion({ missingBatchCount: 2 }).messages[0], /device that recorded it/);
  for (const missingBatchCount of [undefined, null, 0]) {
    const completion = rewindCompletion({ transcriptionIncomplete: true, missingBatchCount });
    assert.equal(completion.messages.length, 1);
    assert.match(completion.messages[0], /couldn't be transcribed/);
    assert.doesNotMatch(completion.messages[0], /Sync/);
  }
});
test('chapter failure and speaker fallback do not imply missing source audio', () => {
  const completion = rewindCompletion({ chaptersIncomplete: true, speakers: { fallbackReason: 'empty_second_pass' } });
  assert.equal(completion.sourceIncomplete, false); assert.equal(completion.messages.length, 2);
  assert.match(completion.messages[0], /chapters/); assert.match(completion.messages[1], /original transcription/);
  assert.doesNotMatch(completion.messages.join(' '), /hasn't reached|couldn't be transcribed/);
});
test('all three independent warnings survive alongside a completed summary', () => {
  const completion = rewindCompletion({ transcriptionIncomplete: true, missingBatchCount: 1, chaptersIncomplete: true, speakers: { fallbackReason: 'empty_second_pass' } });
  assert.equal(completion.messages.length, 3);
  assert.match(completion.messages[0], /Sync/);
});
test('legacy null/absent fields stay compatible without inventing a known gap', () => {
  assert.deepEqual(rewindCompletion({}), { sourceIncomplete: false, messages: [] });
  assert.deepEqual(rewindCompletion({ missingBatchCount: null, chaptersIncomplete: null, transcriptionIncomplete: null, speakers: null }), { sourceIncomplete: false, messages: [] });
  assert.equal(rewindVisible({ status: 'empty' }), false);
  assert.equal(rewindVisible({ status: 'failed' }), true);
  assert.equal(rewindEmptyText({ status: 'empty' }), 'No speech was detected.');
});
