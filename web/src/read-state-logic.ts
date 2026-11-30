/** Pure rules of contracts/read-state.md, shared by the hooks and the views. */
import { terminal, type Brief, type Message } from "./api/types";

export interface ReadState {
  mainChat: {
    conversationId: string | null;
    lastReadSequence: number;
    hasUnread: boolean;
  };
  /** Today's position and whether a post after it waits; Today is never counted (contracts/read-state.md, Today). */
  today: {
    lastReadAt: string | null;
    lastReadBriefId: string | null;
    hasUnread: boolean;
  };
  sessions: SessionUnread[];
  cursors: Record<string, number>;
}
export type SessionPlace = "mainChat" | "gadget" | "conversation";
export interface SessionUnread {
  sessionId: string;
  ownerId?: string;
  taskId: string | null;
  place?: SessionPlace;
  lastReadSeq: number;
  unread: boolean;
  /** Unread chat items in the session, 1…100 (contracts/read-state.md, Unread count). */
  unreadCount: number;
}
export interface ReadStateAnswer extends UnreadAnswer {
  mainChat?: ReadState["mainChat"];
  sessions?: unknown;
}
export type TodayPosition = Pick<
  ReadState["today"],
  "lastReadAt" | "lastReadBriefId"
>;

/** The badge text: nothing for 0, the number, or `99+`. */
export function badgeText(count: number) {
  return count <= 0 ? undefined : count > 99 ? "99+" : String(count);
}
/** The page title, with `(n) ` in front while the app badge is above 0 (contracts/read-state.md, App badge). */
export function titleWithUnread(title: string, count: number | undefined) {
  return count && count > 0
    ? `(${count > 99 ? "99+" : count}) ${title}`
    : title;
}

// --- Spaces and the app badge (contracts/read-state.md, Spaces and App badge) ---------------------------------

/** One space the person can open, from their own positions there: its unread chat count and whether Today has news. */
export interface SpaceUnread {
  ownerId: string;
  chatUnread: number;
  todayNew: boolean;
}
/**
 * What the account keeps of every space: the last `spaces` and `sessions` lists, each space's Main Chat as far as
 * this run has seen it, and the app badge. It lives above the open space's caches, so a switch shows the new
 * space's marks from it until that space's read answers (contracts/read-state.md, Spaces, Switching); a sign-out
 * drops it.
 */
export interface AccountUnread {
  spaces: SpaceUnread[];
  sessions: SessionUnread[];
  /** Each space's Main Chat conversation by `spaceKey`, learned from that space's reads. */
  mainChats: Record<string, string>;
  /** The app icon badge; undefined while no answer said it. */
  appBadge: number | undefined;
  sessionsRead?: boolean;
}
/** The fields of `GET /read-state` and `PUT /read-state/today` that the account keeps. */
export interface UnreadAnswer {
  today: ReadState["today"];
  spaces?: unknown;
  appBadge?: unknown;
}
/** The key a space's Main Chat is kept under: Personal, or a Family by its ownerId. */
export const spaceKey = (owner: string | undefined) =>
  owner ? owner.toLowerCase() : "personal";

const count = (value: unknown) =>
  typeof value === "number" && Number.isInteger(value) && value >= 0
    ? value
    : undefined;

/** The answer's `spaces`; a missing or unreadable list is empty, and an unreadable entry is left out. */
export function decodeSpaces(value: unknown): SpaceUnread[] {
  if (!Array.isArray(value)) return [];
  const seen = new Set<string>();
  return value.flatMap((entry) => {
    if (!entry || typeof entry !== "object") return [];
    const { ownerId, chatUnread, todayNew } = entry as Record<string, unknown>;
    if (typeof ownerId !== "string" || !ownerId) return [];
    if (seen.has(ownerId.toLowerCase())) return [];
    seen.add(ownerId.toLowerCase());
    return [{ ownerId, chatUnread: count(chatUnread) ?? 0, todayNew: todayNew === true }];
  });
}
/** The answer's `appBadge`: unread chat in every space. Today never counts in it (contracts/read-state.md, App badge). */
export const decodeAppBadge = (answer: { appBadge?: unknown }) =>
  count(answer.appBadge);

const sameSpace = (a: string, b: string) => a.toLowerCase() === b.toLowerCase();
/**
 * A space's entry in the list: a Family by its ownerId; Personal (`undefined`), which the server always lists
 * first, by its place.
 */
