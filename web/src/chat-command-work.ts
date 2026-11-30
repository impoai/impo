import { useCallback, useMemo, useState } from "react";
import { usePageWork } from "./page-activity";
import type { StorageLike } from "./api/outbox";

/** Hidden effects cannot persist a consumed draft; settle only the draft this command started with. */
export function clearAcceptedDraft(
  storage: StorageLike,
  key: string,
  draft: string,
) {
  if (storage.getItem(key) === draft) storage.removeItem(key);
}

/** Already admitted user work settles while its page is hidden, but never into a replaced account. */
export async function settleChatWork<T>(
  signal: AbortSignal,
  request: () => Promise<T>,
  completed: (value: T) => void,
  failed: (error: unknown) => void,
  settled: () => void = () => {},
) {
  try {
    signal.throwIfAborted();
    const value = await request();
    if (!signal.aborted) completed(value);
  } catch (error) {
    if (!signal.aborted) failed(error);
  } finally {
    settled();
  }
}

/** Visibility admits a command; account lifetime owns its completion and busy state. */
export function useChatCommandWork(signal: AbortSignal) {
  const pageWork = usePageWork();
  const flight = useMemo(() => ({ running: false }), [signal]);
  const [state, setState] = useState({ signal, busy: false });
  const canStart = useCallback(
    () => !flight.running && !signal.aborted && pageWork()(),
    [flight, signal, pageWork],
  );
  const start = useCallback(
    <T>(
      request: () => Promise<T>,
      completed: (value: T) => void,
      failed: (error: unknown) => void,
    ) => {
      if (!canStart()) return false;
      flight.running = true;
      setState({ signal, busy: true });
      void settleChatWork(signal, request, completed, failed, () => {
        flight.running = false;
        setState((current) =>
          current.signal === signal ? { signal, busy: false } : current,
        );
      });
      return true;
    },
    [canStart, flight, signal],
  );
  return { busy: state.signal === signal && state.busy, canStart, start };
}
