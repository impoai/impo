import { t } from "./i18n/runtime";
import { discardUnlistedDownloads } from "./api/download-cache";
import { createContext, useCallback, useContext, useEffect, useLayoutEffect, useMemo, useState, useSyncExternalStore, type ReactNode } from "react";
import { discardUnlistedFamilyChats, IndexedDBConversationCache } from "./api/conversation-cache";
import { ownerScope, type ImpoClient } from "./api/client";
import { MessageSync, type MessageSyncSnapshot } from "./api/message-sync";
import { sameGrant, type StoredSpace, type SyncMessage } from "./api/message-sync-types";
import { onAttentionChange, pageShown } from "./attention";
import { SessionContext } from "./session";
import { parseWorkerMessage } from "./push-logic";
import { catchUpNoticeTiming } from "./sync-status";

const Sync = createContext<MessageSync | undefined>(undefined);
const empty: MessageSyncSnapshot = { phase: "opening", spaces: [], complete: false, confirmed: false, revision: 0 };
const emptySnapshot = () => empty;
const noSubscription = () => () => {};

export function MessageSyncProvider({ api, enabled, purgeFile, children }: {
  api: ImpoClient;
  enabled: boolean;
  purgeFile?: (owner: string | undefined, fileId: string) => void | Promise<void>;
  children: ReactNode;
}) {
  const engine = useMemo(() => {
    if (!enabled || api.controller.signal.aborted) return;
    return new MessageSync(api, async (space, signal) => {
      const scope = ownerScope(api.account, space.kind === "family" ? space.ownerId.toLowerCase() : undefined);
      const cache = new IndexedDBConversationCache(`${encodeURIComponent(scope)}|/conversation`);
      const conversation = await cache.conversationId();
      if (conversation !== space.conversationId) return;
      return {
        rows: async () => {
          const rows: SyncMessage[] = [];
          let before = Number.MAX_SAFE_INTEGER;
          while (true) {
            signal.throwIfAborted();
            const page = await cache.before(before, 250);
            if (!page.length) return rows;
            if (page[0].sequence >= before) throw new Error(t("conversation.conversationPaginationDidNotAdvance"));
            rows.push(...page);
            before = page[0].sequence;
          }
        },
        remove: async () => {
          if (await cache.conversationId() === conversation) await cache.reset();
        },
      };
    }, purgeFile, async (current, previous) => {
      const families = current.filter((space) => space.kind === "family");
      const allowed = new Set(families.map((space) => space.ownerId.toLowerCase()));
      const replaced = new Set(families.filter((space) => {
        const older = previous.find((candidate) => candidate.ownerId === space.ownerId);
        return older && !sameGrant(older, space);
      }).map((space) => space.ownerId.toLowerCase()));
      const lostGrants = new Set(families.filter((space) => {
        const older = previous.find((candidate) => candidate.ownerId === space.ownerId);
        return older && older.membershipId !== space.membershipId;
      }).map((space) => space.ownerId.toLowerCase()));
      await Promise.all([discardUnlistedFamilyChats(api.account, allowed, replaced),
        discardUnlistedDownloads(api.account, allowed, lostGrants)]);
    });
  }, [api, enabled, purgeFile]);
  useEffect(() => {
    if (!engine) return;
    const sync = engine;
    const stop = () => sync.close();
    const wake = () => sync.wake();
    const offline = () => sync.offline();
    const visible = () => { if (pageShown()) wake(); };
    const stopAttention = onAttentionChange(visible);
    const push = (event: MessageEvent) => { if (parseWorkerMessage(event.data)) wake(); };
    api.controller.signal.addEventListener("abort", stop, { once: true });
    window.addEventListener("online", wake);
    window.addEventListener("offline", offline);
    window.addEventListener("focus", wake);
    navigator.serviceWorker?.addEventListener("message", push);
    void sync.start();
    return () => {
      stop();
      api.controller.signal.removeEventListener("abort", stop);
      window.removeEventListener("online", wake);
      window.removeEventListener("offline", offline);
      window.removeEventListener("focus", wake);
      stopAttention();
      navigator.serviceWorker?.removeEventListener("message", push);
    };
  }, [api, engine]);
  return <Sync.Provider value={engine}>{children}</Sync.Provider>;
}

export function useMessageSync() { return useContext(Sync); }

export function useMessageSyncState() {
  const engine = useMessageSync();
  return useSyncExternalStore(engine?.subscribe ?? noSubscription, engine?.getSnapshot ?? emptySnapshot, engine?.getSnapshot ?? emptySnapshot);
}

export function useCatchUpNotice(enabled: boolean) {
  const engine = useMessageSync();
  const startedAt = useSyncExternalStore(engine?.subscribe ?? noSubscription, () => engine?.getSnapshot().catchUpStartedAt, () => undefined);
  const [shownAt, setShownAt] = useState<number>();
  useLayoutEffect(() => {
    if (!enabled) {
      setShownAt(undefined);
      return;
    }
    const now = performance.now();
    const { visible, delay } = catchUpNoticeTiming(now, startedAt, shownAt);
    if (delay !== undefined) {
      const timer = window.setTimeout(() => setShownAt(visible ? undefined : performance.now()), Math.ceil(delay));
      return () => window.clearTimeout(timer);
    }
    if (visible !== (shownAt !== undefined)) setShownAt(visible ? now : undefined);
  }, [enabled, shownAt, startedAt]);
  return enabled && shownAt !== undefined;
}

export function useStoreProjections<T>(
  project: (message: SyncMessage, space: StoredSpace) => T | undefined,
  acceptedId: (space: StoredSpace) => string | undefined,
) {
  const engine = useMessageSync();
  const { complete, revision, spaces } = useMessageSyncState();
  type Preview = { last: T | undefined; accepted: string | undefined };
  const [answer, setAnswer] = useState<{ engine: MessageSync; rows: Map<string, Preview | undefined> }>();
  const keyOf = (space: StoredSpace) => JSON.stringify([space.ownerId, space.membershipId, space.conversationId]);
  useEffect(() => {
    if (!engine) return;
    let live = true;
    void Promise.all(spaces.map(async (space) => [
      keyOf(space), await engine.preview(space, (row) => project(row, space), acceptedId(space)),
    ] as const)).then((rows) => { if (live) setAnswer({ engine, rows: new Map(rows) }); }).catch(() => {});
    return () => { live = false; };
  }, [acceptedId, engine, project, revision, spaces]);
  return {
    complete,
    spaces,
    rows: answer?.engine === engine && answer?.rows
      ? new Map(spaces.map((space) => [space.ownerId, answer.rows.get(keyOf(space))]))
      : undefined,
  };
}

export const ChatFileMessage = createContext<string | undefined>(undefined);

export function useMessageFileAccess(messageId?: string) {
  const inherited = useContext(ChatFileMessage);
  const id = messageId ?? inherited;
  const engine = useMessageSync();
  const api = useContext(SessionContext)?.api;
  return useCallback((fileId: string) => id && api ? engine?.fileAccess(api.owner, id, fileId) : undefined,
    [api, engine, id]);
}
