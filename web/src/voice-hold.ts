import type { VoiceNotice } from "@nomoat/voice-input/react";
import type { HoldZone } from "./composer-hold";
import { HOLD_LIMIT_MS, type VoiceTape } from "./voice-tape";

export const HOLD_SHORTEST_MS = 1000;
export const HOLD_COUNTDOWN_MS = 10_000;
export const HOLD_BARS = 28;
const TICK_MS = 60;
const TOO_SHORT_MS = 1000;
const EMPTY_RESULT_MS = 2500;
const PAUSE_MS = 600;
const PERMISSION_MS = 700;

export type HoldStage = "idle" | "holding" | "finishing" | "editing" | "tooShort" | "empty";

export function holdIsOpen(stage: HoldStage): boolean {
  return stage === "holding" || stage === "finishing" || stage === "editing";
}

export interface HeldRecording {
  samples: Int16Array;
  durationMs: number;
  text?: string;
  forgetWords?: () => void;
}

export interface HoldTarget {
  voice: boolean;
  inserts: boolean;
  sendVoice(recording: HeldRecording): void;
  keepVoice(recording: HeldRecording): void;
  sendText(text: string): void;
  place(text: string): void;
  leaveWords(text: string): void;
}

export interface HoldDictation {
  begin(): void;
  finish(stoppedBy?: "interrupted"): void;
  cancel(): void;
  discard(): void;
  setAside(): () => void;
  heard(): string;
}

export interface HoldView {
  stage: HoldStage;
  zone: HoldZone;
  voice: boolean;
  inserts: boolean;
  waiting: boolean;
  levels: readonly number[];
  secondsLeft: number | undefined;
  heard: string;
  words: string;
  settled: boolean;
  center: number | undefined;
}

const idle: HoldView = {
  stage: "idle", zone: "send", voice: false, inserts: false, waiting: false, levels: [], secondsLeft: undefined,
  heard: "", words: "", settled: false, center: undefined,
};

export const WAVE_BARS = 25;
export const CANCEL_WAVE_BARS = 11;

export const loudness = (level: number) => Math.min(1, Math.max(0, level * 1.3));

export function waveHeights(levels: readonly number[], bars: number): number[] {
  const middle = (bars - 1) / 2;
  return Array.from({ length: bars }, (_, bar) => {
    const distance = Math.abs(bar - middle);
    const taper = 1 - 0.55 * (distance / Math.max(1, middle)) ** 2;
    return 5 + 28 * loudness(levels[levels.length - 1 - distance] ?? 0) * taper;
  });
}

export function holdSecondsLeft(elapsedMs: number): number | undefined {
  const left = HOLD_LIMIT_MS - elapsedMs;
  return left <= HOLD_COUNTDOWN_MS ? Math.max(1, Math.ceil(left / 1000)) : undefined;
}

export class VoiceHold {
  onNotice: (notice: Exclude<VoiceNotice, "empty">) => void = () => {};
  private view = idle;
  private target: HoldTarget | undefined;
  private listeners = new Set<() => void>();
  private timer: ReturnType<typeof setInterval> | undefined;
  private feedbackTimer: ReturnType<typeof setTimeout> | undefined;
  private startedAt = 0;
  private wordsLost = false;
  private unfinishedWords: string | undefined;
  // Keep the journal until the user chooses text, discards, or the original is saved.
  private forgetUnfinished?: () => void;
  private interrupted = false;

  constructor(
    private readonly dictation: HoldDictation,
    private readonly tape: VoiceTape,
    private readonly now: () => number = Date.now,
  ) {}

