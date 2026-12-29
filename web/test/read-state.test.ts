import test from "node:test";
import assert from "node:assert/strict";
import {
  MAX_OLDER_PAGES_TO_FIRST_UNREAD,
  NOTHING_UNREAD,
  NO_MARK,
  afterPosition,
  badgeText,
  briefIsNew,
  decodeSessions,
  forwardMainChat,
  forwardReadState,
  forwardSessions,
  forwardToday,
  mainChatMark,
  mainChatOpeningCursor,
  markOfCode,
  openingAnchor,
  readSession,
  readStateFromAnswer,
  pendingCount,
  sessionCursor,
  sessionMark,
  sessionOfTask,
  sessionReadAnswer,
  sessionUnread,
  staleSessions,
  taskMarkCode,
  titleWithUnread,
  todayReadTarget,
  withPendingInventory,
  withPendingReadState,
  unreadAfterSessionRead,
  unreadAnchor,
  type ReadState,
  type SessionUnread,
} from "../src/read-state-logic.ts";
import type { Brief, Message } from "../src/api/types.ts";

const message = (
  sequence: number,
  role = "assistant",
  status = "completed",
): Message => ({
  id: `m${sequence}`,
  sequence,
  role,
  status,
  text: "",
  createdAt: "2026-10-21T00:00:00Z",
});
const brief = (
  id: string,
  scheduledAt: string,
  localDate = "2026-10-21",
  status = "completed",
  cards = 1,
): Brief => ({
  id,
  kind: "morning",
  scheduledAt,
  localDate,
  status,
  label: "Post",
  createdAt: scheduledAt,
  sources: [],
  content: {
    cards: Array.from({ length: cards }, () => ({}) as never),
  },
});
const unread = { lastReadAt: null, lastReadBriefId: null };

test("a session counts only finished agent messages after the cursor", () => {
  assert.equal(
    sessionUnread(
      [message(1, "user"), message(2, "assistant", "streaming")],
      0,
    ),
    false,
  );
  assert.equal(
    sessionUnread(
      [message(1, "user"), message(2, "assistant", "cancelled")],
      0,
    ),
    false,
  );
  assert.equal(
    sessionUnread([message(1, "user"), message(2, "assistant", "failed")], 1),
    true,
  );
  assert.equal(sessionUnread([message(1, "user"), message(2)], 2), false);
});

test("a pending read counts from the device's own position", () => {
  assert.equal(pendingCount(3, 4, 9, undefined), 4, "nothing pending: the server's count");
  assert.equal(pendingCount(3, 4, 9, 2), 4, "a pending read behind the server's cursor changes nothing");
  assert.equal(pendingCount(3, 4, 9, 9), 0, "read up to the newest unread item: no mark");
  assert.equal(pendingCount(3, 4, 9, 12), 0);
  assert.equal(pendingCount(3, 4, 9, 7), 2, "at most the items after the pending read");
  assert.equal(pendingCount(3, 4, 30, 7), 4, "never more than the server counted");
  assert.equal(pendingCount(3, 4, undefined, 7), 4, "an older server without newestUnreadSeq keeps its count");
});

test("Main Chat opens at the first unread agent message, loading at most three older pages", () => {
  const messages = [
    message(10, "user"),
    message(11),
    message(12, "user"),
    message(13),
  ];
  assert.deepEqual(unreadAnchor(messages, 13, true, 0), { kind: "bottom" });
  assert.deepEqual(unreadAnchor(messages, 11, true, 0), {
    kind: "message",
    id: "m13",
    index: 3,
  });
  assert.deepEqual(unreadAnchor(messages, 9, true, 0), {
    kind: "message",
    id: "m11",
    index: 1,
  });
  assert.deepEqual(unreadAnchor(messages, 4, true, 0), { kind: "older" });
  assert.deepEqual(unreadAnchor(messages, 4, true, 3), { kind: "bottom" });
  assert.deepEqual(unreadAnchor(messages, 4, false, 0), {
    kind: "message",
    id: "m11",
    index: 1,
  });
});

