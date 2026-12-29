import { useSyncExternalStore } from "react";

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
export function subscribeDebugMode(listener: () => void) {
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
  return useSyncExternalStore(subscribeDebugMode, debugMode.enabled);
}
export function useDebugOverlay() {
  return useSyncExternalStore(subscribeDebugMode, debugMode.overlay);
}