export function spaceIndex(spaces: SpaceUnread[], owner: string | undefined) {
  if (owner)
    return spaces.findIndex((space) => sameSpace(space.ownerId, owner));
  return spaces.length ? 0 : -1;
}
export const spaceOf = (spaces: SpaceUnread[], owner: string | undefined) =>
  spaces[spaceIndex(spaces, owner)];

/** The unread chat of the sessions listed under the space `ownerId`: the sum of their counts. */
export const chatUnreadOf = (sessions: SessionUnread[], ownerId: string) =>
  sessions.reduce(
    (sum, row) =>
      row.ownerId && sameSpace(row.ownerId, ownerId)
        ? sum + row.unreadCount
        : sum,
    0,
  );

/**
 * The open space's entry replaced by its known read state (after the forward rules or this device's own reads):
 * Today's news from its position, the chat count from its sessions. The app badge only ever comes from an answer.
 */
export function withOpenSpace(
  unread: AccountUnread,
  owner: string | undefined,
  live: Pick<ReadState, "today" | "sessions"> | undefined,
): AccountUnread {
  const index = spaceIndex(unread.spaces, owner);
  const open = unread.spaces[index];
  if (!open || !live) return unread;
  const todayNew = live.today.hasUnread;
  const chatUnread = chatUnreadOf(live.sessions, open.ownerId);
  if (todayNew === open.todayNew && chatUnread === open.chatUnread)
    return unread;
  const spaces = unread.spaces.slice();
  spaces[index] = { ...open, todayNew, chatUnread };
  return { ...unread, spaces };
}

/**
 * A `GET /read-state` answer replaces the kept lists and learns the open space's Main Chat. `merged` is the open
 * space's state after the forward rules (forwardReadState): a read that raced this device's own write keeps the
 * known state, so its entry does too.
 */
export function unreadFromRead(
  answer: UnreadAnswer & Pick<ReadState, "mainChat">,
  owner: string | undefined,
  merged: Pick<ReadState, "today" | "mainChat" | "sessions">,
  kept?: AccountUnread,
): AccountUnread {
  const mainChats = { ...kept?.mainChats };
  if (merged.mainChat.conversationId)
    mainChats[spaceKey(owner)] = merged.mainChat.conversationId;
  const unread: AccountUnread = {
    spaces: decodeSpaces(answer.spaces),
    sessions: merged.sessions,
    mainChats,
    appBadge: decodeAppBadge(answer),
    sessionsRead: true,
  };
  return withOpenSpace(unread, owner, merged);
}

/**
 * A Today read's answer: the open space's Today news and the app badge; the other spaces stay as they were. An
 * answer the forward rules did not take (a later write's answer came first) changes nothing.
 */
export function unreadAfterTodayRead(
  kept: AccountUnread | undefined,
  owner: string | undefined,
  answer: UnreadAnswer,
  taken = true,
): AccountUnread | undefined {
  if (!taken) return kept;
  const spaces = kept?.spaces ?? [];
  const index = spaceIndex(spaces, owner);
  const open = spaces[index];
  const todayNew = answer.today.hasUnread === true;
  const next =
    open && todayNew !== open.todayNew
      ? spaces.map((space, i) => (i === index ? { ...space, todayNew } : space))
      : spaces;
  return {
    ...(kept ?? noAccountUnread),
    spaces: next,
    appBadge: decodeAppBadge(answer) ?? kept?.appBadge,
  };
}

/**
 * The two marks (contracts/read-state.md, Unread marks): a count is always unread chat, a dot is always Today's
 * news. Both are red.
 */
export type SpaceMark =
  | { kind: "count"; count: number; text: string }
  | { kind: "dot" }
  | undefined;
export const countMark = (value: number): SpaceMark => {
  const text = badgeText(value);
  return text ? { kind: "count", count: value, text } : undefined;
};
/** What a row of the switch's menu ends with: its chat count, else a dot for Today's news, else nothing. */
export function spaceMark(space: SpaceUnread | undefined): SpaceMark {
  if (!space) return undefined;
  return countMark(space.chatUnread) ?? (space.todayNew ? { kind: "dot" } : undefined);
}
/** What a row's accessibility label adds for its mark. */
export const spaceMarkLabel = (mark: SpaceMark) =>
  mark?.kind === "count"
    ? `${mark.count} unread messages`
    : mark
      ? "New posts in Moments"
      : undefined;
