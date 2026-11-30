import {
  createContext,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useSession } from "./session";
import { SyncStream } from "./api/sync";
import type { ImpoClient } from "./api/client";
import { openConversationControllers } from "./api/conversation";
import {
  invalidateChangedQueries,
  queryKeysFor,
  refetchResources,
  type PersonEvent,
  type Refetch,
} from "./api/sync-logic";
import { deviceId, deviceStorage } from "./device-id";
import { sweepNoticesOnNextRead } from "./session-notices";

type Listener = () => void;
/** Who outside react-query wants to hear of a resource (the personal browser, its preview cards). */
class SyncListeners {
  private listeners = new Map<string, Set<Listener>>();
  private people = new Set<(event: PersonEvent) => void>();
  on(resource: string, listener: Listener) {
    let set = this.listeners.get(resource);
    if (!set) this.listeners.set(resource, (set = new Set()));
    set.add(listener);
    return () => void set.delete(listener);
  }
  emit(resources: string[]) {
    for (const resource of resources)
      for (const listener of this.listeners.get(resource) ?? []) listener();
  }
  onPerson(listener: (event: PersonEvent) => void) {
    this.people.add(listener);
    return () => void this.people.delete(listener);
  }
  emitPerson(event: PersonEvent) {
    for (const listener of [...this.people]) listener(event);
  }
}
const SyncContext = createContext<SyncListeners | null>(null);
const SyncConnected = createContext<boolean | undefined>(undefined);

export const streamDevice = () =>
  deviceId(deviceStorage(!!window.impoDesktop));

/**
 * The account's one change stream while the page is loaded (contracts/sync.md). Each batch of
 * notices invalidates the cached reads it names: shown ones refetch at once, the others are
 * stale and load when next shown. Open conversations refresh through their controllers.
 */
export function AccountSync({ children }: { children: ReactNode }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const [listeners] = useState(() => new SyncListeners());
  const [connection, setConnection] = useState<{ client: ImpoClient; connected: boolean }>();
  useEffect(() => {
    let active = true;
    const apply = (refetch: Refetch) => {
      const { resources, allConversations, conversations } =
        refetchResources(refetch);
      for (const resource of resources)
        for (const queryKey of queryKeysFor(resource))
          void invalidateChangedQueries(cache, queryKey, api.controller.signal);
      for (const controller of openConversationControllers(api))
        if (
          allConversations ||
          conversations.has(controller.historyPath.toLowerCase())
        )
          controller.changed();
      listeners.emit(resources);
    };
    const stream = new SyncStream(api, apply, {
      device: streamDevice(),
      client: window.impoDesktop ? "desktop" : "web",
      onPersonEvent: (event) => {
        if (active) listeners.emitPerson(event);
      },
      onConnected: (connected) => {
        if (!active) return;
        if (connected) {
          sweepNoticesOnNextRead();
          apply(["readState"]);
        }
        setConnection({ client: api, connected });
      },
    });
    stream.start();
    return () => { active = false; stream.close(); };
  }, [api, cache, listeners]);
  return (
    <SyncContext.Provider value={listeners}>
      <SyncConnected.Provider value={connection?.client === api ? connection.connected : undefined}>{children}</SyncConnected.Provider>
    </SyncContext.Provider>
  );
}

export function useSyncConnected() { return useContext(SyncConnected); }

/** Calls `listener` after each change notice that names `resource` (or names everything). */
export function useSyncNotice(resource: string, listener: () => void) {
  const listeners = useContext(SyncContext);
  const current = useRef(listener);
  current.current = listener;
  useEffect(
    () => listeners?.on(resource, () => current.current()),
    [listeners, resource],
  );
}

export function usePersonEvent(listener: (event: PersonEvent) => void) {
  const listeners = useContext(SyncContext);
  const current = useRef(listener);
  current.current = listener;
  useEffect(
    () => listeners?.onPerson((event) => current.current(event)),
    [listeners],
  );
}