test("Today marks every post after the position, in Feed order; without one, the last 7 days", () => {
  const position = {
    lastReadAt: "2026-10-21T08:00:00.000Z",
    lastReadBriefId: "b",
  };
  const now = Date.parse("2026-10-21T12:00:00Z");
  assert.equal(
    afterPosition(brief("a", "2026-10-21T08:00:00Z"), position),
    false,
  );
  assert.equal(
    afterPosition(brief("c", "2026-10-21T08:00:00Z"), position),
    true,
    "same time, higher id",
  );
  assert.equal(briefIsNew(brief("x", "2026-10-21T09:00:00Z"), position, now), true);
  assert.equal(
    briefIsNew(brief("y", "2026-10-21T07:00:00Z"), position, now),
    false,
  );
  assert.equal(
    briefIsNew(brief("x", "2026-10-20T09:00:00Z", "2026-10-20"), unread, now),
    true,
    "earlier days count",
  );
  assert.equal(
    briefIsNew(brief("x", "2026-10-10T09:00:00Z", "2026-10-10"), unread, now),
    false,
    "without a position, only the last 7 days",
  );
  assert.equal(
    briefIsNew(brief("x", "2026-10-10T09:00:00Z", "2026-10-10"), { lastReadAt: "2026-10-01T00:00:00Z", lastReadBriefId: "a" }, now),
    true,
    "with a position, any age",
  );
  assert.equal(
    briefIsNew(brief("x", "2026-10-21T09:00:00Z", "2026-10-21", "generating"), unread, now),
    false,
  );
  assert.equal(
    briefIsNew(brief("x", "2026-10-21T09:00:00Z", "2026-10-21", "completed", 0), unread, now),
    false,
  );
});

test("Today sends the newest completed post only when it moves the position forward", () => {
  const briefs = [
    brief("p", "2026-10-21T10:00:00Z", "2026-10-21", "generating"),
    brief("n", "2026-10-21T09:00:00Z"),
    brief("o", "2026-10-21T08:00:00Z"),
  ];
  assert.equal(todayReadTarget(briefs, unread)?.id, "n");
  assert.equal(
    todayReadTarget(briefs, {
      lastReadAt: "2026-10-21T09:00:00Z",
      lastReadBriefId: "n",
    }),
    undefined,
  );
  assert.equal(todayReadTarget([], unread), undefined);
});

test("a count's text and the page title: nothing for 0, the number, or 99+", () => {
  assert.equal(badgeText(0), undefined);
  assert.equal(badgeText(7), "7");
  assert.equal(badgeText(100), "99+");
  assert.equal(titleWithUnread("Today · Impo", 3), "(3) Today · Impo");
  assert.equal(titleWithUnread("Today · Impo", 0), "Today · Impo");
  assert.equal(titleWithUnread("Today · Impo", undefined), "Today · Impo");
  assert.equal(titleWithUnread("Today · Impo", 250), "(99+) Today · Impo");
});

test("Today's position only moves forward: a read from before this device's write keeps the known state", () => {
  const known = {
    lastReadAt: "2026-10-21T08:00:00Z",
    lastReadBriefId: "b2",
    hasUnread: false,
  };
  const stale = {
    lastReadAt: "2026-10-21T07:00:00Z",
    lastReadBriefId: "b1",
    hasUnread: true,
  };
  assert.equal(forwardToday(known, stale), known);
  // Same time, lower id: still before.
  const sameTime = { ...stale, lastReadAt: known.lastReadAt, lastReadBriefId: "b1" };
  assert.equal(forwardToday(known, sameTime), known);
  // A read without a position is before any known position.
  const empty = { lastReadAt: null, lastReadBriefId: null, hasUnread: true };
  assert.equal(forwardToday(known, empty), known);
  // The same position replaces the state (a write's answer, a later post arrived).
  const same = { ...known, hasUnread: true };
  assert.equal(forwardToday(known, same), same);
  // A later position replaces it.
  const later = { ...stale, lastReadAt: "2026-10-21T09:00:00Z", lastReadBriefId: "b3", hasUnread: false };
  assert.equal(forwardToday(known, later), later);
  // Nothing known yet: the read is taken.
  assert.equal(forwardToday(undefined, stale), stale);
  assert.equal(forwardToday(empty, stale), stale);

  const mainChat = { conversationId: "c", lastReadSequence: 9, hasUnread: true };
  const none = { sessions: [], cursors: {} };
  const merged = forwardReadState(
    { mainChat: { conversationId: "c", lastReadSequence: 12, hasUnread: false }, today: known, ...none },
    { mainChat, today: stale, ...none },
  );
  // Main Chat only moves forward too: the known position and its unread flag stay.
  assert.deepEqual(merged, {
    mainChat: { conversationId: "c", lastReadSequence: 12, hasUnread: false },
    today: known,
    ...none,
  });
  const fresh = { mainChat, today: later, ...none };
  assert.deepEqual(forwardReadState({ mainChat, today: known, ...none }, fresh), fresh);
  assert.deepEqual(forwardReadState(undefined, fresh), fresh);
});

