import { record, type Part } from "./api/types";

export const voicePartType = "data-impo-voice";
export const voiceMessagePath = "/family/main-chat/voice-messages";
const noWords = "🎤";
export const voiceHeld = "voice_held";
export const voiceUnsaved = "voice_unsaved";

export class VoiceNotReady extends Error {}

export interface VoiceClipFile {
  fileId: string;
  durationMs: number;
  mediaType: string;
  sizeBytes: number;
}

export function readVoiceClip(part: Part | undefined): VoiceClipFile | undefined {
  const data = part?.type === voicePartType ? record(part.data) : undefined;
  if (!data || typeof data.fileId !== "string" || !data.fileId || typeof data.mediaType !== "string" ||
      typeof data.durationMs !== "number" || !Number.isSafeInteger(data.durationMs) || data.durationMs <= 0 ||
      typeof data.sizeBytes !== "number" || !Number.isSafeInteger(data.sizeBytes) || data.sizeBytes <= 0) return;
  return { fileId: data.fileId, durationMs: data.durationMs, mediaType: data.mediaType, sizeBytes: data.sizeBytes };
}

export function messageVoice(parts: readonly Part[] | undefined): VoiceClipFile | undefined {
  for (const part of parts ?? []) {
    const clip = readVoiceClip(part);
    if (clip) return clip;
  }
}

export const voicePart = (clip: VoiceClipFile): Part => ({ type: voicePartType, data: clip });

export const withoutVoice = (parts: readonly Part[] | undefined): Part[] =>
  (parts ?? []).filter((part) => part.type !== voicePartType);

export function voiceWords(message: { text: string; parts?: readonly Part[] }): string {
  return message.text.trim() === noWords && messageVoice(message.parts) ? "" : message.text;
}

export const voiceSeconds = (durationMs: number) => Math.max(1, Math.round(durationMs / 1000));

export function voiceBubbleWidth(durationMs: number): number {
  const seconds = Math.min(60, voiceSeconds(durationMs));
  return Math.round(76 + 134 * Math.log(seconds) / Math.log(60));
}
