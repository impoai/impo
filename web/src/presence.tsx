import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from "react";
import type { ImpoClient } from "./api/client";
import { desktopActive, onAttentionChange, pageShown } from "./attention";
import {
  LatestSender,
  PresenceTracker,
  ViewingSessions,
  presenceBody,
  type Presence,
} from "./presence-logic";
import { streamDevice, useSyncConnected } from "./sync";

const PresenceContext = createContext<{
  viewing: ViewingSessions;
  connect: () => () => void;
} | null>(null);

const inputEvents = [
  "pointerdown",
  "pointermove",
  "keydown",
  "wheel",
  "touchstart",
] as const;

export function PresenceProvider({ api, children }: { api: ImpoClient; children: ReactNode }) {
  const client = useRef(api);
  client.current = api;
  const live = useRef<symbol>(undefined);
  const [{ tracker, value }] = useState(() => {
    const sender = new LatestSender<{ connection: symbol; presence: Presence }>(async ({ connection, presence }) => {
      if (live.current !== connection) return;
      await client.current.mutate(
        `/presence/${encodeURIComponent(streamDevice())}`,
        presenceBody(presence),
        "PUT",
      );
    });
    const tracker = new PresenceTracker({
      report: (presence) => {
        if (live.current) sender.push({ connection: live.current, presence });
      },
    });
    const viewing = new ViewingSessions();
    const connect = () => {
      tracker.setViewing(viewing.target());
      const connection = Symbol();
      live.current = connection;
      tracker.announce();
      return () => {
        if (live.current === connection) live.current = undefined;
      };
    };
    return { tracker, value: { viewing, connect } };
  });
  const { viewing } = value;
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
  return (
    <PresenceContext.Provider value={value}>{children}</PresenceContext.Provider>
  );
}

export function PresenceConnection() {
  const presence = useContext(PresenceContext);
  const connected = useSyncConnected() === true;
  useEffect(() => connected ? presence?.connect() : undefined, [connected, presence]);
  return null;
}

export function useViewing(sessionId: string | undefined, active: boolean, loading: boolean) {
  const viewing = useContext(PresenceContext)?.viewing;
  const hasView = active && (!!sessionId || loading);
  useEffect(() => {
    if (hasView) return viewing?.show(sessionId);
  }, [viewing, sessionId, hasView]);
}

export function useViewedSession(): () => string | null {
  const viewing = useContext(PresenceContext)?.viewing;
  return useCallback(() => viewing?.current() ?? null, [viewing]);
}