test("Main Chat's position only moves forward within one conversation", () => {
  const known = { conversationId: "c", lastReadSequence: 12, hasUnread: false };
  // A read that started before this device's write: the known position and flag stay.
  const stale = { conversationId: "c", lastReadSequence: 9, hasUnread: true };
  assert.deepEqual(forwardMainChat(known, stale), known);
  // The same or a later position replaces it.
  const same = { ...known, hasUnread: true };
  assert.equal(forwardMainChat(known, same), same);
  const later = { conversationId: "c", lastReadSequence: 15, hasUnread: false };
  assert.equal(forwardMainChat(known, later), later);
  // A new main conversation always comes from the newer state.
  const other = { conversationId: "d", lastReadSequence: 1, hasUnread: true };
  assert.equal(forwardMainChat(known, other), other);
  assert.equal(forwardMainChat(undefined, stale), stale);
  const fresh = {
    mainChat: later,
    today: { lastReadAt: null, lastReadBriefId: null, hasUnread: false },
    sessions: [],
    cursors: {},
  };
  const forwarded = forwardReadState({ ...fresh, mainChat: known }, fresh);
  assert.equal(forwarded.mainChat, later);
  assert.equal(forwarded.today, fresh.today);
});

const row = (
  sessionId: string,
  lastReadSeq: number,
  unreadCount = 1,
  taskId: string | null = `t-${sessionId}`,
): SessionUnread => ({
  sessionId,
  ownerId: "o",
  taskId,
  lastReadSeq,
  unread: true,
  unreadCount,
});
const state = (over: Partial<ReadState> = {}): ReadState => ({
  mainChat: { conversationId: "main", lastReadSequence: 5, hasUnread: false },
  today: {
    lastReadAt: null,
    lastReadBriefId: null,
    hasUnread: false,
  },
  sessions: [],
  cursors: {},
  ...over,
});

test("every session opens at the first finished item after the cursor that the person did not write", () => {
  const mine = { ...message(11, "user"), author: { name: "Me", self: true } };
  const theirs = {
    ...message(12, "user"),
    author: { name: "Alice", self: false },
  };
  const messages = [
    message(10),
    mine,
    theirs,
    message(13, "assistant", "streaming"),
  ];
  assert.equal(sessionUnread([mine], 0), false);
  assert.equal(sessionUnread([theirs], 0), true);
  assert.deepEqual(unreadAnchor(messages, 10, false, 0), {
    kind: "message",
    id: "m12",
    index: 2,
  });
  assert.deepEqual(unreadAnchor(messages, 12, false, 0), { kind: "bottom" });
  assert.deepEqual(
    unreadAnchor(messages, 3, true, MAX_OLDER_PAGES_TO_FIRST_UNREAD - 1),
    { kind: "older" },
  );
  assert.deepEqual(
    unreadAnchor(messages, 3, true, MAX_OLDER_PAGES_TO_FIRST_UNREAD),
    { kind: "bottom" },
  );
});

