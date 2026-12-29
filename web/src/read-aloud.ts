import { t } from "./i18n/runtime";
import { useSyncExternalStore } from "react";
import { ApiError, type ImpoClient } from "./api/client";

export type ReadAloudPhase = "idle" | "loading" | "playing";
type ReadAloud = { messageId?: string; phase: ReadAloudPhase };

/**
 * One reply reads aloud at a time across the app (contracts/message-actions.md).
 * Starting another reply, or stopping, ends the current one.
 *
 * Every reply plays through one audio element. A tap unlocks it once (`unlockAudio`), so a
 * browser that allows sound only after a tap also allows the later automatic play (Auto read).
 */
let state: ReadAloud = { phase: "idle" };
let element: HTMLAudioElement | undefined;
let unlocked = false;
/** The reading in progress: its request, whether it started on its own, and its retry wait. */
type Reading = {
  controller: AbortController;
  automatic: boolean;
  retries: boolean;
  waiting: boolean;
  settle?: () => void;
  mediaURL?: string;
};
let reading: Reading | undefined;
const listeners = new Set<() => void>();
const failureListeners = new Set<(messageId: string) => void>();
const stopListeners = new Set<() => void>();
/** Auto read asks again after 1 s and then after 3 s when the speech link trails the finish. */
export const AUTO_READ_RETRY_DELAYS = [1000, 3000];
/** An empty WAV: playing it inside a tap unlocks the element for later plays. */
export const SILENCE =
  "data:audio/wav;base64,UklGRiwAAABXQVZFZm10IBAAAAABAAEAQB8AAEAfAAABAAgAZGF0YQgAAACAgICAgICAgA==";

function set(next: ReadAloud) {
  state = next;
  listeners.forEach((listener) => listener());
}
function player() {
  return (element ??= new Audio());
}

/**
 * Call inside a tap or key press (the switch turning on, a send, Read aloud): the browser then lets
 * the one audio element play later without a tap. It never interrupts a reply that is reading.
 */
export function unlockAudio() {
  if (unlocked || state.phase !== "idle") return;
  const audio = player();
  unlocked = true;
  audio.src = SILENCE;
  let played: Promise<void> | undefined;
  try {
    played = audio.play();
  } catch {
    unlocked = false;
    return;
  }
  void played
    ?.then(() => {
      if (audio.src === SILENCE) audio.pause();
    })
    .catch((error: unknown) => {
      // Refused (no tap): a later tap tries again. Interrupted by a reply's link: it worked.
      if ((error as { name?: string })?.name === "NotAllowedError") unlocked = false;
    });
}

/** Stops playback; with an ID, only when that reply is the one reading. */
export function stopReading(messageId?: string) {
  if (messageId && state.messageId !== messageId) return;
  if (!messageId) stopListeners.forEach((listener) => listener());
  const current = reading;
  reading = undefined;
  current?.controller.abort();
  current?.settle?.();
  if (element) {
    element.onplaying = element.onended = element.onerror = null;
    element.pause();
    element.removeAttribute("src");
    element.load();
  }
  if (current?.mediaURL) URL.revokeObjectURL(current.mediaURL);
  if (state.phase !== "idle") set({ phase: "idle" });
}

/**
 * The person did something else (tapped the action row, sent a message): an automatic read that is
 * waiting to ask again gives up quietly, and one whose first request is out does not ask again.
 */
export function cancelAutoReadRetries() {
  if (!reading?.automatic || state.phase === "playing") return;
  reading.retries = false;
  if (reading.waiting) stopReading();
}

/** The speech link may not exist yet right after the finish (contracts/message-actions.md, Timing). */
function trailingLink(error: unknown) {
  return (
    error instanceof ApiError &&
    ((error.status === 404 && error.code === "not_found") ||
      (error.status === 409 && error.code === "nothing_to_read"))
  );
}
function wait(ms: number, signal: AbortSignal) {
  return new Promise<void>((resolve, reject) => {
    const timer = setTimeout(resolve, ms);
    signal.addEventListener(
      "abort",
      () => {
        clearTimeout(timer);
        reject(signal.reason);
      },
      { once: true },
    );
  });
}

/**
 * Resolves when playback ends or is stopped. A reply that cannot be read rejects and tells the
 * failure listeners, so its action row shows "Couldn't read this reply aloud". `automatic` is
 * Auto read: a 404/409 asks again after 1 s and 3 s first.
 */
export async function startReading(
  api: ImpoClient,
  messageId: string,
  { automatic = false }: { automatic?: boolean } = {},
): Promise<void> {
  stopReading();
  const current: Reading = {
    controller: new AbortController(),
    automatic,
    retries: automatic,
    waiting: false,
  };
  reading = current;
  set({ messageId, phase: "loading" });
  const active = () => reading === current;
  try {
    let url: string | undefined;
    for (let attempt = 0; url === undefined; attempt++) {
      try {
        url = await api.speech(messageId, current.controller.signal);
      } catch (error) {
        if (!active() || !automatic || !trailingLink(error)) throw error;
        // The person did something else meanwhile: Auto read gives up quietly.
        if (!current.retries) return stopReading();
        const delay = AUTO_READ_RETRY_DELAYS[attempt];
        if (delay === undefined) throw error;
        current.waiting = true;
        await wait(delay, current.controller.signal);
        current.waiting = false;
      }
      if (!active()) return;
    }
    const blob = await api.media(url, current.controller.signal);
    if (!active()) return;
    const mediaURL = URL.createObjectURL(blob);
    current.mediaURL = mediaURL;
    const audio = player();
    await new Promise<void>((resolve, reject) => {
      current.settle = resolve;
      audio.onplaying = () => {
        if (active()) set({ messageId, phase: "playing" });
      };
      audio.onended = () => resolve();
      audio.onerror = () => reject(new Error(t("readAloud.playbackFailed")));
      audio.src = mediaURL;
      audio.play().catch(reject);
    });
    if (active()) stopReading();
  } catch (error) {
    if (!active()) return;
    stopReading();
    failureListeners.forEach((listener) => listener(messageId));
    throw error;
  }
}

/** Calls `listener` with the reply's ID when it could not be read aloud. */
export function onReadAloudFailed(listener: (messageId: string) => void) {
  failureListeners.add(listener);
  return () => {
    failureListeners.delete(listener);
  };
}
export function onReadingStopped(listener: () => void) {
  stopListeners.add(listener);
  return () => {
    stopListeners.delete(listener);
  };
}
function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}
export function useReadAloud(messageId: string): ReadAloudPhase {
  return useSyncExternalStore(subscribe, () =>
    state.messageId === messageId ? state.phase : "idle",
  );
}
export function useReadAloudPhase(): ReadAloudPhase {
  return useSyncExternalStore(subscribe, () => state.phase, () => "idle");
}
/** Which reply is reading or loading, if any, and whether Auto read started it. */
export function readingMessage():
  | { messageId: string; phase: ReadAloudPhase; automatic: boolean }
  | undefined {
  return state.messageId && state.phase !== "idle"
    ? { messageId: state.messageId, phase: state.phase, automatic: !!reading?.automatic }
    : undefined;
}
