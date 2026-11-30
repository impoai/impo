import { useEffect, useRef, useState, type KeyboardEvent, type PointerEvent } from "react";
import { HOLD_DELAY_MS, HoldGesture, type HoldAction, type InputMode } from "./composer-hold";

// The keyboard's hold has no pointer; it uses this id.
const KEY_POINTER = -1;

/**
 * Hold-to-talk across the composer (docs/composer.md). In voice mode the whole
 * composer is the hold target, apart from its other buttons; in text mode only the
 * empty field is, after HOLD_DELAY_MS. Space held on the focused Hold to talk bar
 * records too. Pointer capture keeps the release and the slide-up on the composer.
 */
export function useHoldToTalk({
  mode,
  canHold,
  onBegin,
  onSend,
  onCancel,
  onTap,
  onInterrupt,
}: {
  mode: InputMode;
  canHold: boolean;
  onBegin: (fromKeys: boolean) => void;
  onSend: () => void;
  onCancel: () => void;
  onTap: () => void;
  onInterrupt: () => void;
}) {
  const gesture = useRef(new HoldGesture());
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const target = useRef<HTMLElement | null>(null);
  const [holding, setHolding] = useState(false);
  const [cancelled, setCancelled] = useState(false);
  const callbacks = useRef({ onBegin, onSend, onCancel, onTap, onInterrupt });
  callbacks.current = { onBegin, onSend, onCancel, onTap, onInterrupt };

  const act = (action: HoldAction | null) => {
    if (!action) return;
    if (action === "begin") {
      const pointer = gesture.current.pointerId;
      if (pointer !== undefined && pointer !== KEY_POINTER)
        try {
          target.current?.setPointerCapture(pointer);
        } catch {
          // The pointer is already gone; its pointerup or pointercancel still ends the hold.
        }
      setHolding(true);
      setCancelled(false);
      callbacks.current.onBegin(pointer === KEY_POINTER);
    } else if (action === "cancelling" || action === "resumed") {
      setCancelled(action === "cancelling");
    } else {
      setHolding(false);
      setCancelled(false);
      if (action === "send") callbacks.current.onSend();
      else if (action === "tap") callbacks.current.onTap();
      else if (action === "interrupt") callbacks.current.onInterrupt();
      else callbacks.current.onCancel();
    }
  };
  const abort = (reason: "cancel" | "interrupt" = "cancel") => {
    clearTimeout(timer.current);
    act(gesture.current.abort(reason));
  };

  useEffect(() => {
    if (!holding) return;
    const key = (event: globalThis.KeyboardEvent) => {
      if (event.key === "Escape") {
        event.preventDefault();
        abort();
      }
    };
    const hidden = () => document.hidden && abort("interrupt");
    // Pointer capture can be refused (a synthetic or already-lifted pointer); the window still
    // sees the slide and the release when the pointer leaves the composer.
    const move = (event: globalThis.PointerEvent) =>
      act(gesture.current.move(event.pointerId, event.clientX, event.clientY));
    const up = (event: globalThis.PointerEvent) => {
      clearTimeout(timer.current);
      act(gesture.current.up(event.pointerId, event.clientY));
    };
    const cancel = (event: globalThis.PointerEvent) => {
      if (event.pointerId === gesture.current.pointerId) abort("interrupt");
    };
    const lost = () => abort("interrupt");
    window.addEventListener("pointermove", move);
    window.addEventListener("pointerup", up);
    window.addEventListener("pointercancel", cancel);
    window.addEventListener("keydown", key);
    window.addEventListener("blur", lost);
    document.addEventListener("visibilitychange", hidden);
    return () => {
      window.removeEventListener("pointermove", move);
      window.removeEventListener("pointerup", up);
      window.removeEventListener("pointercancel", cancel);
      window.removeEventListener("keydown", key);
      window.removeEventListener("blur", lost);
      document.removeEventListener("visibilitychange", hidden);
    };
  }, [holding]);
  useEffect(() => () => {
    clearTimeout(timer.current);
    const pointer = gesture.current.pointerId;
    if (pointer !== undefined && pointer !== KEY_POINTER) {
      try { target.current?.releasePointerCapture(pointer); } catch { /* Already released. */ }
    }
    if (gesture.current.abort("interrupt")) callbacks.current.onInterrupt();
    target.current = null;
    setHolding(false);
    setCancelled(false);
  }, []);

  const area = {
    onPointerDown(event: PointerEvent<HTMLElement>) {
      if (!canHold || (event.pointerType === "mouse" && event.button !== 0)) return;
      const element = event.target instanceof Element ? event.target : null;
      if (!element) return;
      const bar = element.closest("[data-hold-bar]");
      if (mode === "voice") {
        if (!bar && element.closest("button, a, input, [role='button']")) return;
      } else if (!element.closest("textarea")) return;
      target.current = event.currentTarget;
      const immediate = mode === "voice";
      // No text selection or focus change under a voice-mode press.
      if (immediate) event.preventDefault();
      const action = gesture.current.down(event.pointerId, event.clientX, event.clientY, immediate);
      if (action) act(action);
      else
        timer.current = setTimeout(() => act(gesture.current.elapsed()), HOLD_DELAY_MS);
    },
    onPointerMove(event: PointerEvent<HTMLElement>) {
      act(gesture.current.move(event.pointerId, event.clientX, event.clientY));
    },
    onPointerUp(event: PointerEvent<HTMLElement>) {
      clearTimeout(timer.current);
      act(gesture.current.up(event.pointerId, event.clientY));
    },
    onPointerCancel(event: PointerEvent<HTMLElement>) {
      if (event.pointerId === gesture.current.pointerId) abort("interrupt");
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
      if (!event.repeat && canHold) act(gesture.current.down(KEY_POINTER, 0, 0, true));
    },
    onKeyUp(event: KeyboardEvent<HTMLElement>) {
      if (event.key !== " ") return;
      // Keeps the button's own Space activation from firing a click.
      event.preventDefault();
      act(gesture.current.up(KEY_POINTER));
    },
  };
  const keys = {
    press() {
      if (canHold) act(gesture.current.down(KEY_POINTER, 0, 0, true));
    },
    release() {
      act(gesture.current.up(KEY_POINTER));
    },
    interrupt() {
      if (gesture.current.pointerId === KEY_POINTER) abort("interrupt");
    },
  };
  return { holding, cancelled, area, bar, keys };
}
