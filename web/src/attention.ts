import type { DesktopAttention } from "../../contracts/desktop";
import { PRESENCE_IDLE_MS } from "./presence-logic";

type Listener = () => void;

const listeners = new Set<Listener>();
const attendedListeners = new Set<Listener>();
const ATTENDED_EMIT_MS = 1000;
let desktop: DesktopAttention | undefined;
let started = false;
let away = false;
let lastInput = Number.NEGATIVE_INFINITY;
let lastEmit = Number.NEGATIVE_INFINITY;

const emitAttended = () => {
  lastEmit = Date.now();
  attendedListeners.forEach((listener) => listener());
};
const emit = () => {
  listeners.forEach((listener) => listener());
  emitAttended();
};

function input(event: Event) {
  if (away && event.type === "pointermove") return;
  const returned = away || Date.now() - lastInput >= PRESENCE_IDLE_MS;
  away = false;
  lastInput = Date.now();
  if (returned || lastInput - lastEmit >= ATTENDED_EMIT_MS) emitAttended();
}

function start() {
  if (started || typeof document === "undefined") return;
  started = true;
  away = !document.hasFocus();
  lastInput = Date.now();
  document.addEventListener("visibilitychange", () => {
    if (!away) lastInput = Date.now();
    emit();
  });
  window.addEventListener("blur", () => {
    away = !document.hasFocus();
    emitAttended();
  });
  window.addEventListener("focus", () => {
    away = false;
    lastInput = Date.now();
    emitAttended();
  });
  for (const name of ["pointerdown", "pointermove", "keydown", "wheel", "touchstart"])
    window.addEventListener(name, input, { capture: true, passive: true });
  const bridge = window.impoDesktop;
  if (!bridge?.attention || !bridge.onAttention) return;
  const take = (next: DesktopAttention) => {
    if (desktop?.visible === next.visible && desktop.active === next.active)
      return;
    desktop = { visible: next.visible === true, active: next.active === true };
    emit();
  };
  bridge.onAttention(take);
  void bridge.attention().then(take, () => undefined);
}

export function pageShown(): boolean {
  start();
  if (desktop) return desktop.visible;
  return typeof document !== "undefined" && document.visibilityState === "visible";
}

export function attended({ shown, away, systemActive, sinceInput }: {
  shown: boolean;
  away: boolean;
  systemActive: boolean | undefined;
  sinceInput: number;
}): boolean {
  return shown && !away && (systemActive ?? sinceInput < PRESENCE_IDLE_MS);
}

export function pageAttended(): boolean {
  const shown = pageShown();
  if (!shown || typeof window === "undefined") return false;
  if (window.impoDesktop?.attention && window.impoDesktop.onAttention && !desktop) return false;
  return attended({
    shown,
    away: away || !document.hasFocus(),
    systemActive: desktop?.active,
    sinceInput: Date.now() - lastInput,
  });
}

export function onAttendedChange(listener: Listener): () => void {
  start();
  attendedListeners.add(listener);
  return () => {
    attendedListeners.delete(listener);
  };
}

export function desktopActive(): boolean | undefined {
  start();
  return desktop?.active;
}

export function onAttentionChange(listener: Listener): () => void {
  start();
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}
