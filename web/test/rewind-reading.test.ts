import assert from "node:assert/strict";
import test from "node:test";
import { recordingDuration, transcriptParagraphs } from "../src/rewind-reading";
import type { NoteSource } from "../src/EchoNotes";
const source = (id: string, text: string, options: Partial<NoteSource> = {}): NoteSource => ({ id, text, recordingId: "batch", utteranceId: id, speaker: "S0", isSelf: false, excludedFromMemory: false, startedAt: "2026-11-10T10:00:00Z", endedAt: "2026-11-10T10:00:10Z", timePrecision: "utterance", ...options });
test("recording duration uses actual end, supports short recordings and rejects unknown timing", () => {
  const start = "2026-11-10T10:00:00Z";
  assert.equal(recordingDuration(start, "2026-11-10T13:05:00Z"), "3h 5m");
  assert.equal(recordingDuration(start, "2026-11-10T10:01:02Z"), "1m 2s");
  assert.equal(recordingDuration(start, "2026-11-10T10:00:09Z"), "9s");
  assert.equal(recordingDuration(start, start), "0s");
  assert.equal(recordingDuration(start, undefined), undefined);
  assert.equal(recordingDuration(start, "invalid"), undefined);
  assert.equal(recordingDuration(start, "2026-11-10T09:00:00Z"), undefined);
});
test("continuous speech reads as paragraphs rather than timestamp rows", () => {
  const paragraphs = transcriptParagraphs([source("one", "Hello there."), source("two", "We agreed on Friday.")], true);
  assert.equal(paragraphs.length, 1);
  assert.equal(paragraphs[0]!.text, "Hello there. We agreed on Friday.");
  assert.deepEqual(paragraphs[0]!.sourceIds, ["one", "two"]);
  assert.equal(paragraphs[0]!.showSpeaker, false);
});
test("speaker changes, pauses and explicit paragraphs remain separate", () => {
  const paragraphs = transcriptParagraphs([source("one", "First paragraph.\n\nSecond paragraph."), source("two", "Another voice.", { speaker: "S1" }), source("three", "After the break.", { speaker: "S1", startedAt: "2026-11-10T10:01:00Z" })], true);
  assert.deepEqual(paragraphs.map(p => p.text), ["First paragraph.", "Second paragraph.", "Another voice.", "After the break."]);
  assert.deepEqual(paragraphs.map(p => p.showSpeaker), [true, false, true, false]);
});
test("local speaker numbers do not merge voices from separate batches", () => {
  const paragraphs = transcriptParagraphs([source("one", "One batch."), source("two", "Another batch.", { recordingId: "another" })], false);
  assert.equal(paragraphs.length, 2);
  assert.equal(paragraphs.some(p => p.showSpeaker), false);
});
test("long Chinese and English speech keeps every word without artificial Chinese spaces", () => {
  const chinese = "这一段需要完整保留。".repeat(50);
  const english = "Every original word stays available. ".repeat(50).trim();
  for (const text of [chinese, english]) {
    const p = transcriptParagraphs([source("long", text)], true);
    assert.ok(p.length > 1);
    assert.equal(p.map(x => x.text).join("").replace(/\s/gu, ""), text.replace(/\s/gu, ""));
  }
  assert.equal(transcriptParagraphs([source("a", "我们先改这里。"), source("b", "然后继续。")], true)[0]!.text, "我们先改这里。然后继续。");
  const word = "👨‍👩‍👧‍👦".repeat(100);
  assert.equal(transcriptParagraphs([source("emoji", word)], true)[0]!.text, word);
});

test('usage text distinguishes historical and unconfirmed input from confirmed audio', async () => {
  const { rewindUsageText } = await import('../../contracts/rewind-usage');
  assert.match(rewindUsageText(), /unavailable/);
  const text = rewindUsageText({ version: 1, coverage: 'partial', confirmedMilliseconds: 90_000, realtimeMilliseconds: 60_000, speakerMilliseconds: 30_000, confirmedRequests: 3, unconfirmedMilliseconds: 20_000, unconfirmedRequests: 1, unmeasuredRequests: 1, rejectedRequests: 2, models: ['synthetic'] });
  assert.match(text, /1.50 min confirmed/); assert.match(text, /1.00 transcription \+ 0.50 earlier speaker pass; 3 requests/);
  assert.match(rewindUsageText({ version: 1, coverage: 'complete', confirmedMilliseconds: 60_000, realtimeMilliseconds: 60_000, speakerMilliseconds: 0, confirmedRequests: 2, unconfirmedMilliseconds: 0, unconfirmedRequests: 0, unmeasuredRequests: 0, rejectedRequests: 0, models: [] }), /^Transcription audio: 1\.00 min confirmed \(2 requests, including retries\)$/);
  assert.match(text, /Partial history/); assert.match(text, /0.33 min unconfirmed/); assert.match(text, /unknown audio length/);
});