test("the sessions list decodes leniently: unreadable rows are left out and a session is listed once", () => {
  assert.deepEqual(decodeSessions(undefined), []);
  assert.deepEqual(
    decodeSessions([
      { sessionId: "A", ownerId: "o", taskId: "t1", lastReadSeq: 4, unread: true, unreadCount: 2 },
      { sessionId: "a", ownerId: "o", taskId: "t1", lastReadSeq: 9, unread: true, unreadCount: 1 },
      { sessionId: "b", ownerId: "o", taskId: null, lastReadSeq: 0, unread: true, unreadCount: 1, addressedUnread: 4 },
      { sessionId: "c", lastReadSeq: -1 },
      { sessionId: "", lastReadSeq: 1 },
      null,
    ]),
    [
      { sessionId: "A", ownerId: "o", taskId: "t1", lastReadSeq: 4, unread: true, unreadCount: 2 },
      // A dropped field of older answers is not read.
      { sessionId: "b", ownerId: "o", taskId: null, lastReadSeq: 0, unread: true, unreadCount: 1 },
    ],
  );
  const answer = readStateFromAnswer({
    today: state().today,
    sessions: [{ sessionId: "s", lastReadSeq: 2, unread: true }],
  });
  assert.equal(answer.mainChat.conversationId, null);
  assert.deepEqual(answer.sessions, [
    { sessionId: "s", taskId: null, lastReadSeq: 2, unread: true, unreadCount: 0 },
  ]);
  assert.deepEqual(answer.cursors, {});
});

test("a session opens from its row's cursor, Main Chat from its own, and an unlisted session with nothing unread", () => {
  const known = state({ sessions: [row("s1", 7)], cursors: { s2: 3 } });
  assert.equal(sessionCursor(undefined, "s1"), null);
  assert.equal(sessionCursor(known, undefined), null);
  assert.equal(sessionCursor(known, "S1"), 7);
  assert.equal(sessionCursor(known, "main"), 5);
  assert.equal(sessionCursor(state({ cursors: { main: 8 } }), "MAIN"), 8);
  assert.equal(sessionCursor(known, "s2"), NOTHING_UNREAD);
  assert.equal(sessionCursor(known, "other"), NOTHING_UNREAD);
  assert.deepEqual(
    unreadAnchor([message(1, "user"), message(2)], NOTHING_UNREAD, true, 0),
    { kind: "bottom" },
  );
});

test("a session row shows its unread count, never a dot, and Main Chat takes the count from its session", () => {
  assert.equal(sessionMark(undefined), undefined);
  assert.deepEqual(sessionMark(row("s", 1)), { kind: "count", count: 1, text: "1" });
  assert.equal(sessionMark(row("s", 1, 0)), undefined);
  assert.deepEqual(sessionMark(row("s", 1, 3)), {
    kind: "count",
    count: 3,
    text: "3",
  });
  assert.deepEqual(sessionMark(row("s", 1, 100)), {
    kind: "count",
    count: 100,
    text: "99+",
  });
  assert.equal(mainChatMark(undefined), undefined);
  assert.equal(mainChatMark(state()), undefined);
  // Main Chat unread without its listed session has no count to show (and a dot is Today's).
  assert.equal(
    mainChatMark(
      state({
        mainChat: { conversationId: "main", lastReadSequence: 5, hasUnread: true },
      }),
    ),
    undefined,
  );
  assert.deepEqual(mainChatMark(state({ sessions: [row("MAIN", 5, 2, null)] })), {
    kind: "count",
    count: 2,
    text: "2",
  });
  assert.equal(sessionOfTask([row("s", 1)], "T-S")?.sessionId, "s");
  assert.equal(sessionOfTask([row("s", 1)], undefined), undefined);
  assert.equal(sessionOfTask([row("s", 1, 0, null)], "t-s"), undefined);
  assert.equal(taskMarkCode([row("s", 1, 4)], "t-s"), 4);
  assert.equal(taskMarkCode([row("s", 1)], "t-s"), 1);
  assert.equal(taskMarkCode([row("s", 1, 0)], "t-s"), NO_MARK);
  assert.equal(taskMarkCode([row("s", 1)], "t-other"), NO_MARK);
  assert.deepEqual(markOfCode(4), { kind: "count", count: 4, text: "4" });
  assert.equal(markOfCode(0), undefined);
  assert.equal(markOfCode(NO_MARK), undefined);
  assert.equal(markOfCode(undefined), undefined);
});