/** What a session's or Main Chat's accessibility label adds for its count. */
export const countLabel = (mark: SpaceMark) =>
  mark?.kind === "count" ? `${mark.count} unread messages` : undefined;

/**
 * The open space's Main Chat and Today marks while its own read has not answered yet (a switch): from the kept
 * lists, never blank when they know something (contracts/read-state.md, Spaces, Switching).
 */
export function keptMarks(
  kept: AccountUnread | undefined,
  owner: string | undefined,
): { mainChat: SpaceMark; todayNew: boolean } {
  if (!kept) return { mainChat: undefined, todayNew: false };
  const conversation = kept.mainChats[spaceKey(owner)];
  const row = sessionOf(kept.sessions, conversation);
  return {
    mainChat: row ? countMark(row.unreadCount) : undefined,
    todayNew: spaceOf(kept.spaces, owner)?.todayNew ?? false,
  };
}

/**
 * One `GET /read-state` at a time (contracts/read-state.md, Refresh): a request while one is in flight joins the
 * single run queued after it, so any number of reasons during a flight cost one more read, not one each.
 */
export class OneAtATime<T> {
  private running?: Promise<T>;
  private queued?: Promise<T>;
  constructor(private readonly run: () => Promise<T>) {}
  request(): Promise<T> {
    if (!this.running) return this.start();
    const after = this.running.then(
      () => undefined,
      () => undefined,
    );
    return (this.queued ??= after.then(() => {
      this.queued = undefined;
      return this.start();
    }));
  }
  private start(): Promise<T> {
    const flight = this.run();
    this.running = flight;
    const done = () => {
      if (this.running === flight) this.running = undefined;
    };
    flight.then(done, done);
    return flight;
  }
}

const unreadMessage = (message: Message, lastReadSequence: number) =>
  (message.role === "assistant" ||
    (message.role === "user" && message.author?.self === false)) &&
  (message.status === "completed" || message.status === "failed") &&
  message.sequence > lastReadSequence;

export function sessionUnread(messages: Message[], lastReadSequence: number) {
  return messages.some((m) => unreadMessage(m, lastReadSequence));
}

/** The highest finished sequence among the messages that have been on screen. */
export function readThrough(messages: Message[], seen: Iterable<number>) {
  const finished = new Set(
    messages.filter((m) => terminal(m.status)).map((m) => m.sequence),
  );
  let highest = 0;
  for (const sequence of seen)
    if (finished.has(sequence)) highest = Math.max(highest, sequence);
  return highest;
}

export const MAX_OLDER_PAGES_TO_FIRST_UNREAD = 3;
export type UnreadAnchor =
  | { kind: "bottom" }
  | { kind: "older" }
  | { kind: "message"; id: string; index: number };
export function unreadAnchor(
  messages: Message[],
  lastReadSequence: number,
  hasOlder: boolean,
  olderPagesLoaded: number,
  maxOlderPages = MAX_OLDER_PAGES_TO_FIRST_UNREAD,
): UnreadAnchor {
  if (!sessionUnread(messages, lastReadSequence)) return { kind: "bottom" };
  const oldest = messages[0]?.sequence ?? 0;
  // A message between the read position and the oldest loaded one may be the first unread.
  if (hasOlder && oldest > lastReadSequence + 1)
    return olderPagesLoaded < maxOlderPages
      ? { kind: "older" }
      : { kind: "bottom" };
  const index = messages.findIndex((m) => unreadMessage(m, lastReadSequence));
  return { kind: "message", id: messages[index]!.id, index };
}

export type OpeningAnchor = UnreadAnchor | { kind: "wait" };
export function openingAnchor(
  messages: Message[],
  lastReadSequence: number,
  hasOlder: boolean,
  olderPagesLoaded: number,
  catchingUp: boolean,
): OpeningAnchor {
  const anchor = unreadAnchor(
    messages,
    lastReadSequence,
    hasOlder,
    olderPagesLoaded,
  );
  return anchor.kind === "bottom" && catchingUp ? { kind: "wait" } : anchor;
}

/** Feed order: `scheduledAt`, then `id`; true when the post comes after the position. */
export function afterPosition(
  brief: Pick<Brief, "id" | "scheduledAt">,
  position: TodayPosition,
) {
  if (!position.lastReadAt || !position.lastReadBriefId) return true;
  const at = Date.parse(brief.scheduledAt),
    read = Date.parse(position.lastReadAt);
  return at > read || (at === read && brief.id > position.lastReadBriefId);
}
const readable = (brief: Brief) =>
  brief.status === "completed" && !!brief.content?.cards.length;

