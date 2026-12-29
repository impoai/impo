import { QueryClient } from "@tanstack/react-query";
import { ApiError } from "./api/client";
import { invalidateChangedQueries } from "./api/sync-logic";
import { connectorShelfPath } from "./connectors";
import { forgetSavedLists, keepSavedLists, restoreSavedLists, savedListKey } from "./saved-lists";

function ownerQueries() {
  const cache = new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 300_000,
        retry: (count, error) =>
          count < 2 && (!(error instanceof ApiError) || error.retryable),
        refetchOnWindowFocus: false,
        refetchOnReconnect: false,
      },
      mutations: { retry: false },
    },
  });
  for (const key of ["/profile", "/tasks", "/scheduled-tasks", "/browser", connectorShelfPath, "/device-recoveries", "feed", "family",
    "memories", "/memories/summary", "/subscription/stripe"]) {
    cache.setQueryDefaults([key], { gcTime: Infinity });
  }
  cache.setQueryDefaults(["/gadgets"], { gcTime: Infinity, retry: false, refetchOnWindowFocus: true });
  return cache;
}

export function refreshesOnSpaceSwitch(key: readonly unknown[]) {
  return key[0] !== "/profile" && key[0] !== "/device-recoveries" && key[0] !== connectorShelfPath && key[0] !== "today-client";
}

export class OwnerQueries {
  readonly account = ownerQueries();
  private readonly caches = new Map<string | undefined, QueryClient>();
  private readonly saving = new Map<string | undefined, () => void>();

  constructor(private readonly signedIn?: string) {}

  forOwner(owner?: string) {
    const key = owner?.toLowerCase();
    let cache = this.caches.get(key);
    if (!cache) {
      cache = ownerQueries();
      this.caches.set(key, cache);
      if (this.signedIn) {
        const saved = savedListKey(this.signedIn, key);
        restoreSavedLists(cache, saved);
        this.saving.set(key, keepSavedLists(cache, saved));
      }
    }
    return cache;
  }

  async refreshModelPreferences(signal: AbortSignal) {
    await Promise.all([this.account, ...this.caches.values()].flatMap((cache) => [
      invalidateChangedQueries(cache, ["/profile"], signal),
      invalidateChangedQueries(cache, ["personal-profile"], signal),
    ]));
  }

  suspend(cache: QueryClient) {
    void cache.cancelQueries();
    void cache.invalidateQueries({ predicate: ({ queryKey }) => refreshesOnSpaceSwitch(queryKey), refetchType: "none" });
  }

  drop(owner: string) {
    const key = owner.toLowerCase();
    this.saving.get(key)?.();
    this.saving.delete(key);
    if (this.signedIn) forgetSavedLists(savedListKey(this.signedIn, key));
    this.caches.get(key)?.clear();
    this.caches.delete(key);
  }

  purgeChatFile(owner: string | undefined, fileId: string) {
    const cache = this.caches.get(owner?.toLowerCase());
    if (!cache) return;
    const filters = {
      predicate: ({ queryKey }: { queryKey: readonly unknown[] }) => queryKey[0] === "delivered-image" && queryKey[2] === fileId,
    };
    void cache.cancelQueries(filters);
    cache.removeQueries(filters);
  }

  retainGroups(owners: string[]) {
    const listed = new Set(owners.map((owner) => owner.toLowerCase()));
    for (const owner of this.caches.keys()) {
      if (owner && !listed.has(owner)) this.drop(owner);
    }
  }

  async discardDownloads() {
    await Promise.all([...this.caches.values()].map(async (cache) => {
      const filter = { queryKey: ["delivered-image"] };
      await cache.cancelQueries(filter);
      cache.removeQueries(filter);
    }));
  }

  clear() {
    for (const stop of this.saving.values()) stop();
    this.saving.clear();
    this.account.clear();
    for (const cache of this.caches.values()) cache.clear();
    this.caches.clear();
  }
}

export function profileGateState(hasProfile: boolean, keptReady: boolean, error: unknown) {
  if (error instanceof ApiError && (error.status === 401 || error.code === "account_deleted")) return "refused";
  if (hasProfile) return "profile";
  if (keptReady) return "kept";
  return "opening";
}