test("reading a session moves its cursor at once and clears the mark when the newest item is covered", () => {
  const before = state({ sessions: [row("s1", 7, 2), row("s2", 1)] });
  const partly = readSession(before, {
    sessionId: "S1",
    seq: 9,
    coversNewest: false,
  });
  assert.equal(partly.cursors.s1, 9);
  assert.deepEqual(
    partly.sessions.map((s) => [s.sessionId, s.lastReadSeq]),
    [
      ["s1", 9],
      ["s2", 1],
    ],
  );
  const all = readSession(partly, {
    sessionId: "s1",
    seq: 12,
    coversNewest: true,
  });
  assert.deepEqual(
    all.sessions.map((s) => s.sessionId),
    ["s2"],
  );
  assert.equal(all.cursors.s1, 12);
  assert.equal(sessionCursor(all, "s1"), NOTHING_UNREAD);
  const backwards = readSession(all, {
    sessionId: "s1",
    seq: 4,
    coversNewest: false,
  });
  assert.equal(backwards.cursors.s1, 12);
  const main = readSession(
    state({
      mainChat: { conversationId: "main", lastReadSequence: 5, hasUnread: true },
    }),
    { sessionId: "main", seq: 8, coversNewest: true },
  );
  assert.deepEqual(main.mainChat, {
    conversationId: "main",
    lastReadSequence: 8,
    hasUnread: false,
  });
});

test("a refresh that raced this device's write keeps the known cursor and does not bring the mark back", () => {
  const read = readSession(state({ sessions: [row("s1", 7, 1)] }), {
    sessionId: "s1",
    seq: 12,
    coversNewest: true,
  });
  const stale = [row("s1", 7, 1), row("s2", 0)];
  assert.equal(staleSessions(read, stale), true);
  const kept = forwardSessions(read, stale);
  assert.deepEqual(
    kept.sessions.map((s) => s.sessionId),
    ["s2"],
  );
  assert.deepEqual(kept.cursors, { s1: 12, s2: 0 });
  const newer = [row("s1", 12, 1)];
  assert.equal(staleSessions(read, newer), false);
  assert.deepEqual(forwardSessions(read, newer).sessions, newer);
  assert.equal(staleSessions(undefined, stale), false);
  assert.equal(
    forwardReadState(read, state({ sessions: stale })).cursors.s1,
    12,
  );
});

test("the session write's answer replaces the cursor it names: higher from another device, lower from the cap", () => {
  const write = { sessionId: "s1", seq: 12, coversNewest: true };
  const read = readSession(state({ sessions: [row("s1", 7)] }), write);
  assert.equal(sessionReadAnswer(read, write, 12), read);
  assert.equal(sessionReadAnswer(read, write, 15).cursors.s1, 15);
  assert.equal(sessionReadAnswer(read, write, 10).cursors.s1, 10);
  assert.equal(sessionReadAnswer(read, write, -1), read);
  const later = readSession(read, {
    sessionId: "s1",
    seq: 14,
    coversNewest: true,
  });
  assert.equal(sessionReadAnswer(later, write, 10), later);
  const main = { sessionId: "main", seq: 9, coversNewest: true };
  const capped = sessionReadAnswer(readSession(state(), main), main, 6);
  assert.equal(capped.mainChat.lastReadSequence, 6);
  assert.equal(capped.cursors.main, 6);
});

test("a read the server has not answered keeps its sessions read across a refresh", () => {
  const answer = state({
    mainChat: { conversationId: "MAIN", lastReadSequence: 5, hasUnread: true },
    sessions: [
      { ...row("MAIN", 5, 3, null), newestUnreadSeq: 9 },
      { ...row("s1", 7, 4), newestUnreadSeq: 20 },
      { ...row("s2", 2, 1), newestUnreadSeq: 3 },
    ],
  });
  const merged = withPendingReadState(answer, { main: 9, s1: 12 });
  assert.deepEqual(merged.sessions.map((session) => [session.sessionId, session.lastReadSeq, session.unreadCount]),
    [["s1", 12, 4], ["s2", 2, 1]]);
  assert.deepEqual(merged.mainChat, { conversationId: "MAIN", lastReadSequence: 9, hasUnread: false });
  assert.equal(merged.cursors.main, 9);
  assert.equal(withPendingReadState(answer, {}), answer, "nothing pending: the answer as it is");
  const inventory = [
    { conversationId: "MAIN", lastReadSequence: 5, unreadCount: 3, newestUnreadSequence: 9 },
    { conversationId: null, lastReadSequence: 0, unreadCount: 0 },
  ];
  assert.deepEqual(withPendingInventory(inventory, { main: 9 })[0], { conversationId: "MAIN", lastReadSequence: 9, unreadCount: 0, newestUnreadSequence: 9 });
  assert.equal(withPendingInventory(inventory, { main: 9 })[1], inventory[1]);
});

