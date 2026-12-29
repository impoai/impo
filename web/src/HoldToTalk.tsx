import { useCallback, useEffect, useRef, useState, type KeyboardEvent, type PointerEvent } from "react";
import { HOLD_DELAY_MS, HoldGesture, type HoldZone, type InputMode } from "./composer-hold";

// The keyboard's hold has no pointer; it uses this id.
const KEY_POINTER = -1;
const area = () => ({ width: window.innerWidth, height: window.innerHeight });
const keyZones: Record<string, HoldZone> = { ArrowLeft: "cancel", ArrowRight: "text", ArrowDown: "send" };

export interface HoldStart {
  fromKeys: boolean;
  fromBar: boolean;
  x?: number;
}

/**
 * Hold-to-talk across the composer (docs/composer.md). In voice mode the whole
 * composer is the hold target, apart from its other buttons; in text mode only the
 * empty field is, after HOLD_DELAY_MS. Space held on the focused Hold to talk bar
 * records too. Pointer capture keeps the release and the slide-up on the composer.
 */
export function useHoldToTalk({
  mode,
  canHold,
  fieldHold = true,
  onBegin,
  onZone,
  onRelease,
  onInterrupt,
}: {
  mode: InputMode;
  canHold: boolean;
  fieldHold?: boolean;
  onBegin: (start: HoldStart) => void;
  onZone: (zone: HoldZone) => void;
  onRelease: (zone: HoldZone) => void;
  onInterrupt: () => void;
}) {
  const gesture = useRef(new HoldGesture());
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const target = useRef<HTMLElement | null>(null);
  const fromBar = useRef(false);
  const [holding, setHolding] = useState(false);
  const callbacks = useRef({ onBegin, onZone, onRelease, onInterrupt });
  callbacks.current = { onBegin, onZone, onRelease, onInterrupt };

  const begin = (started: boolean) => {
    if (!started) return;
    const pointer = gesture.current.pointerId;
    const fromKeys = pointer === KEY_POINTER;
    if (pointer !== undefined && !fromKeys)
      try {
        target.current?.setPointerCapture(pointer);
      } catch {}
    setHolding(true);
    callbacks.current.onBegin({ fromKeys, fromBar: fromBar.current, ...(fromKeys ? {} : { x: gesture.current.origin.x }) });
  };
  const steer = (zone: HoldZone | null) => {
    if (zone) callbacks.current.onZone(zone);
  };
  const release = (zone: HoldZone | null) => {
    clearTimeout(timer.current);
    if (!zone) return;
    setHolding(false);
    callbacks.current.onRelease(zone);
  };
  const interrupt = () => {
    clearTimeout(timer.current);
    if (!gesture.current.end()) return;
    setHolding(false);
    callbacks.current.onInterrupt();
  };
  const end = () => {
    if (gesture.current.phase !== "holding") return;
    gesture.current.end();
    setHolding(false);
  };
  const move = (event: { pointerId: number; clientX: number; clientY: number }) =>
    steer(gesture.current.move(event.pointerId, event.clientX, event.clientY, area()));
  const up = (event: { pointerId: number; clientX: number; clientY: number }) => {
    if (event.pointerId === gesture.current.pointerId)
      release(gesture.current.up(event.pointerId, { x: event.clientX, y: event.clientY }, area()));
  };

  useEffect(() => {
    if (!holding) return;
    const key = (event: globalThis.KeyboardEvent) => {
      if (event.key === "Escape") {
        event.preventDefault();
        if (gesture.current.end()) release("cancel");
      } else if (keyZones[event.key]) {
        event.preventDefault();
        steer(gesture.current.steer(keyZones[event.key]));
      }
    };
    const hidden = () => { if (document.hidden) interrupt(); };
    const cancel = (event: globalThis.PointerEvent) => {
      if (event.pointerId === gesture.current.pointerId) interrupt();
    };
    window.addEventListener("pointermove", move);
    window.addEventListener("pointerup", up);
    window.addEventListener("pointercancel", cancel);
    window.addEventListener("keydown", key);
    window.addEventListener("blur", interrupt);
    document.addEventListener("visibilitychange", hidden);
    return () => {
      window.removeEventListener("pointermove", move);
      window.removeEventListener("pointerup", up);
      window.removeEventListener("pointercancel", cancel);
      window.removeEventListener("keydown", key);
      window.removeEventListener("blur", interrupt);
      document.removeEventListener("visibilitychange", hidden);
    };
  }, [holding]);
  useEffect(() => () => {
    clearTimeout(timer.current);
    const pointer = gesture.current.pointerId;
    if (pointer !== undefined && pointer !== KEY_POINTER) {
      try { target.current?.releasePointerCapture(pointer); } catch { /* Already released. */ }
    }
    if (gesture.current.end()) callbacks.current.onInterrupt();
    target.current = null;
    setHolding(false);
  }, []);
  const touchArea = useCallback((element: HTMLElement | null) => {
    if (!element) return;
    const still = (event: TouchEvent) => {
      if (gesture.current.phase === "holding" && event.cancelable) event.preventDefault();
    };
    element.addEventListener("touchmove", still, { passive: false });
    return () => element.removeEventListener("touchmove", still);
  }, []);

  const press = {
    onPointerDown(event: PointerEvent<HTMLElement>) {
      if (!canHold || (event.pointerType === "mouse" && event.button !== 0)) return;
      const element = event.target instanceof Element ? event.target : null;
      if (!element) return;
      const bar = element.closest("[data-hold-bar]");
      if (mode === "voice") {
        if (!bar && element.closest("button, a, input, [role='button']")) return;
      } else if (!bar && (!fieldHold || !element.closest("textarea"))) return;
      if (gesture.current.phase !== "idle") return;
      target.current = event.currentTarget;
      const immediate = mode === "voice" || !!bar;
      fromBar.current = !!bar;
      // No text selection or focus change under a voice-mode press.
      if (immediate) event.preventDefault();
      if (gesture.current.down(event.pointerId, event.clientX, event.clientY, immediate)) begin(true);
      else timer.current = setTimeout(() => begin(gesture.current.elapsed()), HOLD_DELAY_MS);
    },
    onPointerMove: move,
    onPointerUp: up,
    onPointerCancel(event: PointerEvent<HTMLElement>) {
      if (event.pointerId === gesture.current.pointerId) interrupt();
    },
    onContextMenu(event: { preventDefault(): void }) {
      // A long touch would otherwise open the system menu over the recording.
      if (gesture.current.phase !== "idle") event.preventDefault();
    },
  };
  const bar = {
    "data-hold-bar": "",
    onKeyDown(event: KeyboardEvent<HTMLElement>) {
      if (event.key !== " ") return;
      event.preventDefault();
      if (event.repeat || !canHold || gesture.current.phase !== "idle") return;
      fromBar.current = true;
      begin(gesture.current.down(KEY_POINTER, 0, 0, true));
    },
    onKeyUp(event: KeyboardEvent<HTMLElement>) {
      if (event.key !== " ") return;
      // Keeps the button's own Space activation from firing a click.
      event.preventDefault();
      release(gesture.current.up(KEY_POINTER));
    },
  };
  const keys = {
    press() {
      if (!canHold || gesture.current.phase !== "idle") return;
      fromBar.current = false;
      begin(gesture.current.down(KEY_POINTER, 0, 0, true));
    },
    release() {
      release(gesture.current.up(KEY_POINTER));
    },
    interrupt() {
      if (gesture.current.pointerId === KEY_POINTER) interrupt();
    },
  };
  return { holding, area: press, bar, keys, touchArea, interrupt, end };
}
