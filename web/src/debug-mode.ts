import { useSyncExternalStore } from "react";

// Debug mode (contracts/internal/debug.md): a switch any user can turn on, seven taps on the
// version line in Settings (also shown in About Impo). It belongs to this browser or desktop app, not the account, so it
// survives sign-out (clearAccountStorage only removes account-scoped keys).
const enabledKey = "impo:debug";
const overlayKey = "impo:debug:overlay";
const changeEvent = "impo:debug-change";

function read(key: string) {
  try {
    return localStorage.getItem(key) === "on";
  } catch {
    return false;
  }
}
function write(key: string, value: boolean) {
  try {
    if (value) localStorage.setItem(key, "on");
    else localStorage.removeItem(key);
  } catch {
    // Storage may be unavailable; the switch then lasts only until reload.
  }
  window.dispatchEvent(new Event(changeEvent));
}
function subscribe(listener: () => void) {
  window.addEventListener(changeEvent, listener);
  window.addEventListener("storage", listener);
  return () => {
    window.removeEventListener(changeEvent, listener);
    window.removeEventListener("storage", listener);
  };
}

export const debugMode = {
  enabled: () => read(enabledKey),
  setEnabled: (value: boolean) => write(enabledKey, value),
  /** The frame rate and memory readout; shown only while Debug mode is on. */
  overlay: () => read(overlayKey),
  setOverlay: (value: boolean) => write(overlayKey, value),
};

export function useDebugMode() {
  return useSyncExternalStore(subscribe, debugMode.enabled);
}
export function useDebugOverlay() {
  return useSyncExternalStore(subscribe, debugMode.overlay);
}

/** Seven taps, each within two seconds of the last, switch Debug mode; answers the new state then. */
export function debugTapCounter() {
  let taps = 0;
  let last = 0;
  return (): boolean | undefined => {
    const now = Date.now();
    taps = now - last <= 2000 ? taps + 1 : 1;
    last = now;
    if (taps < 7) return undefined;
    taps = 0;
    const on = !debugMode.enabled();
    debugMode.setEnabled(on);
    return on;
  };
}