  get = () => this.view;
  stage = () => this.view.stage;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };

  begin(target: HoldTarget, center?: number): boolean {
    if (holdIsOpen(this.view.stage)) return false;
    clearTimeout(this.feedbackTimer);
    this.target = target;
    this.startedAt = this.now();
    this.wordsLost = false;
    this.unfinishedWords = undefined;
    this.interrupted = false;
    this.tape.begin(target.voice);
    this.show({ ...idle, stage: "holding", voice: target.voice, inserts: target.inserts, center });
    this.timer = setInterval(() => this.watch(), TICK_MS);
    this.dictation.begin();
    return true;
  }

  move(zone: HoldZone) {
    if (this.view.stage === "holding") this.show({ zone });
  }

  release(zone: HoldZone = this.view.zone) {
    const { target } = this;
    if (this.view.stage !== "holding" || !target) return;
    if (zone === "cancel") return this.discard();
    if (this.tape.durationMs < HOLD_SHORTEST_MS) {
      const neverOpened = !this.tape.opened && this.now() - this.startedAt >= HOLD_SHORTEST_MS;
      this.dictation.discard();
      if (neverOpened) this.close();
      else this.feedback("tooShort");
      return;
    }
    if (zone === "text") {
      const heard = this.dictation.heard() || this.view.heard;
      if (this.wordsLost) {
        this.tape.end();
        this.forgetUnfinished = this.dictation.setAside();
        this.unfinishedWords = heard;
      } else this.stopListening();
      this.show({ stage: "editing", zone, heard, words: heard, settled: this.wordsLost, levels: [], secondsLeft: undefined });
    } else if (target.voice) {
      target.sendVoice(this.takeRecording());
    } else {
      this.stopListening();
      this.show({ stage: "finishing", zone, levels: [], secondsLeft: undefined });
    }
  }

  interrupt() {
    const { target } = this;
    if (this.view.stage !== "holding" || !target) return;
    if (this.tape.durationMs < HOLD_SHORTEST_MS) return this.discard();
    if (target.voice) return this.view.zone === "cancel" ? this.discard() : target.keepVoice(this.takeRecording());
    this.interrupted = true;
    this.stopListening("interrupted");
    this.show({ stage: "finishing", levels: [], secondsLeft: undefined });
  }

  discard() {
    if (this.forgetUnfinished) this.forgetUnfinished();
    else this.dictation.discard();
    this.close();
  }

  edit(words: string) {
    if (this.view.stage === "editing" && this.view.settled) this.show({ words });
  }

  sendOriginal() {
    const { target } = this;
    if (this.view.stage !== "editing" || !target?.voice) return;
    target.sendVoice(this.takeRecording());
  }

  sendWords() {
    const { target } = this;
    const words = this.view.words.trim();
    if (this.view.stage !== "editing" || !this.view.settled || !words || !target) return;
    const forget = this.forgetUnfinished;
    this.close();
    if (target.inserts) target.place(words);
    else target.sendText(words);
    forget?.();
  }

  delivered(text: string, stopped: boolean): boolean {
    const { target } = this;
    if (!target || (this.view.stage !== "finishing" && this.view.stage !== "editing")) return false;
    if (this.view.stage === "editing") {
      if (!this.view.settled) this.show({ words: text, settled: true });
      return true;
    }
    this.close();
    if (stopped || this.interrupted || target.inserts) target.place(text);
    else target.sendText(text);
    return true;
  }

  problem(notice: VoiceNotice) {
    const { stage, heard } = this.view;
    const { target } = this;
    if (!target) {
      if (notice === "unauthorized" || notice === "rejected") this.onNotice(notice);
      return;
    }
    if (stage === "holding" && notice === "pending") return;
    if (stage === "holding" && target.voice && notice !== "microphone") {
      this.wordsLost = true;
      return;
    }
    if (stage === "editing" && this.view.settled) return;
    if (stage === "editing" && (target.voice || notice === "empty")) {
      this.forgetUnfinished = this.dictation.setAside();
      this.unfinishedWords = heard;
      this.show({ words: heard, settled: true });
      return;
    }
    if (notice !== "pending") this.dictation.cancel();
    if (notice === "empty") {
      if (target.voice) this.close();
      else this.feedback("empty");
      return;
    }
    this.close();
    this.onNotice(notice);
  }

  leave() {
    const { target } = this;
    const { stage, zone, settled, words } = this.view;
    const holding = stage === "holding";
    if (holding && (zone === "cancel" || this.tape.durationMs < HOLD_SHORTEST_MS)) return this.discard();
    if (target?.voice && (holding || stage === "editing")) return target.keepVoice(this.takeRecording());
    if (target && stage === "editing" && settled && words.trim()) target.leaveWords(words.trim());
    this.close();
  }

  private takeRecording(): HeldRecording {
    const recording = { ...this.recording(), forgetWords: this.forgetUnfinished ?? this.dictation.setAside() };
    this.close();
    return recording;
  }

  private recording(): HeldRecording {
    const words = this.view.stage === "editing" && this.view.settled ? this.view.words.trim() : "";
    const text = words === this.unfinishedWords?.trim() ? "" : words;
    return { samples: this.tape.samples(), durationMs: Math.min(this.tape.durationMs, HOLD_LIMIT_MS), ...(text ? { text } : {}) };
  }

  private watch() {
    const heard = this.dictation.heard() || this.view.heard;
    if (this.view.stage !== "holding") {
      if (!this.view.settled && heard !== this.view.heard) this.show({ heard });
      return;
    }
    if (this.tape.pausedAt !== undefined && this.now() - this.tape.pausedAt >= PAUSE_MS) return this.interrupt();
    this.show({
      levels: [...this.view.levels, this.tape.level].slice(-HOLD_BARS),
      heard,
      waiting: !this.tape.opened && this.now() - this.startedAt >= PERMISSION_MS,
      secondsLeft: holdSecondsLeft(this.tape.durationMs),
    });
    if (this.tape.durationMs >= HOLD_LIMIT_MS) this.release();
  }

  private stopListening(stoppedBy?: "interrupted") {
    this.tape.end();
    this.dictation.finish(stoppedBy);
  }

  private feedback(stage: "tooShort" | "empty") {
    this.close();
    this.show({ stage });
    const shown = this.view;
    this.feedbackTimer = setTimeout(() => {
      if (this.view === shown) this.show(idle);
    }, stage === "empty" ? EMPTY_RESULT_MS : TOO_SHORT_MS);
  }

  private close() {
    clearInterval(this.timer);
    clearTimeout(this.feedbackTimer);
    this.tape.end();
    this.target = undefined;
    this.forgetUnfinished = undefined;
    if (this.view !== idle) this.show(idle);
  }

  private show(change: Partial<HoldView>) {
    this.view = change === idle ? idle : { ...this.view, ...change };
    this.listeners.forEach((listener) => listener());
  }
}
