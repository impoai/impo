import { useInterfaceLanguage } from "./i18n/react";
import {
  createContext,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { useQueryClient, type QueryClient } from "@tanstack/react-query";
import { useAccountRequests, useSession } from "./session";
import { SyncStream } from "./api/sync";
import { useMessageSync, useMessageSyncState } from "./message-sync-view";
import type { ImpoClient } from "./api/client";
import { openConversationControllers } from "./api/conversation";
import {
  invalidateChangedQueries,
  membershipQueryKeys,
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
const keptVersions = new WeakMap<QueryClient, number>();

export const streamDevice = () =>
  deviceId(deviceStorage(!!window.impoDesktop));

/**
 * The account's one change stream while the page is loaded (contracts/sync.md). Each batch of
 * notices invalidates the cached reads it names: shown ones refetch at once, the others are
 * stale and load when next shown. Open conversations refresh through their controllers.
 */
export function AccountSync({ children }: { children: ReactNode }) {
  const { api } = useSession();
  const { language } = useInterfaceLanguage();
  const cache = useQueryClient();
  const account = useAccountRequests();
  const messageSync = useMessageSync();
  const { complete } = useMessageSyncState();
  useEffect(() => {
    if (!complete) return;
    void account.cache.invalidateQueries({ queryKey: ["family", "contexts"] });
    void cache.invalidateQueries({ queryKey: ["read-state"] });
  }, [account.cache, cache, complete]);
  const [listeners] = useState(() => new SyncListeners());
  const [connection, setConnection] = useState<{ client: ImpoClient; connected: boolean }>();
  useEffect(() => {
    let active = true;
    let connectedOnce = false;
    const pull = () => { if (active) messageSync?.wake(); };
    const apply = (refetch: Refetch, named: ReadonlySet<string>) => {
      const { resources, allConversations, conversations } =
        refetchResources(refetch);
      for (const resource of resources)
        for (const queryKey of queryKeysFor(resource))
          void invalidateChangedQueries(cache, queryKey, api.controller.signal);
      if (account.cache !== cache)
        for (const key of membershipQueryKeys(refetch, named, !!api.owner))
          void invalidateChangedQueries(account.cache, key, account.api.controller.signal);
      for (const controller of openConversationControllers(api))
        if (
          (allConversations || conversations.has(controller.historyPath.toLowerCase())) &&
          (controller.historyPath !== "/conversation" || !messageSync?.getSnapshot().complete)
        )
          controller.changed();
      if (refetch === "all" || resources.includes("family") || resources.includes("readState")) pull();
      listeners.emit(resources);
    };
    const stream = new SyncStream(api, apply, {
      lastVersion: keptVersions.get(cache),
      device: streamDevice(),
      client: window.impoDesktop ? "desktop" : "web",
      onMessageSync: !api.owner && messageSync ? pull : undefined,
      onPersonEvent: (event) => {
        if (active) {
          if (event.kind === "readState") pull();
          listeners.emitPerson(event);
        }
      },
      onConnected: (connected) => {
        if (!active) return;
        if (connected) {
          if (!api.owner) messageSync?.wakeIfIdle();
          sweepNoticesOnNextRead();
          if (connectedOnce) apply(["readState"], new Set());
          connectedOnce = true;
        }
        setConnection({ client: api, connected });
      },
    });
    const personal = api.owner && messageSync ? new SyncStream(account.api, (refetch, names) => {
      if (refetch === "all" || names.has("family")) pull();
    }, {
      onMessageSync: pull,
      onConnected: (connected) => { if (connected) messageSync?.wakeIfIdle(); },
    }) : undefined;
    stream.start();
    personal?.start();
    return () => {
      active = false;
      personal?.close();
      if (stream.appliedVersion !== undefined) keptVersions.set(cache, stream.appliedVersion);
      stream.close();
    };
  }, [api, cache, account.api, account.cache, language, listeners, messageSync]);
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
