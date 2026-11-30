import { useCallback, useLayoutEffect, useRef } from "react";

/** Capture at the start of user work. A hidden/unmounted page cannot later steal navigation or focus. */
export function usePageWork() {
  const generation = useRef(0);
  const active = useRef(false);
  useLayoutEffect(() => {
    active.current = true;
    generation.current++;
    return () => {
      active.current = false;
      generation.current++;
    };
  }, []);
  return useCallback(() => {
    const started = generation.current;
    return () => active.current && generation.current === started;
  }, []);
}

/** One visible-frame read at a time; hiding clears both the browser work and its pending marker. */
export function usePageFrame() {
  const frame = useRef<number | null>(null);
  const pageWork = usePageWork();
  useLayoutEffect(
    () => () => {
      if (frame.current !== null) cancelAnimationFrame(frame.current);
      frame.current = null;
    },
    [],
  );
  return useCallback(
    (read: () => void) => {
      const current = pageWork();
      if (frame.current !== null || !current()) return;
      frame.current = requestAnimationFrame(() => {
        if (!current()) return;
        frame.current = null;
        read();
      });
    },
    [pageWork],
  );
}
