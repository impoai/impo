import { messageSyncHeaders } from "./api/message-sync-types";
import { useMessageSync, useMessageSyncState } from "./message-sync-view";
import { syncedUnread } from "./message-sync-projections";
import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  useSyncExternalStore,
  type ReactNode,
} from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useSession } from "./session";
import { ApiError } from "./api/client";
import { onAttendedChange, onAttentionChange, pageAttended, pageShown } from "./attention";
import { CursorReporter, pendingReadsFor, type PendingReads } from "./read-cursor";
import { closeSessionNotices, sweepReadNotices } from "./session-notices";
import { usePersonEvent } from "./sync";
import type { OwnerContext } from "./family";
import { settleGroupMutes, useGroupMutes, withGroupMutes } from "./group-mute";
import {
  accountMarks,
  afterPosition,
  appBadgeOf,
  decodeSpaces,
  forwardReadState,
  forwardToday,
  OneAtATime,
  readSession,
  readStateFromAnswer,
  mainChatMarks,
  sessionReadAnswer,
  unreadAfterSessionRead,
  unreadAfterTodayRead,
  unreadFromRead,
  unreadWithContexts,
  withPendingInventory,
  withPendingReadState,
  withPendingSessions,
  type AccountUnread,
  type Marks,
  type ReadState,
  type ReadStateAnswer,
  type TodayPosition,
  type UnreadAnswer,
} from "./read-state-logic";

const key = ["read-state"] as const;

function deviceStorage(): Storage | undefined {
  try {
    return window.localStorage;
  } catch {
    return undefined;
  }
}
function usePendingReads(): PendingReads {
  const { api } = useSession();
  return useMemo(() => pendingReadsFor(api.account, deviceStorage()), [api.account]);
}

export function usePendingPosition(sessionId: string | undefined) {
  const store = usePendingReads();
  const pending = useSyncExternalStore(store.subscribe, store.snapshot);
  return sessionId ? pending[sessionId.toLowerCase()] : undefined;
}

type UnreadChange = (kept: AccountUnread | undefined) => AccountUnread | undefined;
interface UnreadStore {
  unread: AccountUnread | undefined;
  change: (change: UnreadChange) => void;
}
const AccountUnreadContext = createContext<UnreadStore>({
  unread: undefined,
  change: () => {},
});
export const AccountUnreadProvider = AccountUnreadContext.Provider;
/**
 * Every space's unread and the app badge for one signed-in account (contracts/read-state.md, Spaces and App
 * badge). The account holds it above the open space's caches, so it outlives a switch; a sign-out drops it.
 */
export function useAccountUnreadStore(): UnreadStore {
  const [unread, setUnread] = useState<AccountUnread>();
  const change = useCallback((next: UnreadChange) => setUnread(next), []);
  return useMemo(() => ({ unread, change }), [unread, change]);
}
/** The last answer's spaces and app badge; undefined until a read answers. */
export const useAccountUnread = () => useContext(AccountUnreadContext).unread;

export function useRememberGroupContexts() {
  const { change } = useContext(AccountUnreadContext);
  return useCallback(
    (contexts: OwnerContext[]) => change((kept) => unreadWithContexts(kept, contexts)),
    [change],
  );
}

type ReadClient = ReturnType<typeof useSession>["api"];
/** One `GET /read-state` at a time per space's client (contracts/read-state.md, Refresh). */
const reads = new WeakMap<ReadClient, OneAtATime<ReadStateAnswer>>();
const localReads = new WeakMap<ReadClient, OneAtATime<ReadStateAnswer>>();
function readOnce(api: ReadClient, local: boolean) {
  const flights = local ? localReads : reads;
  let flight = flights.get(api);
  if (!flight) {
    // No per-call signal: calls share the flight. Closing the space's client (a switch) aborts it.
    flight = new OneAtATime(async () => (await api.response("/read-state", {
      headers: local ? messageSyncHeaders : undefined,
    })).json());
    flights.set(api, flight);
  }
  return flight.request();
}

/**
 * How far the account has read Main Chat and Today (contracts/read-state.md). A failed read keeps the last state;
 * a read that lost the race with this device's own write keeps the known position. Each answer replaces the
 * account's spaces and app badge. It is read again whenever the page comes to the front, since the open space's
 * change stream does not hear the other spaces.
 */
