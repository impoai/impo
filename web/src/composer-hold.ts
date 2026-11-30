/** Holding the empty field in text mode waits this long, so a click still focuses it. */
export const HOLD_DELAY_MS = 350;
/** How far up the pointer must travel to cancel, in CSS pixels (iOS uses 65 points). */
export const CANCEL_DISTANCE = 65;
/** Movement that turns a waiting press into an ordinary click, drag or scroll. */
export const PRESS_SLOP = 12;

export type InputMode = "text" | "voice";
export const INPUT_MODE_KEY = "composer.inputMode";

export function readInputMode(storage: Pick<Storage, "getItem"> | undefined): InputMode {
  try {
    return storage?.getItem(INPUT_MODE_KEY) === "voice" ? "voice" : "text";
  } catch {
    return "text";
  }
}

export function saveInputMode(storage: Pick<Storage, "setItem"> | undefined, mode: InputMode) {
  try {
    storage?.setItem(INPUT_MODE_KEY, mode);
  } catch {
    // Private windows and blocked storage: the mode lasts for this page only.
  }
}

export type HoldPhase = "idle" | "pressing" | "holding";
/** What the caller does next: start recording, stop and send, stop and discard. */
export type HoldAction = "begin" | "send" | "cancel" | "cancelling" | "resumed" | "tap" | "interrupt";

export class HoldGesture {
  phase: HoldPhase = "idle";
  cancelled = false;
  pointerId: number | undefined;
  private x = 0;
  private y = 0;
  private at = 0;
  private immediate = false;
  private moved = false;

  /** A press on the hold target; `immediate` for the Hold to talk bar, delayed on the field. */
  down(pointerId: number, x: number, y: number, immediate: boolean, now = Date.now()): HoldAction | null {
    if (this.phase !== "idle") return null;
    Object.assign(this, { pointerId, x, y, cancelled: false, at: now, immediate, moved: false });
    this.phase = immediate ? "holding" : "pressing";
    return immediate ? "begin" : null;
  }

  /** The delay of a waiting press has passed. */
  elapsed(): HoldAction | null {
    if (this.phase !== "pressing") return null;
    this.phase = "holding";
    return "begin";
  }

  move(pointerId: number, x: number, y: number): HoldAction | null {
    if (pointerId !== this.pointerId) return null;
    if (this.phase === "pressing") {
      if (Math.hypot(x - this.x, y - this.y) > PRESS_SLOP) this.reset();
      return null;
    }
    if (this.phase !== "holding") return null;
    if (Math.hypot(x - this.x, y - this.y) > PRESS_SLOP) this.moved = true;
    const cancelled = this.y - y > CANCEL_DISTANCE;
    if (cancelled === this.cancelled) return null;
    this.cancelled = cancelled;
    return cancelled ? "cancelling" : "resumed";
  }

  up(pointerId: number, y?: number, now = Date.now()): HoldAction | null {
    if (pointerId !== this.pointerId) return null;
    const holding = this.phase === "holding";
    const cancelled = this.cancelled || (y !== undefined && this.y - y > CANCEL_DISTANCE);
    const tap = this.immediate && !this.moved && !cancelled && now - this.at < HOLD_DELAY_MS;
    this.reset();
    if (!holding) return null;
    return tap ? "tap" : cancelled ? "cancel" : "send";
  }

  /** The browser took the pointer (scroll, system gesture), Escape, or the page hid. */
  abort(reason: "cancel" | "interrupt" = "cancel"): HoldAction | null {
    const holding = this.phase === "holding";
    this.reset();
    return holding ? reason : null;
  }

  private reset() {
    this.phase = "idle";
    this.cancelled = false;
    this.pointerId = undefined;
    this.moved = false;
  }
}

/** The overlay line while holding, the same copy as iOS. */
export const holdHint = (cancelled: boolean, mode: InputMode) =>
  cancelled ? "Release to cancel" : holdSends(mode) ? "Release to send · Slide up to cancel" : "Release to insert · Slide up to cancel";

export const holdSends = (mode: InputMode) => mode === "voice";

export const voiceTextGoes = (info: { mode: string; stoppedBy?: string }, mode: InputMode): "send" | "insert" =>
  info.mode === "hold" && !info.stoppedBy && holdSends(mode) ? "send" : "insert";

/**
 * The control beside the input, as on iOS: Send once there is text, or files in text
 * mode; otherwise the mode toggle. Files never leave voice mode: the Hold to talk bar
 * stays and a released clip takes them along (docs/composer.md).
 */
export function composerControl({ mode, hasText, files }: { mode: InputMode; hasText: boolean; files: number }): "send" | "mode" {
  return hasText || (files > 0 && mode === "text") ? "send" : "mode";
}

/** A hold records only without text and once every file is uploaded, so words never leave without their file. */
export function canHoldWith({ hasText, uploading }: { hasText: boolean; uploading: boolean }): boolean {
  return !hasText && !uploading;
}

export function showsVoiceKeyHint(state: { keyboard: boolean; focusFree: boolean; dialogFree: boolean; canHold: boolean; empty: boolean; idle: boolean }): boolean {
  return state.keyboard && state.focusFree && state.dialogFree && state.canHold && state.empty && state.idle;
}
