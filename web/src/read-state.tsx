import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  type ReactNode,
} from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useSession } from "./session";
import { ApiError } from "./api/client";
import { pageShown } from "./attention";
import { CursorReporter } from "./read-cursor";
import { closeSessionNotices, sweepReadNotices } from "./session-notices";
import { usePersonEvent } from "./sync";
import {
  accountMarks,
  afterPosition,
  appBadgeOf,
  countLabel,
  countMark,
  forwardReadState,
  forwardToday,
  keptMarks,
  OneAtATime,
  readSession,
  readStateFromAnswer,
  markOfCode,
  sessionReadAnswer,
  taskMarkCode,
  undoSessionRead,
  unreadAfterSessionRead,
  unreadAfterTodayRead,
  unreadFromRead,
  type AccountUnread,
  type Marks,
  type ReadState,
  type ReadStateAnswer,
  type SpaceMark,
  type TodayPosition,
  type UnreadAnswer,
} from "./read-state-logic";

const key = ["read-state"] as const;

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

type ReadClient = ReturnType<typeof useSession>["api"];
/** One `GET /read-state` at a time per space's client (contracts/read-state.md, Refresh). */
const reads = new WeakMap<ReadClient, OneAtATime<ReadStateAnswer>>();
function readOnce(api: ReadClient) {
  let flight = reads.get(api);
  if (!flight) {
    // No per-call signal: calls share the flight. Closing the space's client (a switch) aborts it.
    flight = new OneAtATime(() => api.get<ReadStateAnswer>("/read-state"));
    reads.set(api, flight);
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
  const cache = useQueryClient();
  const { change } = useContext(AccountUnreadContext);
  return {
    queryKey: key,
    queryFn: async ({ signal }: { signal: AbortSignal }) => {
      const answer = await readOnce(api);
      if (signal.aborted) throw signal.reason ?? new DOMException("Aborted", "AbortError");
      const state = readStateFromAnswer(answer);
      const known = cache.getQueryData<ReadState>(key);
      const next = forwardReadState(known, state);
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

/**
 * The open space's Main Chat count and Today dot. Until this space's own read answers (just after a switch), they
 * come from what the account kept, so a switch never blanks them (contracts/read-state.md, Spaces, Switching).
 */
export function useOpenSpaceMarks(): { mainChat: SpaceMark; todayNew: boolean } {
  const { api } = useSession();
  const state = useReadState().data;
  const kept = useAccountUnread();
  const counts = useMarks();
  const todayNew = state ? state.today.hasUnread : keptMarks(kept, api.owner).todayNew;
  return { mainChat: countMark(counts?.mainChat ?? 0), todayNew };
}

export function useMarks(): Marks | undefined {
  const { api } = useSession();
  const live = useReadState().data?.sessions;
  const kept = useAccountUnread();
  return useMemo(() => accountMarks(kept, api.owner, live), [kept, api.owner, live]);
}

export function useAppBadge(): number | undefined {
  return appBadgeOf(useAccountUnread(), useMarks());
}

/** Asks for a fresh read state, after a Feed load or a Main Chat history read. */
export function useRefreshReadState() {
  const cache = useQueryClient();
  return useCallback(
    () => void cache.invalidateQueries({ queryKey: key }),
    [cache],
  );
}

interface SessionReads {
  report(sessionId: string, seq: number, coversNewest: boolean): void;
  leave(sessionId: string): void;
}
const SessionReadsContext = createContext<SessionReads | null>(null);

export function SessionReadsProvider({ children }: { children: ReactNode }) {
  const { api } = useSession();
  const cache = useQueryClient();
  const { change } = useContext(AccountUnreadContext);
  const reporter = useMemo(
    () =>
      new CursorReporter({
        visible: pageShown,
        send: async (write) => {
          let before: ReadState | undefined;
          cache.setQueriesData<ReadState>({ queryKey: key }, (current) => {
            if (!current) return current;
            before = current;
            return readSession(current, write);
          });
          const undo = () =>
            cache.setQueriesData<ReadState>({ queryKey: key }, (current) =>
              current && before ? undoSessionRead(current, write, before) : current,
            );
          try {
            const answer = await api.mutate<{
              lastReadSeq: number;
              appBadge?: unknown;
            }>(
              `/read-state/sessions/${encodeURIComponent(write.sessionId)}`,
              { seq: write.seq },
              "PUT",
            );
            cache.setQueriesData<ReadState>(
              { queryKey: key },
              (current) =>
                current && sessionReadAnswer(current, write, answer.lastReadSeq),
            );
            change((kept) => unreadAfterSessionRead(kept, answer.appBadge));
            closeSessionNotices(write.sessionId);
            return answer.lastReadSeq;
          } catch (error) {
            undo();
            if (error instanceof ApiError && error.status === 404)
              return write.seq;
            void cache.invalidateQueries({ queryKey: key });
            throw error;
          }
        },
      }),
    [api, cache, change],
  );
  useEffect(() => () => reporter.close(), [reporter]);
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

export function useMarkSessionRead(sessionId: string | undefined) {
  const reads = useContext(SessionReadsContext);
  useEffect(
    () => () => {
      if (sessionId) reads?.leave(sessionId);
    },
    [reads, sessionId],
  );
  return useCallback(
    (seq: number, coversNewest: boolean) => {
      if (sessionId) reads?.report(sessionId, seq, coversNewest);
    },
    [reads, sessionId],
  );
}

export function TaskUnreadMark({
  taskId,
  onScreen = false,
}: {
  taskId: string | null | undefined;
  onScreen?: boolean;
}) {
  const code = useQuery({
    ...useReadStateQuery(),
    select: (state: ReadState) => taskMarkCode(state.sessions, taskId),
  }).data;
  // Just after a switch this space's read has not answered: the account's last list holds the same sessions.
  const kept = useAccountUnread()?.sessions;
  const known = code ?? (kept ? taskMarkCode(kept, taskId) : undefined);
  const mark = onScreen ? undefined : markOfCode(known);
  if (mark?.kind !== "count") return null;
  return (
    <>
      <span className="session-count" data-testid={`session-mark-${taskId}`} aria-hidden="true">
        {mark.text}
      </span>
      <span className="visually-hidden">{countLabel(mark)}</span>
    </>
  );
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