function useReadStateQuery() {
  const { api } = useSession();
  const { complete } = useMessageSyncState();
  const cache = useQueryClient();
  const { change } = useContext(AccountUnreadContext);
  const pending = usePendingReads();
  return {
    queryKey: key,
    queryFn: async ({ signal }: { signal: AbortSignal }) => {
      const answer = await readOnce(api, complete);
      if (signal.aborted) throw signal.reason ?? new DOMException("Aborted", "AbortError");
      const state = readStateFromAnswer(answer);
      settleGroupMutes(decodeSpaces(answer.spaces));
      const known = cache.getQueryData<ReadState>(key);
      const next = withPendingReadState(forwardReadState(known, state), pending.snapshot());
      if (!signal.aborted) sweepReadNotices(next.sessions);
      // A read of the space just left (its client is closed) must not replace the open space's answer.
      if (!signal.aborted)
        change((kept) =>
          unreadFromRead(
            { ...answer, mainChat: state.mainChat },
            api.owner,
            next,
            kept,
          ),
        );
      return next;
    },
    placeholderData: (previous: ReadState | undefined) => previous,
    refetchOnWindowFocus: "always" as const,
  };
}
export function useReadState() {
  return useQuery(useReadStateQuery());
}

export function useMarks(): Marks | undefined {
  const { api } = useSession();
  const live = useReadState().data?.sessions;
  const stored = useAccountUnread();
  const mutes = useGroupMutes();
  const sync = useMessageSyncState();
  const store = usePendingReads();
  const reads = useSyncExternalStore(store.subscribe, store.positions);
  return useMemo(() => {
    const kept = stored && { ...stored, spaces: withGroupMutes(stored.spaces, mutes),
      sessions: withPendingSessions(stored.sessions, reads) };
    const held = live && withPendingSessions(live, reads);
    if (!sync.complete) return accountMarks(kept, api.owner, held);
    const { spaces, sessions } = syncedUnread(withPendingInventory(sync.spaces, reads), kept?.spaces ?? [], held ?? kept?.sessions ?? []);
    const open = api.owner ? spaces.find(({ ownerId }) => ownerId.toLowerCase() === api.owner?.toLowerCase())?.ownerId
      : sync.spaces.find((space) => space.kind === "personal")?.ownerId;
    return mainChatMarks(open, spaces, sessions);
  }, [sync.complete, sync.spaces, stored, mutes, api.owner, live, reads]);
}

export function useAppBadge(): number | undefined {
  return appBadgeOf(useAccountUnread(), useMarks());
}

/** Asks for a fresh read state, after a Feed load or a Main Chat history read. */
export function useRefreshReadState() {
  const cache = useQueryClient();
  const messageSync = useMessageSync();
  return useCallback(
    () => { messageSync?.wakeIfIdle(); void cache.invalidateQueries({ queryKey: key }); },
    [cache, messageSync],
  );
}

interface SessionReads {
  report(sessionId: string, seq: number, coversNewest: boolean): void;
}
const SessionReadsContext = createContext<SessionReads | null>(null);

