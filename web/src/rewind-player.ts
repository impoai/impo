import { t } from "./i18n/runtime";
import { ApiError, type ImpoClient } from "./api/client";
import type { NoteSource } from "./EchoNotes";
import { SILENCE, stopReading } from "./read-aloud";
import type { TranscriptParagraph } from "./rewind-reading";
import {
  activeParagraph,
  audioTimeline,
  carriedPoint,
  paragraphSpans,
  pointAtPosition,
  pointAtTime,
  positionOf,
  segmentKey,
  sourcePoint,
  timeOf,
  type AudioPoint,
  type AudioTimeline,
  type ParagraphSpan,
  type TimelineSegment,
} from "./rewind-audio";

export const playbackRates = [1, 1.5, 2] as const;
export type PlaybackRate = (typeof playbackRates)[number];
export type RewindPlayerPhase = "loading" | "ready" | "failed" | "unavailable";

export interface RewindPlayerState {
  phase: RewindPlayerPhase;
  playing: boolean;
  waiting: boolean;
  position: number;
  total: number;
  time: number | undefined;
  rate: PlaybackRate;
  paragraph: string | undefined;
  following: boolean;
  notice: string | undefined;
}

type Slot = 0 | 1;
type SlotMedia = { request: AbortController; url?: string };

const EXPIRY_MARGIN = 30_000;
const MINIMUM_LIFETIME = 5 * 60_000;
const GROWTH_AGE = 20_000;
const FAILURE_LIMIT = 3;
const mediaEvents = [
  "loadedmetadata",
  "timeupdate",
  "playing",
  "waiting",
  "pause",
  "ended",
  "error",
] as const;

let pair: [HTMLAudioElement, HTMLAudioElement] | undefined;
let owner: RewindPlayer | undefined;
const audioPair = () => (pair ??= [new Audio(), new Audio()]);
const other = (slot: Slot): Slot => (slot === 0 ? 1 : 0);

export function primeRewindAudio() {
  if (owner || typeof Audio === "undefined") return;
  for (const audio of audioPair()) {
    audio.src = SILENCE;
    try {
      void audio.play().then(
        () => {
          if (audio.src === SILENCE) audio.pause();
        },
        () => undefined,
      );
    } catch {
      continue;
    }
  }
}

export class RewindPlayer {
  private state: RewindPlayerState = {
    phase: "loading",
    playing: false,
    waiting: false,
    position: 0,
    total: 0,
    time: undefined,
    rate: 1,
    paragraph: undefined,
    following: true,
    notice: undefined,
  };
  private readonly listeners = new Set<() => void>();
  private timeline: AudioTimeline = { segments: [], total: 0 };
  private expiresAt = 0;
  private loadedAt = 0;
  private point: AudioPoint | undefined;
  private spans: ParagraphSpan[] = [];
  private firstSources = new Map<string, NoteSource>();
  private preferred: string | undefined;
  private touched = false;
  private attached = false;
  private request: AbortController | undefined;
  private refreshing: Promise<boolean> | undefined;
  private cued: number | undefined;
  private active: Slot = 0;
  private slots: [string | undefined, string | undefined] = [undefined, undefined];
  private slotMedia: [SlotMedia | undefined, SlotMedia | undefined] = [undefined, undefined];
  private pendingSeek: number | undefined;
  private turn = 0;
  private readonly retried = new Set<string>();
  private failures = 0;

  constructor(
    private readonly api: Pick<ImpoClient, "rewindAudio" | "media">,
    readonly sessionId: string,
  ) {}

  readonly subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  readonly get = () => this.state;
  readonly retry = () => {
    void this.load();
  };

  setParagraphs(paragraphs: readonly TranscriptParagraph[], sources: readonly NoteSource[]) {
    this.spans = paragraphSpans(paragraphs, sources);
    this.firstSources = new Map(paragraphs.map((paragraph) => [paragraph.id, paragraph.source]));
    if (this.point) this.show(this.point);
  }