const WEEK_MS = 7 * 24 * 60 * 60 * 1000;
/** A post after the position kept when the screen appeared; without one, a post of the last 7 days. */
export function briefIsNew(
  brief: Brief,
  position: TodayPosition,
  now = Date.now(),
) {
  if (!readable(brief)) return false;
  if (!position.lastReadAt || !position.lastReadBriefId)
    return Date.parse(brief.scheduledAt) > now - WEEK_MS;
  return afterPosition(brief, position);
}
/** The post to send as read: the newest completed one, when it moves the position forward. */
export function todayReadTarget(briefs: Brief[], position: TodayPosition) {
  const newest = briefs.find(readable);
  return newest && afterPosition(newest, position) ? newest : undefined;
}

/**
 * Today's position only moves forward on the client (contracts/read-state.md, Refresh):
 * a newer state whose position is before the known one was read before this device's
 * own write landed, so the known Today state stays.
 */
export function forwardToday(
  known: ReadState["today"] | undefined,
  next: ReadState["today"],
): ReadState["today"] {
  if (!known?.lastReadAt || !known.lastReadBriefId) return next;
  const knownPost = {
    id: known.lastReadBriefId,
    scheduledAt: known.lastReadAt,
  };
  return afterPosition(knownPost, next) ? known : next;
}
/**
 * Main Chat's position only moves forward on the client too: a newer state of the same
 * conversation with a lower sequence was read before this device's own write landed, so the
 * known position and its unread flag stay. A new main conversation always comes from the newer state.
 */
export function forwardMainChat(
  known: ReadState["mainChat"] | undefined,
  next: ReadState["mainChat"],
): ReadState["mainChat"] {
  if (!known || known.conversationId !== next.conversationId) return next;
  return known.lastReadSequence > next.lastReadSequence
    ? {
        ...next,
        lastReadSequence: known.lastReadSequence,
        hasUnread: known.hasUnread,
      }
    : next;
}
export function forwardSessions(
  known: Pick<ReadState, "sessions" | "cursors"> | undefined,
  next: SessionUnread[],
): Pick<ReadState, "sessions" | "cursors"> {
  const cursors = { ...known?.cursors };
  const sessions = next.flatMap((row) => {
    const key = sessionKey(row.sessionId);
    const mine = cursors[key];
    if (mine !== undefined && mine > row.lastReadSeq) {
      const kept = sessionOf(known?.sessions ?? [], row.sessionId);
      return kept ? [kept] : [];
    }
    cursors[key] = row.lastReadSeq;
    return [row];
  });
  return { sessions, cursors };
}
export function staleSessions(
  known: Pick<ReadState, "cursors"> | undefined,
  next: SessionUnread[],
) {
  return next.some(
    (row) => (known?.cursors[sessionKey(row.sessionId)] ?? -1) > row.lastReadSeq,
  );
}
export function forwardReadState(
  known: ReadState | undefined,
  next: ReadState,
): ReadState {
  const today = forwardToday(known?.today, next.today);
  const mainChat = forwardMainChat(known?.mainChat, next.mainChat);
  return { ...next, today, mainChat, ...forwardSessions(known, next.sessions) };
}

const noMainChat: ReadState["mainChat"] = {
  conversationId: null,
  lastReadSequence: 0,
  hasUnread: false,
};
export function readStateFromAnswer(answer: ReadStateAnswer): ReadState {
  return {
    mainChat: answer.mainChat ?? noMainChat,
    today: answer.today,
    sessions: decodeSessions(answer.sessions),
    cursors: {},
  };
}

const sessionKey = (sessionId: string) => sessionId.toLowerCase();
export const sameSession = (
  a: string | null | undefined,
  b: string | null | undefined,
) => !!a && !!b && sessionKey(a) === sessionKey(b);