test("the session write's answer sets the app badge and keeps the lists", () => {
  const kept = {
    spaces: [{ ownerId: "o", chatUnread: 1, todayNew: false }],
    sessions: [row("s", 1)],
    mainChats: { personal: "main" },
    appBadge: 4,
  };
  assert.deepEqual(unreadAfterSessionRead(kept, 3), { ...kept, appBadge: 3 });
  assert.equal(unreadAfterSessionRead(kept, "3"), kept);
  assert.deepEqual(unreadAfterSessionRead(undefined, 0), {
    spaces: [],
    sessions: [],
    mainChats: {},
    appBadge: 0,
  });
});

test("a Circle opens from its cursor, independent of the capped unread count", () => {
  const space = {
    ownerId: "smiths", conversationId: "chat", kind: "family" as const, membershipId: "member",
    name: "Smiths", role: null, lastReadSequence: 80, unreadCount: 100, newestUnreadSequence: 500,
  };
  assert.equal(mainChatOpeningCursor(space, undefined, undefined), 80);
  assert.equal(mainChatOpeningCursor(space, undefined, 90), 90);
  assert.equal(mainChatOpeningCursor(space, undefined, 500), NOTHING_UNREAD);
  const tail = [message(451), message(500)];
  const gap = { afterSequence: 0, beforeSequence: 451 };
  assert.deepEqual(openingAnchor(tail, 80, true, 3, false, [gap]), { kind: "seek", after: 80, gap });
  assert.deepEqual(openingAnchor(tail, 80, true, 3, false, []), { kind: "seek", after: 80 });
  const rows = [message(81, "user"), message(82), ...tail];
  const gaps = [{ afterSequence: 0, beforeSequence: 81 }, { afterSequence: 82, beforeSequence: 451 }];
  assert.deepEqual(openingAnchor(rows, 80, true, 3, false, gaps), { kind: "message", id: "m82", index: 1 });
  assert.deepEqual(openingAnchor(rows, NOTHING_UNREAD, true, 3, false, gaps), { kind: "bottom" });
  const middle = { afterSequence: 81, beforeSequence: 451 };
  assert.deepEqual(openingAnchor([rows[0], ...tail], 80, true, 3, false, [middle]), { kind: "seek", after: 81, gap: middle });
});

test("a history that may be behind the server waits before it opens at the bottom", () => {
  const held = [message(1, "user"), message(2), message(3, "user")];
  assert.deepEqual(openingAnchor(held, 2, false, 0, true), { kind: "wait" });
  assert.deepEqual(openingAnchor(held, 2, false, 0, false), {
    kind: "bottom",
  });
  assert.deepEqual(openingAnchor(held, NOTHING_UNREAD, false, 0, true), {
    kind: "wait",
  });
  const fresh = [...held, message(4), message(5)];
  assert.deepEqual(openingAnchor(fresh, 2, false, 0, true), {
    kind: "message",
    id: fresh[3].id,
    index: 3,
  });
  assert.deepEqual(openingAnchor(fresh, 2, false, 0, false), {
    kind: "message",
    id: fresh[3].id,
    index: 3,
  });
  assert.deepEqual(openingAnchor(fresh, 5, false, 0, false), {
    kind: "bottom",
  });
});

test("unread items in older pages are loaded while the history catches up", () => {
  const tail = [message(11), message(12)];
  assert.deepEqual(openingAnchor(tail, 4, true, 0, true), { kind: "older" });
  assert.deepEqual(
    openingAnchor(tail, 4, true, MAX_OLDER_PAGES_TO_FIRST_UNREAD, true),
    { kind: "wait" },
  );
  assert.deepEqual(
    openingAnchor(tail, 4, true, MAX_OLDER_PAGES_TO_FIRST_UNREAD, false),
    { kind: "bottom" },
  );
});
