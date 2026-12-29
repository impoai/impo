import type { NoteSource } from "./EchoNotes";
import { interfaceNumber } from "./i18n/runtime";

/** Elapsed recording time. Model input audio is a separate measurement. */
export function recordingDuration(startedAt: string, endedAt?: string | null): string | undefined {
  if (!endedAt) return;
  const milliseconds = Date.parse(endedAt) - Date.parse(startedAt);
  if (!Number.isFinite(milliseconds) || milliseconds < 0) return;
  const seconds = Math.floor(milliseconds / 1000);
  const hours = Math.floor(seconds / 3600), minutes = Math.floor(seconds / 60) % 60;
  const part = (value: number, unit: string) =>
    interfaceNumber(value, { style: "unit", unit, unitDisplay: "narrow" });
  if (hours) return part(hours, "hour") + (minutes ? " " + part(minutes, "minute") : "");
  if (minutes) return part(minutes, "minute") + (seconds % 60 ? " " + part(seconds % 60, "second") : "");
  return part(seconds, "second");
}

export interface TranscriptParagraph {
  id: string;
  text: string;
  source: NoteSource;
  sourceIds: string[];
  showSpeaker: boolean;
}
const paragraphLength = 320;
const boundary = /[\s。！？；;]/u;
const cjk = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}，。！？；：、]/u;

/** Split only at existing sentence/word boundaries; never truncate a word or Unicode character. */
function readableBlocks(text: string): string[] {
  const result: string[] = [];
  let rest = text.trim();
  while (rest.length > paragraphLength) {
    let split = 0;
    for (let i = 0; i < Math.min(rest.length, paragraphLength); i++)
      if (boundary.test(rest[i]!) || (/[.!?]/u.test(rest[i]!) && (i + 1 === rest.length || /[\s”’"')]/u.test(rest[i + 1]!)))) split = i + 1;
    if (!split) break;
    result.push(rest.slice(0, split).trim());
    rest = rest.slice(split).trim();
  }
  if (rest) result.push(rest);
  return result.filter(Boolean);
}
function joiner(left: string, right: string) {
  return cjk.test(left.at(-1) ?? "") && cjk.test(right[0] ?? "") ? "" : " ";
}

/**
 * A reading transcript: preserve the words, explicit paragraphs and speaker changes.
 * Batch-local voice labels never identify a person across two recordings.
 */
export function transcriptParagraphs(sources: readonly NoteSource[], speakersDone: boolean): TranscriptParagraph[] {
  const result: TranscriptParagraph[] = [];
  const key = (source: NoteSource) => `${speakersDone ? "" : source.recordingId + ":"}${source.speaker ?? "unknown"}:${source.isSelf}:${source.speakerName ?? ""}`;
  const known = sources.filter(s => s.isSelf || s.speakerName || (speakersDone && s.speaker && s.speaker !== "S?"));
  const showSpeakers = new Set(known.map(key)).size > 1 || (known.length > 0 && known.length < sources.length);
  let previous: NoteSource | undefined;
  let previousKey: string | undefined;
  for (const source of sources) {
    const identity = key(source);
    const gap = previous ? Date.parse(source.startedAt) - Date.parse(previous.endedAt) : Infinity;
    let canJoin = previousKey === identity && Number.isFinite(gap) && gap <= 20_000;
    const blocks = source.text.split(/\n\s*\n/u);
    let part = 0;
    for (const [blockIndex, block] of blocks.entries()) {
      if (blockIndex > 0) canJoin = false;
      for (const text of readableBlocks(block)) {
        const last = result.at(-1);
        const separator = last ? joiner(last.text, text) : "";
        if (canJoin && last && last.text.length + separator.length + text.length <= paragraphLength) {
          last.text += separator + text;
          if (!last.sourceIds.includes(source.id)) last.sourceIds.push(source.id);
        } else {
          result.push({ id: `${source.id}:${part++}`, text, source, sourceIds: [source.id], showSpeaker: showSpeakers && (!previousKey || previousKey !== identity) });
        }
        previousKey = identity;
        canJoin = true;
      }
    }
    if (source.text.trim()) previous = source;
  }
  return result;
}

/** Copy the same paragraphs the reader shows; time metadata is not inserted into the speech. */
export function transcriptPlainText(paragraphs: readonly TranscriptParagraph[], speaker: (source: NoteSource) => string): string {
  return paragraphs.map(p => `${p.showSpeaker ? speaker(p.source) + ":\n" : ""}${p.text}`).join("\n\n");
}
