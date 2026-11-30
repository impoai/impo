import { useSyncExternalStore } from "react";

// One shared clock for relative labels ("5m ago"). It ticks once a minute while a
// label is mounted and the page is visible, and re-reads on return to the page.
let now = Date.now();
const listeners = new Set<() => void>();
let timer: ReturnType<typeof setTimeout> | undefined;
function tick() {
  clearTimeout(timer);
  timer = undefined;
  if (!listeners.size || document.visibilityState !== "visible") return;
  now = Date.now();
  listeners.forEach((listener) => listener());
  timer = setTimeout(tick, 60_000 - (now % 60_000) + 50);
}
function subscribe(listener: () => void) {
  listeners.add(listener);
  if (listeners.size === 1) {
    document.addEventListener("visibilitychange", tick);
    tick();
  }
  return () => {
    listeners.delete(listener);
    if (listeners.size) return;
    document.removeEventListener("visibilitychange", tick);
    clearTimeout(timer);
    timer = undefined;
  };
}

/** The current time in ms, renewed each minute; read it only in a small label component. */
export function useMinuteClock() {
  return useSyncExternalStore(
    subscribe,
    () => now,
    () => now,
  );
}
