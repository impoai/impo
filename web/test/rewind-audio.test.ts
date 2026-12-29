import assert from "node:assert/strict";
import test from "node:test";
import {
  activeParagraph,
  audioTimeline,
  carriedPoint,
  paragraphSpans,
  playbackOffset,
  pointAtPosition,
  pointAtRecording,
  pointAtTime,
  positionOf,
  segmentKey,
  sourcePoint,
  timeOf,
} from "../src/rewind-audio";
import { transcriptParagraphs } from "../src/rewind-reading";
import { apiLink } from "../src/api/client";
import type { NoteSource } from "../src/EchoNotes";
import type { RewindAudioSegment } from "../src/api/types";

const at = (clock: string) => `2026-11-10T${clock}Z`;
const ms = (clock: string) => Date.parse(at(clock));

const segment = (
  id: string,
  startedAt: string,
  endedAt: string,
  recordingId = "rec-1",
): RewindAudioSegment => ({
  id,
  recordingId,
  startedAt: at(startedAt),
  endedAt: at(endedAt),
  mimeType: "audio/mp4",
  url: `https://impo.ai/api/v1/listening/audio/${id}`,
});

const source = (
  id: string,
  startedAt: string,
  endedAt: string,
  options: Partial<NoteSource> = {},
): NoteSource => ({
  id,
  text: `Words from ${id}.`,
  recordingId: "rec-1",
  utteranceId: id,
  speaker: "S0",
  isSelf: false,
  excludedFromMemory: false,
  startedAt: at(startedAt),
  endedAt: at(endedAt),
  timePrecision: "utterance",
  ...options,
});

const gapped = () =>
  audioTimeline([
    segment("b", "10:02:00", "10:03:00"),
    segment("a", "10:00:00", "10:01:00"),
    segment("c", "10:03:00", "10:03:30", "rec-2"),
  ]);

test("segments play back to back in time order and unusable ones are left out", () => {
  const timeline = audioTimeline([
    segment("b", "10:02:00", "10:03:00"),
    segment("empty", "10:01:30", "10:01:30"),
    segment("backwards", "10:05:00", "10:04:00"),
    { ...segment("undated", "10:00:00", "10:01:00"), startedAt: "soon" },
    segment("a", "10:00:00", "10:01:00"),
  ]);
  assert.deepEqual(
    timeline.segments.map((entry) => [entry.id, entry.offset, entry.length]),
    [
      ["a", 0, 60_000],
      ["b", 60_000, 60_000],
    ],
  );
  assert.equal(timeline.total, 120_000);
  assert.deepEqual(audioTimeline([]), { segments: [], total: 0 });
});

test("a time maps to the segment that holds it, and a gap maps to the start of the next one", () => {
  const timeline = gapped();
  assert.deepEqual(pointAtTime(timeline, ms("10:00:20")), { index: 0, offset: 20_000 });
  assert.deepEqual(pointAtTime(timeline, ms("10:01:00")), { index: 1, offset: 0 });
  assert.deepEqual(pointAtTime(timeline, ms("10:01:30")), { index: 1, offset: 0 });
  assert.deepEqual(pointAtTime(timeline, ms("10:02:00")), { index: 1, offset: 0 });
  assert.deepEqual(pointAtTime(timeline, ms("10:03:00")), { index: 2, offset: 0 });
  assert.deepEqual(pointAtTime(timeline, ms("09:00:00")), { index: 0, offset: 0 });
  assert.equal(pointAtTime(timeline, ms("10:03:30")), undefined);
  assert.equal(pointAtTime(timeline, Number.NaN), undefined);
  assert.equal(pointAtTime(audioTimeline([]), ms("10:00:00")), undefined);
});

test("a playback position maps to a segment offset and stays inside the audio", () => {
  const timeline = gapped();
  assert.deepEqual(pointAtPosition(timeline, 0), { index: 0, offset: 0 });
  assert.deepEqual(pointAtPosition(timeline, 59_999), { index: 0, offset: 59_999 });
  assert.deepEqual(pointAtPosition(timeline, 60_000), { index: 1, offset: 0 });
  assert.deepEqual(pointAtPosition(timeline, 130_000), { index: 2, offset: 10_000 });
  assert.deepEqual(pointAtPosition(timeline, 150_000), { index: 2, offset: 30_000 });
  assert.deepEqual(pointAtPosition(timeline, 999_000), { index: 2, offset: 30_000 });
  assert.deepEqual(pointAtPosition(timeline, -5), { index: 0, offset: 0 });
  assert.deepEqual(pointAtPosition(timeline, Number.NaN), { index: 0, offset: 0 });
  assert.equal(pointAtPosition(audioTimeline([]), 0), undefined);
});

