import type { NoteSource } from "./EchoNotes";
import type { RewindAudioSegment } from "./api/types";
import type { TranscriptParagraph } from "./rewind-reading";

export interface TimelineSegment extends RewindAudioSegment {
  start: number;
  end: number;
  length: number;
  offset: number;
}
export interface AudioTimeline {
  segments: TimelineSegment[];
  total: number;
}
export interface AudioPoint {
  index: number;
  offset: number;
}
export interface ParagraphSpan {
  id: string;
  start: number;
  end: number;
}

const clamp = (value: number, low: number, high: number) =>
  Math.min(high, Math.max(low, value));

export const segmentKey = (segment: Pick<RewindAudioSegment, "recordingId" | "id">) =>
  `${segment.recordingId}\n${segment.id}`;

export function audioTimeline(segments: readonly RewindAudioSegment[]): AudioTimeline {
  const timed = segments
    .map((segment) => ({
      segment,
      start: Date.parse(segment.startedAt),
      end: Date.parse(segment.endedAt),
    }))
    .filter(({ start, end }) => Number.isFinite(start) && Number.isFinite(end) && end > start)
    .sort((a, b) => a.start - b.start);
  let total = 0;
  const result = timed.map(({ segment, start, end }) => {
    const entry = { ...segment, start, end, length: end - start, offset: total };
    total += entry.length;
    return entry;
  });
  return { segments: result, total };
}

export function pointAtTime(timeline: AudioTimeline, time: number): AudioPoint | undefined {
  if (!Number.isFinite(time)) return undefined;
  for (const [index, segment] of timeline.segments.entries())
    if (time < segment.end) return { index, offset: Math.max(0, time - segment.start) };
  return undefined;
}

export function pointAtPosition(timeline: AudioTimeline, position: number): AudioPoint | undefined {
  const last = timeline.segments.at(-1);
  if (!last) return undefined;
  const at = clamp(Number.isFinite(position) ? position : 0, 0, timeline.total);
  for (const [index, segment] of timeline.segments.entries())
    if (at < segment.offset + segment.length) return { index, offset: at - segment.offset };
  return { index: timeline.segments.length - 1, offset: last.length };
}

export function pointAtRecording(timeline: AudioTimeline, recordingId: string): AudioPoint | undefined {
  const index = timeline.segments.findIndex((segment) => segment.recordingId === recordingId);
  return index < 0 ? undefined : { index, offset: 0 };
}

export function sourcePoint(
  timeline: AudioTimeline,
  source: Pick<NoteSource, "recordingId" | "startedAt" | "timePrecision">,
): AudioPoint | undefined {
  return (
    (source.timePrecision === "recording"
      ? pointAtRecording(timeline, source.recordingId)
      : undefined) ?? pointAtTime(timeline, Date.parse(source.startedAt))
  );
}

export function positionOf(timeline: AudioTimeline, point: AudioPoint): number {
  const segment = timeline.segments[point.index];
  return segment ? segment.offset + clamp(point.offset, 0, segment.length) : 0;
}

export function timeOf(timeline: AudioTimeline, point: AudioPoint): number | undefined {
  const segment = timeline.segments[point.index];
  return segment ? segment.start + clamp(point.offset, 0, segment.length) : undefined;
}

export function carriedPoint(
  from: AudioTimeline,
  point: AudioPoint,
  to: AudioTimeline,
): AudioPoint | undefined {
  const segment = from.segments[point.index];
  if (!segment) return pointAtPosition(to, 0);
  const key = segmentKey(segment);
  const index = to.segments.findIndex((candidate) => segmentKey(candidate) === key);
  if (index >= 0) return { index, offset: clamp(point.offset, 0, to.segments[index]!.length) };
  return (
    pointAtTime(to, segment.start + clamp(point.offset, 0, segment.length)) ??
    pointAtPosition(to, to.total)
  );
}

export function paragraphSpans(
  paragraphs: readonly TranscriptParagraph[],
  sources: readonly NoteSource[],
): ParagraphSpan[] {
  const ends = new Map(sources.map((source) => [source.id, Date.parse(source.endedAt)]));
  const spans: ParagraphSpan[] = [];
  for (const paragraph of paragraphs) {
    const start = Date.parse(paragraph.source.startedAt);
    if (!Number.isFinite(start)) continue;
    let end = start;
    for (const id of paragraph.sourceIds) {
      const sourceEnd = ends.get(id);
      if (sourceEnd !== undefined && sourceEnd > end) end = sourceEnd;
    }
    spans.push({ id: paragraph.id, start, end });
  }
  return spans;
}

export function activeParagraph(
  spans: readonly ParagraphSpan[],
  time: number,
  preferred?: string,
): string | undefined {
  let spanning: ParagraphSpan | undefined;
  let before: ParagraphSpan | undefined;
  for (const span of spans) {
    if (!(span.start <= time)) continue;
    if (!before || span.start >= before.start) before = span;
    if (
      time < span.end &&
      (!spanning ||
        span.start > spanning.start ||
        (span.start === spanning.start && span.id === preferred))
    )
      spanning = span;
  }
  return (spanning ?? before)?.id;
}

export function playbackOffset(milliseconds: number): string {
  const seconds = Math.max(0, Math.floor((Number.isFinite(milliseconds) ? milliseconds : 0) / 1000));
  const part = (value: number) => String(value).padStart(2, "0");
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds / 60) % 60;
  return `${hours ? `${hours}:${part(minutes)}` : minutes}:${part(seconds % 60)}`;
}