  attach() {
    if (this.attached || typeof Audio === "undefined") return;
    owner?.detach();
    owner = this;
    this.attached = true;
    this.active = 0;
    this.slots = [undefined, undefined];
    for (const audio of audioPair()) {
      audio.pause();
      audio.preload = "auto";
      for (const type of mediaEvents) audio.addEventListener(type, this.onMedia);
    }
    if (this.state.phase === "ready") this.applyCue();
    else void this.load();
  }

  detach() {
    if (!this.attached) return;
    this.attached = false;
    if (owner === this) owner = undefined;
    this.turn += 1;
    this.request?.abort();
    this.refreshing = undefined;
    for (const audio of audioPair()) {
      for (const type of mediaEvents) audio.removeEventListener(type, this.onMedia);
      audio.pause();
      audio.removeAttribute("src");
      audio.load();
    }
    this.clearSlot(0);
    this.clearSlot(1);
    this.pendingSeek = undefined;
    this.set({ playing: false, waiting: false });
  }

  play() {
    if (!this.attached || this.state.phase !== "ready" || !this.point) return;
    stopReading();
    this.touched = true;
    let seek = false;
    if (positionOf(this.timeline, this.point) >= this.timeline.total) {
      this.preferred = undefined;
      this.point = pointAtPosition(this.timeline, 0) ?? this.point;
      seek = true;
    }
    this.show(this.point);
    this.set({ playing: true, notice: undefined });
    void this.sync(seek);
  }

  pause() {
    if (!this.state.playing) return;
    this.set({ playing: false, waiting: false });
    if (!this.attached) return;
    this.element.pause();
    this.tick();
  }

  toggle() {
    if (this.state.playing) this.pause();
    else this.play();
  }

  seek(position: number) {
    const point = pointAtPosition(this.timeline, position);
    if (!point || this.state.phase !== "ready") return;
    this.touched = true;
    this.preferred = undefined;
    this.show(point);
    this.set({ notice: undefined });
    void this.sync(true);
  }

  skip(delta: number) {
    this.seek(this.state.position + delta);
  }

  timeAt(position: number): number | undefined {
    const point = pointAtPosition(this.timeline, position);
    return point && timeOf(this.timeline, point);
  }

  playParagraph(id: string) {
    const source = this.firstSources.get(id);
    if (!source || !this.attached || this.state.phase !== "ready") return;
    const point = sourcePoint(this.timeline, source);
    if (point || Date.now() - this.loadedAt <= GROWTH_AGE) {
      this.startAt(id, point);
      return;
    }
    void this.refresh().then((loaded) => {
      if (loaded && this.attached) this.startAt(id, sourcePoint(this.timeline, source));
    });
  }

  cue(time: number) {
    if (!this.attached || this.state.phase !== "ready") {
      this.cued = time;
      return;
    }
    this.cued = undefined;
    this.touched = true;
    this.preferred = undefined;
    const point = pointAtTime(this.timeline, time);
    if (!point) {
      this.set({ following: true, paragraph: activeParagraph(this.spans, time) });
      return;
    }
    stopReading();
    this.show(point);
    this.set({ playing: true, following: true, notice: undefined });
    void this.sync(true);
  }

  follow(following: boolean) {
    this.set({ following });
  }

  setRate(rate: PlaybackRate) {
    this.set({ rate });
    if (!this.attached) return;
    for (const audio of audioPair()) {
      audio.defaultPlaybackRate = rate;
      audio.playbackRate = rate;
    }
  }

  private get element() {
    return audioPair()[this.active];
  }

  private set(patch: Partial<RewindPlayerState>) {
    const keys = Object.keys(patch) as (keyof RewindPlayerState)[];
    if (keys.every((key) => Object.is(this.state[key], patch[key]))) return;
    this.state = { ...this.state, ...patch };
    for (const listener of [...this.listeners]) listener();
  }

  private show(point: AudioPoint) {
    this.point = point;
    const time = timeOf(this.timeline, point);
    this.set({
      position: positionOf(this.timeline, point),
      time,
      paragraph:
        this.touched && time !== undefined
          ? activeParagraph(this.spans, time, this.preferred)
          : undefined,
    });
  }