test("a position and a wall-clock time agree for every point, clamped to the segment", () => {
  const timeline = gapped();
  assert.equal(positionOf(timeline, { index: 1, offset: 15_000 }), 75_000);
  assert.equal(timeOf(timeline, { index: 1, offset: 15_000 }), ms("10:02:15"));
  assert.equal(positionOf(timeline, { index: 0, offset: 90_000 }), 60_000);
  assert.equal(timeOf(timeline, { index: 0, offset: 90_000 }), ms("10:01:00"));
  assert.equal(timeOf(timeline, { index: 0, offset: -1 }), ms("10:00:00"));
  assert.equal(positionOf(timeline, { index: 9, offset: 0 }), 0);
  assert.equal(timeOf(timeline, { index: 9, offset: 0 }), undefined);
  for (const position of [0, 1_000, 60_000, 119_000, 149_000]) {
    const point = pointAtPosition(timeline, position)!;
    assert.equal(positionOf(timeline, point), position);
    assert.deepEqual(pointAtTime(timeline, timeOf(timeline, point)!), point);
  }
});

test("a source with recording precision starts its recording; other sources use their time", () => {
  const timeline = gapped();
  assert.deepEqual(pointAtRecording(timeline, "rec-2"), { index: 2, offset: 0 });
  assert.equal(pointAtRecording(timeline, "rec-9"), undefined);
  assert.deepEqual(
    sourcePoint(
      timeline,
      source("s", "10:02:40", "10:02:50", { recordingId: "rec-2", timePrecision: "recording" }),
    ),
    { index: 2, offset: 0 },
  );
  assert.deepEqual(
    sourcePoint(
      timeline,
      source("s", "10:02:40", "10:02:50", { recordingId: "rec-9", timePrecision: "recording" }),
    ),
    { index: 1, offset: 40_000 },
  );
  assert.deepEqual(sourcePoint(timeline, source("s", "10:02:40", "10:02:50")), {
    index: 1,
    offset: 40_000,
  });
  assert.deepEqual(sourcePoint(timeline, source("s", "10:01:20", "10:01:40")), {
    index: 1,
    offset: 0,
  });
  assert.equal(sourcePoint(timeline, source("s", "10:04:00", "10:04:10")), undefined);
});

test("a refreshed playlist keeps the place in the same segment, or the same moment", () => {
  const before = gapped();
  const point = { index: 1, offset: 25_000 };
  const longer = audioTimeline([
    segment("a", "10:00:00", "10:01:00"),
    segment("ab", "10:01:00", "10:02:00"),
    segment("b", "10:02:00", "10:03:00"),
    segment("c", "10:03:00", "10:03:30", "rec-2"),
  ]);
  assert.deepEqual(carriedPoint(before, point, longer), { index: 2, offset: 25_000 });
  const recut = audioTimeline([segment("whole", "10:00:00", "10:03:30")]);
  assert.deepEqual(carriedPoint(before, point, recut), { index: 0, offset: 145_000 });
  const shorter = audioTimeline([segment("a", "10:00:00", "10:01:00")]);
  assert.deepEqual(carriedPoint(before, point, shorter), { index: 0, offset: 60_000 });
  assert.deepEqual(carriedPoint(audioTimeline([]), point, before), { index: 0, offset: 0 });
  assert.equal(carriedPoint(before, point, audioTimeline([])), undefined);
  assert.notEqual(
    segmentKey(segment("a", "10:00:00", "10:01:00")),
    segmentKey(segment("a", "10:00:00", "10:01:00", "rec-2")),
  );
});

test("a paragraph runs from its first source to the latest end of its sources", () => {
  const sources = [
    source("one", "10:00:00", "10:00:10"),
    source("two", "10:00:11", "10:00:25"),
    source("three", "10:02:00", "10:02:05", { speaker: "S1" }),
  ];
  const paragraphs = transcriptParagraphs(sources, true);
  assert.deepEqual(
    paragraphs.map((paragraph) => paragraph.sourceIds),
    [["one", "two"], ["three"]],
  );
  assert.deepEqual(paragraphSpans(paragraphs, sources), [
    { id: paragraphs[0]!.id, start: ms("10:00:00"), end: ms("10:00:25") },
    { id: paragraphs[1]!.id, start: ms("10:02:00"), end: ms("10:02:05") },
  ]);
  const undated = transcriptParagraphs([source("bad", "10:00:00", "10:00:10", { startedAt: "soon" })], true);
  assert.deepEqual(paragraphSpans(undated, []), []);
});

