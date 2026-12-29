import { createContext, useContext, useEffect, useMemo, useSyncExternalStore, type ReactNode } from "react";
import type { ImpoClient } from "./api/client";
import { driveKey } from "./api/drive";
import { DriveWritingStore } from "./api/drive-writing-store";
import { useMessageSync } from "./message-sync-view";
import type { OwnerQueries } from "./owner-queries";
import { useSession } from "./session";
import { useSyncConnected } from "./sync";
import { readSpaces } from "./spaces";
import { outgoingStorage } from "./api/outbox";

const Writing = createContext<DriveWritingStore | undefined>(undefined);
const empty = { entries: [], working: new Set<string>() };
const emptySnapshot = () => empty;
const noSubscription = () => () => {};
export const useDriveWritingStore = () => useContext(Writing);

export function DriveWritingProvider({ api, queries, children }: { api: ImpoClient; queries: OwnerQueries; children: ReactNode }) {
  const sync = useMessageSync();
  const store = useMemo(() => new DriveWritingStore(api, (owner) => {
    void queries.forOwner(owner).invalidateQueries({ queryKey: driveKey });
    if (owner) sync?.wake();
  }, Object.keys(readSpaces(api.account, outgoingStorage()).recoveryGroups ?? {})), [api, queries, sync]);
  useEffect(() => {
    const stop = store.start();
    const foreground = () => { if (document.visibilityState === "visible") store.resume(); };
    window.addEventListener("online", store.resume);
    window.addEventListener("focus", store.resume);
    document.addEventListener("visibilitychange", foreground);
    return () => {
      stop();
      window.removeEventListener("online", store.resume);
      window.removeEventListener("focus", store.resume);
      document.removeEventListener("visibilitychange", foreground);
    };
  }, [store]);
  return <Writing.Provider value={store}>{children}</Writing.Provider>;
}

export function DriveWritingReconnect() {
  const store = useDriveWritingStore();
  const connected = useSyncConnected();
  useEffect(() => { if (connected) store?.resume(); }, [connected, store]);
  return null;
}

export function useDriveWriting() {
  const { api } = useSession();
  const { store, entries } = useAccountDriveWriting();
  return { store, entries: entries.filter((entry) => entry.account === api.account && entry.owner === (api.owner?.toLowerCase() ?? "")) };
}

export function useAccountDriveWriting() {
  const store = useContext(Writing);
  const { entries } = useSyncExternalStore(store?.subscribe ?? noSubscription, store?.getSnapshot ?? emptySnapshot, emptySnapshot);
  return { store, entries };
}