export function decodeSessions(value: unknown): SessionUnread[] {
  if (!Array.isArray(value)) return [];
  const seen = new Set<string>();
  return value.flatMap((entry) => {
    if (!entry || typeof entry !== "object") return [];
    const { sessionId, ownerId, taskId, place, lastReadSeq, unread, unreadCount } =
      entry as Record<string, unknown>;
    const seq = count(lastReadSeq);
    if (typeof sessionId !== "string" || !sessionId || seq === undefined)
      return [];
    if (seen.has(sessionKey(sessionId))) return [];
    seen.add(sessionKey(sessionId));
    const items = count(unreadCount) ?? 0;
    return [
      {
        sessionId,
        ...(typeof ownerId === "string" && ownerId ? { ownerId } : {}),
        taskId: typeof taskId === "string" && taskId ? taskId : null,
        ...(isPlace(place) ? { place } : {}),
        lastReadSeq: seq,
        unread: unread === true || items > 0,
        unreadCount: items,
      },
    ];
  });
}

export const sessionOf = (
  sessions: SessionUnread[],
  sessionId: string | null | undefined,
) => sessions.find((row) => sameSession(row.sessionId, sessionId));

export const sessionOfTask = (
  sessions: SessionUnread[],
  taskId: string | null | undefined,
) => (taskId ? sessions.find((row) => sameSession(row.taskId, taskId)) : undefined);

export const NOTHING_UNREAD = Number.MAX_SAFE_INTEGER;

export function sessionCursor(
  state: ReadState | undefined,
  sessionId: string | null | undefined,
): number | null {
  if (!state || !sessionId) return null;
  const known = state.cursors[sessionKey(sessionId)];
  const row = sessionOf(state.sessions, sessionId);
  if (row) return Math.max(row.lastReadSeq, known ?? 0);
  if (sameSession(state.mainChat.conversationId, sessionId))
    return Math.max(state.mainChat.lastReadSequence, known ?? 0);
  return NOTHING_UNREAD;
}

export const NO_MARK = -1;
/** A task's row mark as a number a query can select: its session's unread count, or NO_MARK. */
export function taskMarkCode(
  sessions: SessionUnread[],
  taskId: string | null | undefined,
): number {
  const row = sessionOfTask(sessions, taskId);
  return row && row.unreadCount > 0 ? row.unreadCount : NO_MARK;
}
export function markOfCode(code: number | undefined): SpaceMark {
  if (code === undefined || code < 0) return undefined;
  return countMark(code);
}

/** A session's mark: its unread count, never a dot (a dot is Today's). */
export function sessionMark(
  session: Pick<SessionUnread, "unreadCount"> | undefined,
): SpaceMark {
  return session ? countMark(session.unreadCount) : undefined;
}

/** Main Chat's mark: its session's unread count. */
export function mainChatMark(state: ReadState | undefined): SpaceMark {
  if (!state) return undefined;
  return sessionMark(sessionOf(state.sessions, state.mainChat.conversationId));
}

export interface SessionRead {
  sessionId: string;
  seq: number;
  coversNewest: boolean;
}

export function readSession(state: ReadState, read: SessionRead): ReadState {
  const key = sessionKey(read.sessionId);
  const main = sameSession(state.mainChat.conversationId, read.sessionId);
  return {
    ...state,
    cursors: {
      ...state.cursors,
      [key]: Math.max(state.cursors[key] ?? 0, read.seq),
    },
    sessions: state.sessions.flatMap((row) => {
      if (!sameSession(row.sessionId, read.sessionId)) return [row];
      if (read.coversNewest) return [];
      return [{ ...row, lastReadSeq: Math.max(row.lastReadSeq, read.seq) }];
    }),
    mainChat: main
      ? {
          ...state.mainChat,
          lastReadSequence: Math.max(
            state.mainChat.lastReadSequence,
            read.seq,
          ),
          hasUnread: state.mainChat.hasUnread && !read.coversNewest,
        }
      : state.mainChat,
  };
}

export function sessionReadAnswer(
  state: ReadState,
  read: SessionRead,
  lastReadSeq: number,
): ReadState {
  const key = sessionKey(read.sessionId);
  if (!Number.isSafeInteger(lastReadSeq) || lastReadSeq < 0) return state;
  if (state.cursors[key] !== read.seq || lastReadSeq === read.seq) return state;
  if (lastReadSeq > read.seq)
    return readSession(state, {
      sessionId: read.sessionId,
      seq: lastReadSeq,
      coversNewest: false,
    });
  const main = sameSession(state.mainChat.conversationId, read.sessionId);
  return {
    ...state,
    cursors: { ...state.cursors, [key]: lastReadSeq },
    mainChat: main
      ? { ...state.mainChat, lastReadSequence: lastReadSeq }
      : state.mainChat,
  };
}

