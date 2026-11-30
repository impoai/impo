import type { DesktopAttention } from "../../contracts/desktop";

type Listener = () => void;

const listeners = new Set<Listener>();
let desktop: DesktopAttention | undefined;
let started = false;

const emit = () => listeners.forEach((listener) => listener());

function start() {
  if (started || typeof document === "undefined") return;
  started = true;
  document.addEventListener("visibilitychange", emit);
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