test("the highlighted paragraph spans the current time, or is the last one that started", () => {
  const spans = [
    { id: "p1", start: ms("10:00:00"), end: ms("10:00:25") },
    { id: "p2", start: ms("10:00:30"), end: ms("10:00:50") },
    { id: "p3", start: ms("10:02:00"), end: ms("10:02:05") },
  ];
  assert.equal(activeParagraph(spans, ms("09:59:59")), undefined);
  assert.equal(activeParagraph(spans, ms("10:00:00")), "p1");
  assert.equal(activeParagraph(spans, ms("10:00:24")), "p1");
  assert.equal(activeParagraph(spans, ms("10:00:27")), "p1");
  assert.equal(activeParagraph(spans, ms("10:00:30")), "p2");
  assert.equal(activeParagraph(spans, ms("10:01:30")), "p2");
  assert.equal(activeParagraph(spans, ms("10:02:03")), "p3");
  assert.equal(activeParagraph(spans, ms("11:00:00")), "p3");
  assert.equal(activeParagraph([], ms("10:00:00")), undefined);
});

test("paragraphs cut from one source share a time; the tapped one stays highlighted", () => {
  const spans = [
    { id: "p1", start: ms("10:00:00"), end: ms("10:05:00") },
    { id: "p2", start: ms("10:00:00"), end: ms("10:05:00") },
    { id: "p3", start: ms("10:00:00"), end: ms("10:05:00") },
    { id: "p4", start: ms("10:06:00"), end: ms("10:06:30") },
  ];
  assert.equal(activeParagraph(spans, ms("10:01:00")), "p1");
  assert.equal(activeParagraph(spans, ms("10:01:00"), "p2"), "p2");
  assert.equal(activeParagraph(spans, ms("10:01:00"), "p4"), "p1");
  assert.equal(activeParagraph(spans, ms("10:05:30")), "p3");
  assert.equal(activeParagraph(spans, ms("10:06:10"), "p2"), "p4");
});

test("overlapping speech highlights the paragraph that started last", () => {
  const spans = [
    { id: "long", start: ms("10:00:00"), end: ms("10:01:00") },
    { id: "aside", start: ms("10:00:20"), end: ms("10:00:30") },
  ];
  assert.equal(activeParagraph(spans, ms("10:00:10")), "long");
  assert.equal(activeParagraph(spans, ms("10:00:25")), "aside");
  assert.equal(activeParagraph(spans, ms("10:00:40")), "long");
});

test("playback offsets read as minutes and seconds, with hours when needed", () => {
  assert.equal(playbackOffset(0), "0:00");
  assert.equal(playbackOffset(999), "0:00");
  assert.equal(playbackOffset(65_000), "1:05");
  assert.equal(playbackOffset(3_600_000), "1:00:00");
  assert.equal(playbackOffset(3_725_000), "1:02:05");
  assert.equal(playbackOffset(-1), "0:00");
  assert.equal(playbackOffset(Number.NaN), "0:00");
});

test("a segment link resolves against the API address and never leaves its origin", () => {
  const page = "https://impo.ai";
  assert.equal(
    apiLink("/api/v1", "/api/v1/listening/audio/token", page),
    "https://impo.ai/api/v1/listening/audio/token",
  );
  assert.equal(
    apiLink("https://api.impo.ai/api/v1", "/api/v1/listening/audio/token", page),
    "https://api.impo.ai/api/v1/listening/audio/token",
  );
  assert.equal(apiLink("/api/v1", "//elsewhere.example/audio", page), undefined);
  assert.equal(apiLink("/api/v1", "https://elsewhere.example/audio", page), undefined);
  assert.equal(apiLink("/api/v1", "/\\elsewhere.example/audio", page), undefined);
  assert.equal(apiLink("/api/v1", "/api/v1/audio token", page), undefined);
  assert.equal(apiLink("/api/v1", "listening/audio/token", page), undefined);
  assert.equal(apiLink("/api/v1", undefined, page), undefined);
});