export function undoSessionRead(
  current: ReadState,
  read: SessionRead,
  before: ReadState,
): ReadState {
  const key = sessionKey(read.sessionId);
  if (current.cursors[key] !== read.seq) return current;
  const cursors = { ...current.cursors };
  if (before.cursors[key] === undefined) delete cursors[key];
  else cursors[key] = before.cursors[key];
  const row = sessionOf(before.sessions, read.sessionId);
  const main =
    sameSession(current.mainChat.conversationId, read.sessionId) &&
    sameSession(before.mainChat.conversationId, read.sessionId);
  return {
    ...current,
    cursors,
    sessions: [
      ...current.sessions.filter(
        (kept) => !sameSession(kept.sessionId, read.sessionId),
      ),
      ...(row ? [row] : []),
    ],
    mainChat: main ? before.mainChat : current.mainChat,
  };
}

export function unreadAfterSessionRead(
  kept: AccountUnread | undefined,
  appBadge: unknown,
): AccountUnread | undefined {
  const badge = count(appBadge);
  if (badge === undefined) return kept;
  return { ...(kept ?? noAccountUnread), appBadge: badge };
}

const noAccountUnread: AccountUnread = {
  spaces: [],
  sessions: [],
  mainChats: {},
  appBadge: undefined,
};

const isPlace = (value: unknown): value is SessionPlace =>
  value === "mainChat" || value === "gadget" || value === "conversation";

export const placeOf = (
  row: Pick<SessionUnread, "taskId" | "place">,
): SessionPlace => row.place ?? (row.taskId === null ? "mainChat" : "conversation");

export const MARK_CAP = 100;

export interface Marks {
  mainChat: number;
  gadgets: number;
  conversations: number;
  otherSpaces: number;
  sidebar: number;
  total: number;
  spaces: Record<string, number>;
  sessions: Record<string, number>;
}

export type MarkSession = Pick<
  SessionUnread,
  "sessionId" | "ownerId" | "taskId" | "place" | "unreadCount"
>;

const markCount = (value: unknown) =>
  typeof value === "number" && Number.isFinite(value)
    ? Math.max(0, Math.min(MARK_CAP, Math.trunc(value)))
    : 0;

export function marks({
  open,
  spaces,
  sessions,
}: {
  open: string | undefined;
  spaces: readonly string[];
  sessions: readonly MarkSession[];
}): Marks {
  const result: Marks = {
    mainChat: 0,
    gadgets: 0,
    conversations: 0,
    otherSpaces: 0,
    sidebar: 0,
    total: 0,
    spaces: Object.fromEntries(spaces.map((id) => [id, 0])),
    sessions: {},
  };
  const seen = new Set<string>();
  for (const row of sessions) {
    const space = row.ownerId
      ? spaces.find((id) => sameSpace(id, row.ownerId!))
      : undefined;
    const items = markCount(row.unreadCount);
    if (!space || !items || seen.has(sessionKey(row.sessionId))) continue;
    seen.add(sessionKey(row.sessionId));
    result.sessions[row.sessionId] = items;
    result.spaces[space] = (result.spaces[space] ?? 0) + items;
    const place = placeOf(row);
    if (!open || !sameSpace(space, open)) result.otherSpaces += items;
    else if (place === "mainChat") result.mainChat += items;
    else if (place === "gadget") result.gadgets += items;
    else result.conversations += items;
  }
  result.sidebar = result.gadgets + result.conversations + result.otherSpaces;
  result.total = result.mainChat + result.sidebar;
  return result;
}

export function accountMarks(
  kept: AccountUnread | undefined,
  owner: string | undefined,
  live?: readonly MarkSession[],
): Marks | undefined {
  if (!kept?.sessionsRead && !live) return undefined;
  const spaces = kept?.spaces ?? [];
  return marks({
    open: spaceOf(spaces, owner)?.ownerId,
    spaces: spaces.map((space) => space.ownerId),
    sessions: live ?? kept?.sessions ?? [],
  });
}

export const appBadgeOf = (
  kept: AccountUnread | undefined,
  counts: Marks | undefined,
) => counts?.total ?? kept?.appBadge;

export function spaceRowMark(
  space: SpaceUnread | undefined,
  counts: Marks | undefined,
): SpaceMark {
  if (!space || !counts) return spaceMark(space);
  return spaceMark({ ...space, chatUnread: counts.spaces[space.ownerId] ?? 0 });
}