  private startAt(id: string, point: AudioPoint | undefined) {
    if (!point) {
      this.set({ notice: t("rewindPlayer.thereNoAudioThisPart") });
      return;
    }
    stopReading();
    this.touched = true;
    this.preferred = id;
    this.show(point);
    this.set({ playing: true, following: true, notice: undefined });
    void this.sync(true);
  }

  private applyCue() {
    if (this.cued !== undefined) this.cue(this.cued);
  }

  private async load() {
    if (!this.attached) return;
    this.set({ phase: "loading" });
    if (await this.refresh()) this.applyCue();
  }

  private refresh(): Promise<boolean> {
    if (this.refreshing) return this.refreshing;
    const run: Promise<boolean> = this.fetch().finally(() => {
      if (this.refreshing === run) this.refreshing = undefined;
    });
    this.refreshing = run;
    return run;
  }

  private async fetch(): Promise<boolean> {
    this.request?.abort();
    const request = new AbortController();
    this.request = request;
    try {
      const playlist = await this.api.rewindAudio(this.sessionId, request.signal);
      if (request.signal.aborted) return false;
      const timeline = audioTimeline(playlist.segments);
      if (!timeline.segments.length) {
        this.stop("unavailable");
        return false;
      }
      const expires = Date.parse(playlist.expiresAt);
      const point = this.point
        ? carriedPoint(this.timeline, this.point, timeline)
        : pointAtPosition(timeline, 0);
      this.timeline = timeline;
      this.loadedAt = Date.now();
      this.expiresAt = Math.max(
        Number.isFinite(expires) ? expires : 0,
        this.loadedAt + MINIMUM_LIFETIME,
      );
      this.set({ phase: "ready", total: timeline.total });
      if (point) {
        this.show(point);
        if (!this.state.playing) this.open(point, true);
      }
      return true;
    } catch (error) {
      if (request.signal.aborted) return false;
      this.stop(error instanceof ApiError && error.status === 404 ? "unavailable" : "failed");
      return false;
    }
  }

  private stop(phase: RewindPlayerPhase) {
    this.set({ phase, playing: false, waiting: false });
    if (this.attached) for (const audio of audioPair()) audio.pause();
  }

  private async sync(seek: boolean) {
    const turn = ++this.turn;
    if (!this.attached) return;
    let place = seek;
    if (Date.now() >= this.expiresAt - EXPIRY_MARGIN) {
      if (!(await this.refresh()) || turn !== this.turn || !this.attached) return;
      this.slots = [undefined, undefined];
      place = true;
    }
    if (!this.point) return;
    this.open(this.point, place);
    if (this.state.playing) this.start();
  }

  private open(point: AudioPoint, seek: boolean) {
    const segment = this.timeline.segments[point.index];
    if (!segment) return;
    const key = segmentKey(segment);
    let fresh = false;
    if (this.slots[this.active] !== key) {
      fresh = true;
      this.pendingSeek = undefined;
      if (this.slots[other(this.active)] === key) {
        this.element.pause();
        this.active = other(this.active);
      } else this.assign(this.active, segment);
    }
    if (seek || fresh) this.place(point.offset / 1000);
    this.assign(other(this.active), this.timeline.segments[point.index + 1]);
  }

  private clearSlot(slot: Slot) {
    const media = this.slotMedia[slot];
    media?.request.abort();
    if (media?.url) URL.revokeObjectURL(media.url);
    this.slotMedia[slot] = undefined;
    this.slots[slot] = undefined;
  }

  private assign(slot: Slot, segment: TimelineSegment | undefined) {
    const key = segment && segmentKey(segment);
    if (this.slots[slot] === key) return;
    this.clearSlot(slot);
    this.slots[slot] = key;
    const audio = audioPair()[slot];
    audio.removeAttribute("src");
    audio.load();
    if (!segment) return;
    const media: SlotMedia = { request: new AbortController() };
    this.slotMedia[slot] = media;
    void this.api.media(segment.url, media.request.signal).then((blob) => {
      if (media.request.signal.aborted || this.slotMedia[slot] !== media) return;
      media.url = URL.createObjectURL(blob);
      audio.defaultPlaybackRate = this.state.rate;
      audio.src = media.url;
      audio.playbackRate = this.state.rate;
      if (slot === this.active && this.state.playing) this.start();
    }).catch(() => {
      if (media.request.signal.aborted || this.slotMedia[slot] !== media) return;
      if (slot === this.active) void this.failed();
      else this.clearSlot(slot);
    });
  }

