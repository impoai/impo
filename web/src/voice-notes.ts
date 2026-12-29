import { useSyncExternalStore } from "react";
import { onReadingStopped, SILENCE, stopReading } from "./read-aloud";
import { soundMediaType, voiceMediaType } from "./voice-encode";

export type VoiceNotePhase = "idle" | "loading" | "playing" | "failed";

export interface VoiceNoteItem {
  key: string;
  unheard: boolean;
  load(signal: AbortSignal): Promise<Blob>;
  heard(): void;
  next(): VoiceNoteItem | undefined;
}

let state: { key?: string; phase: VoiceNotePhase } = { phase: "idle" };
let element: HTMLAudioElement | undefined;
let current: { controller: AbortController; url?: string } | undefined;
const listeners = new Set<() => void>();
const opened = new Set<string>();

function publish(next: typeof state) {
  state = next;
  listeners.forEach((listener) => listener());
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}

function release() {
  const ended = current;
  current = undefined;
  ended?.controller.abort();
  if (element) {
    element.onplaying = element.onended = element.onerror = null;
    element.pause();
  }
  if (ended?.url) URL.revokeObjectURL(ended.url);
}

export function stopVoiceNote(key?: string) {
  if ((!current && state.phase === "idle") || (key !== undefined && state.key !== key)) return;
  release();
  publish({ phase: "idle" });
}

onReadingStopped(() => stopVoiceNote());

export function playVoiceNote(item: VoiceNoteItem) {
  stopReading();
  const audio = element ??= new Audio();
  audio.src = SILENCE;
  try { void audio.play()?.catch(() => {}); } catch {}
  void play(audio, item);
}

async function play(audio: HTMLAudioElement, item: VoiceNoteItem) {
  const turn = { controller: new AbortController() } as NonNullable<typeof current>;
  current = turn;
  publish({ key: item.key, phase: "loading" });
  const continues = item.unheard;
  try {
    const clip = await item.load(turn.controller.signal);
    if (current !== turn) return;
    turn.url = URL.createObjectURL(clip.type === soundMediaType ? clip : new Blob([clip], { type: voiceMediaType }));
    await new Promise<void>((resolve, reject) => {
      turn.controller.signal.addEventListener("abort", () => resolve(), { once: true });
      audio.onplaying = () => {
        if (current !== turn) return;
        publish({ key: item.key, phase: "playing" });
        item.heard();
      };
      audio.onended = () => { if (audio.ended) resolve(); };
      audio.onerror = () => reject(new Error("The voice message did not play"));
      audio.src = turn.url!;
      audio.play().catch(reject);
    });
  } catch {
    if (current !== turn) return;
    release();
    publish({ key: item.key, phase: "failed" });
    return;
  }
  if (current !== turn) return;
  release();
  const next = continues ? item.next() : undefined;
  if (next) await play(audio, next);
  else publish({ phase: "idle" });
}

export function useVoiceNotePhase(key: string): VoiceNotePhase {
  return useSyncExternalStore(subscribe, () => state.key === key ? state.phase : "idle", () => "idle");
}

export function toggleVoiceText(key: string) {
  if (!opened.delete(key)) opened.add(key);
  listeners.forEach((listener) => listener());
}

export function useVoiceTextOpen(key: string): boolean {
  return useSyncExternalStore(subscribe, () => opened.has(key), () => false);
}
