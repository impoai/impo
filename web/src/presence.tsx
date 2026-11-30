import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { useSession } from "./session";
import { desktopActive, onAttentionChange, pageShown } from "./attention";
import {
  LatestSender,
  PresenceTracker,
  ViewingSessions,
  presenceBody,
  type Presence,
} from "./presence-logic";
import { streamDevice, useSyncConnected } from "./sync";

const ViewingContext = createContext<ViewingSessions | null>(null);

const inputEvents = [
  "pointerdown",
  "pointermove",
  "keydown",
  "wheel",
  "touchstart",
] as const;

export function PresenceProvider({ children }: { children: ReactNode }) {
  const { api } = useSession();
  const client = useRef(api);
  client.current = api;
  const connected = useSyncConnected() === true;
  const live = useRef(false);
  const [{ tracker, viewing }] = useState(() => {
    const sender = new LatestSender<Presence>(async (presence) => {
      await client.current.mutate(
        `/presence/${encodeURIComponent(streamDevice())}`,
        presenceBody(presence),
        "PUT",
      );
    });
    const tracker = new PresenceTracker({
      report: (presence) => {
        if (live.current) sender.push(presence);
      },
    });
    return { tracker, viewing: new ViewingSessions() };
  });
  useEffect(() => {
    const attention = () => {
      tracker.setVisible(pageShown());
      const system = desktopActive();
      if (system !== undefined) tracker.setSystemActive(system);
    };
    attention();
    const off = onAttentionChange(attention);
    const input = () => tracker.input();
    const options = { capture: true, passive: true } as const;
    for (const name of inputEvents)
      window.addEventListener(name, input, options);
    viewing.attach(tracker);
    tracker.start();
    return () => {
      off();
      for (const name of inputEvents)
        window.removeEventListener(name, input, options);
      viewing.detach();
      tracker.stop();
    };
  }, [tracker, viewing]);
  useEffect(() => {
    live.current = connected;
    if (connected) tracker.announce();
    else tracker.forget();
  }, [connected, tracker]);
  return (
    <ViewingContext.Provider value={viewing}>{children}</ViewingContext.Provider>
  );
}

export function useViewing(sessionId: string | undefined, active = true) {
  const viewing = useContext(ViewingContext);
  useEffect(() => {
    if (!viewing || !sessionId || !active) return;
    return viewing.show(sessionId);
  }, [viewing, sessionId, active]);
}

export function useViewedSession(): () => string | null {
  const viewing = useContext(ViewingContext);
  return useCallback(() => viewing?.current() ?? null, [viewing]);
}
