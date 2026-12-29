import { t } from "./i18n/runtime";
/** Holding the empty field in text mode waits this long, so a click still focuses it. */
export const HOLD_DELAY_MS = 350;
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
export type HoldZone = "send" | "cancel" | "text";
export type HoldArea = { width: number; height: number };

const SEND_BAND = 170;
const WIDE_SCREEN = 640;
const CIRCLES = 160;

export function holdCenter(x: number | undefined, width: number): number {
  if (x === undefined || width < WIDE_SCREEN) return width / 2;
  return Math.min(width - CIRCLES, Math.max(CIRCLES, x));
}

export function holdZone(point: { x: number; y: number }, origin: { x: number; y: number }, area: HoldArea): HoldZone {
  if (point.y >= Math.min(area.height - SEND_BAND, origin.y - CANCEL_DISTANCE)) return "send";
  return point.x < holdCenter(origin.x, area.width) ? "cancel" : "text";
}

export class HoldGesture {
  phase: HoldPhase = "idle";
  zone: HoldZone = "send";
  pointerId: number | undefined;
  private x = 0;
  private y = 0;

  down(pointerId: number, x: number, y: number, immediate: boolean): boolean {
    if (this.phase !== "idle") return false;
    Object.assign(this, { pointerId, x, y, zone: "send" });
    this.phase = immediate ? "holding" : "pressing";
    return immediate;
  }

  /** The delay of a waiting press has passed. */
  elapsed(): boolean {
    if (this.phase !== "pressing") return false;
    this.phase = "holding";
    return true;
  }

  move(pointerId: number, x: number, y: number, area: HoldArea): HoldZone | null {
    if (pointerId !== this.pointerId) return null;
    if (this.phase === "pressing") {
      if (Math.hypot(x - this.x, y - this.y) > PRESS_SLOP) this.reset();
      return null;
    }
    return this.phase === "holding" ? this.steer(holdZone({ x, y }, this.origin, area)) : null;
  }

  steer(zone: HoldZone): HoldZone | null {
    if (this.phase !== "holding" || zone === this.zone) return null;
    this.zone = zone;
    return zone;
  }

  up(pointerId: number, point?: { x: number; y: number }, area?: HoldArea): HoldZone | null {
    if (pointerId !== this.pointerId) return null;
    const zone = this.phase !== "holding" ? null : point && area ? holdZone(point, this.origin, area) : this.zone;
    this.reset();
    return zone;
  }

  end(): boolean {
    const holding = this.phase === "holding";
    this.reset();
    return holding;
  }

  get origin() {
    return { x: this.x, y: this.y };
  }

  private reset() {
    this.phase = "idle";
    this.zone = "send";
    this.pointerId = undefined;
  }
}

export const zoneHint = (zone: HoldZone, inserts: boolean) =>
  zone === "cancel" ? t("composerHold.releaseCancel") : zone === "text" ? t("composerHold.releaseEditText")
    : inserts ? t("composerHold.releaseInsert") : t("composerHold.releaseSend");

export function composerControl({ hasText, files }: { mode: InputMode; hasText: boolean; files: number }): "send" | "mode" {
  return hasText || files > 0 ? "send" : "mode";
}

/** A hold records only without text and once every file is uploaded, so words never leave without their file. */
export function canHoldWith({ hasText, uploading }: { hasText: boolean; uploading: boolean }): boolean {
  return !hasText && !uploading;
}

export function composerActionsBlocked(state: {
  keepingFiles: boolean;
  recovering: boolean;
  recording: boolean;
  voiceBusy: boolean;
}) {
  return state.keepingFiles || state.recovering || state.recording || state.voiceBusy;
}

export function showsVoiceKeyHint(state: { keyboard: boolean; focusFree: boolean; dialogFree: boolean; canHold: boolean; empty: boolean; idle: boolean }): boolean {
  return state.keyboard && state.focusFree && state.dialogFree && state.canHold && state.empty && state.idle;
}