  private place(seconds: number) {
    const audio = this.element;
    if (audio.readyState >= 1) {
      this.pendingSeek = undefined;
      if (Math.abs(audio.currentTime - seconds) > 0.01) audio.currentTime = seconds;
    } else this.pendingSeek = seconds;
  }

  private start() {
    const audio = this.element;
    if (!this.slotMedia[this.active]?.url) {
      this.set({ waiting: true });
      return;
    }
    let attempt: Promise<void> | undefined;
    try {
      attempt = audio.play();
    } catch {
      attempt = undefined;
    }
    attempt?.catch((error: unknown) => {
      if (audio !== this.element || !this.state.playing) return;
      if ((error as { name?: string } | undefined)?.name === "NotAllowedError")
        this.set({ playing: false, waiting: false });
    });
  }

  private current(): { point: AudioPoint; segment: TimelineSegment } | undefined {
    const point = this.point;
    const segment = point && this.timeline.segments[point.index];
    return point && segment && this.slots[this.active] === segmentKey(segment)
      ? { point, segment }
      : undefined;
  }

  private tick() {
    const current = this.current();
    if (!current || this.pendingSeek !== undefined) return;
    this.show({
      index: current.point.index,
      offset: Math.min(current.segment.length, Math.max(0, this.element.currentTime * 1000)),
    });
  }

  private advance() {
    const current = this.current();
    if (!current) return;
    const next = current.point.index + 1;
    if (!this.timeline.segments[next]) {
      const end = pointAtPosition(this.timeline, this.timeline.total);
      if (end) this.show(end);
      this.set({ playing: false, waiting: false });
      return;
    }
    this.show({ index: next, offset: 0 });
    void this.sync(true);
  }

  private async failed() {
    const point = this.point;
    const segment = point && this.timeline.segments[point.index];
    if (!point || !segment) return;
    const key = segmentKey(segment);
    this.clearSlot(this.active);
    this.pendingSeek = undefined;
    if (!this.retried.has(key)) {
      this.retried.add(key);
      const turn = ++this.turn;
      if (!(await this.refresh()) || turn !== this.turn || !this.attached) return;
      this.slots = [undefined, undefined];
      void this.sync(true);
      return;
    }
    this.failures += 1;
    const next = point.index + 1;
    if (this.failures >= FAILURE_LIMIT || !this.timeline.segments[next]) {
      this.stop("ready");
      this.set({ notice: t("rewindPlayer.thisAudioCouldnTBe") });
      return;
    }
    this.show({ index: next, offset: 0 });
    this.set({ notice: t("rewindPlayer.skippedPartThatCouldnT") });
    void this.sync(true);
  }

  private readonly onMedia = (event: Event) => {
    const audio = this.element;
    if (event.currentTarget !== audio) {
      if (event.type === "error") this.clearSlot(other(this.active));
      return;
    }
    if (!this.slotMedia[this.active]?.url || audio.currentSrc !== this.slotMedia[this.active]?.url) return;
    switch (event.type) {
      case "loadedmetadata": {
        const seconds = this.pendingSeek;
        this.pendingSeek = undefined;
        if (seconds)
          audio.currentTime = Number.isFinite(audio.duration)
            ? Math.min(seconds, audio.duration)
            : seconds;
        break;
      }
      case "timeupdate":
        this.tick();
        break;
      case "playing": {
        const current = this.current();
        if (current) this.retried.delete(segmentKey(current.segment));
        this.failures = 0;
        this.set({ waiting: false });
        break;
      }
      case "waiting":
        if (this.state.playing) this.set({ waiting: true });
        break;
      case "pause":
        if (this.state.playing && audio.paused && !audio.ended)
          this.set({ playing: false, waiting: false });
        break;
      case "ended":
        this.advance();
        break;
      case "error":
        void this.failed();
        break;
    }
  };
}