export function SessionReadsProvider({ children }: { children: ReactNode }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const { change } = useContext(AccountUnreadContext);
  const messageSync = useMessageSync();
  const sync = useMessageSyncState();
  const space = sync.spaces.find((space) =>
    api.owner ? space.ownerId.toLowerCase() === api.owner.toLowerCase() : space.kind === "personal");
  const grant = space?.membershipId;
  const pending = usePendingReads();
  const reporter = useMemo(
    () =>
      new CursorReporter({
        pending,
        visible: pageAttended,
        send: async (write) => {
          const grantIsCurrent = () => {
            if (!api.owner || !messageSync?.getSnapshot().confirmed) return true;
            const active = messageSync.space(api.owner);
            return active?.membershipId === grant && !!active;
          };
          if (!grantIsCurrent()) return write.seq;
          cache.setQueriesData<ReadState>({ queryKey: key }, (current) =>
            current && readSession(current, write));
          try {
            const answer = await api.mutate<{
              lastReadSeq: number;
              appBadge?: unknown;
            }>(
              `/read-state/sessions/${encodeURIComponent(write.sessionId)}`,
              { seq: write.seq },
              "PUT",
            );
            if (!grantIsCurrent()) return answer.lastReadSeq;
            cache.setQueriesData<ReadState>(
              { queryKey: key },
              (current) =>
                current && sessionReadAnswer(current, write, answer.lastReadSeq),
            );
            change((kept) => unreadAfterSessionRead(kept, answer.appBadge));
            closeSessionNotices(write.sessionId);
            messageSync?.wake();
            return answer.lastReadSeq;
          } catch (error) {
            if (!grantIsCurrent()) return write.seq;
            if (error instanceof ApiError && error.status === 404)
              return write.seq;
            throw error;
          }
        },
      }),
    [api, cache, change, grant, messageSync, pending],
  );
  useEffect(() => {
    reporter.flush();
    const again = () => {
      if (pageShown()) reporter.flush();
    };
    const stop = onAttentionChange(again);
    window.addEventListener("online", again);
    return () => {
      stop();
      window.removeEventListener("online", again);
      reporter.close();
    };
  }, [reporter]);
  const state = useReadState().data;
  const held = state?.sessions;
  useEffect(() => {
    if (!held) return;
    change((kept) => (kept && kept.sessions !== held ? { ...kept, sessions: held } : kept));
  }, [change, held]);
  useEffect(() => {
    if (!state) return;
    if (state.mainChat.conversationId)
      reporter.learn(
        state.mainChat.conversationId,
        state.mainChat.lastReadSequence,
      );
    for (const row of state.sessions)
      reporter.learn(row.sessionId, row.lastReadSeq);
    reporter.flush();
  }, [reporter, state]);
  usePersonEvent((event) => {
    if (event.kind !== "readState" || event.lastReadSeq === undefined) return;
    const read = {
      sessionId: event.sessionId,
      seq: event.lastReadSeq,
      coversNewest: false,
    };
    reporter.learn(read.sessionId, read.seq);
    cache.setQueriesData<ReadState>(
      { queryKey: key },
      (current) => current && readSession(current, read),
    );
    closeSessionNotices(read.sessionId);
  });
  return (
    <SessionReadsContext.Provider value={reporter}>
      {children}
    </SessionReadsContext.Provider>
  );
}

export function useAppBadgeAnswer() {
  const { change } = useContext(AccountUnreadContext);
  return useCallback(
    (appBadge: unknown) =>
      change((kept) => unreadAfterSessionRead(kept, appBadge)),
    [change],
  );
}

export function useReadOnOpen(sessionId: string | undefined, newest: number | undefined, open: boolean) {
  const reads = useContext(SessionReadsContext);
  const reading = useSyncExternalStore(onAttendedChange, pageAttended);
  useEffect(() => {
    if (sessionId && open && reading && newest !== undefined)
      reads?.report(sessionId, newest, true);
  }, [reads, sessionId, newest, open, reading]);
}

/** Sends a Today post as read when it moves the position forward. */
export function useMarkTodayRead(position: TodayPosition | undefined) {
  const { api } = useSession();
  const cache = useQueryClient();
  const { change } = useContext(AccountUnreadContext);
  return useCallback(
    async (brief: { id: string; scheduledAt: string }) => {
      if (!position || !afterPosition(brief, position) || !pageShown()) return;
      let before: ReadState["today"] | undefined;
      const written = {
        lastReadAt: brief.scheduledAt,
        lastReadBriefId: brief.id,
        hasUnread: false,
      };
      cache.setQueriesData<ReadState>({ queryKey: key }, (current) => {
        if (!current) return current;
        before = current.today;
        return { ...current, today: forwardToday(current.today, written) };
      });
      try {
        const answer = await api.mutate<UnreadAnswer>(
          "/read-state/today",
          { briefId: brief.id },
          "PUT",
        );
        let taken = true;
        cache.setQueriesData<ReadState>({ queryKey: key }, (current) => {
          if (!current) return current;
          const today = forwardToday(current.today, answer.today);
          taken = today === answer.today;
          return { ...current, today };
        });
        // The answer is the state after the write: the open space's Today news (contracts/read-state.md).
        change((kept) => unreadAfterTodayRead(kept, api.owner, answer, taken));
      } catch {
        // The write did not land: undo this device's guess so the next read state shows the server's position.
        cache.setQueriesData<ReadState>({ queryKey: key }, (current) =>
          current && before && current.today.lastReadBriefId === brief.id
            ? { ...current, today: before }
            : current,
        );
      } finally {
        void cache.invalidateQueries({ queryKey: key });
      }
    },
    [api, cache, change, position],
  );
}
