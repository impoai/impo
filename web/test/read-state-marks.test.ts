import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import {
  accountMarks,
  appBadgeOf,
  decodeSessions,
  decodeSpaces,
  unreadFromRead,
  marks,
  spaceRowMark,
  type MarkSession,
  type Marks,
} from "../src/read-state-logic.ts";

interface MarksCase {
  name: string;
  open: string;
  spaces: string[];
  sessions: MarkSession[];
  expect: Marks;
}

const fixture = JSON.parse(
  readFileSync(
    new URL("../../contracts/fixtures/read-state-marks.json", import.meta.url),
    "utf8",
  ),
) as { cases: MarksCase[] };

for (const { name, open, spaces, sessions, expect } of fixture.cases)
  test(`marks: ${name}`, () => {
    const result = marks({ open, spaces, sessions });
    assert.deepEqual(result, expect);
    assert.equal(result.mainChat + result.sidebar, result.total);
    assert.equal(
      Object.values(result.spaces).reduce((sum, count) => sum + count, 0),
      result.total,
    );
    assert.equal(
      result.gadgets + result.conversations + result.otherSpaces,
      result.sidebar,
    );
    assert.equal(
      Object.values(result.sessions).reduce((sum, count) => sum + count, 0),
      result.total,
    );
  });

test("marks: a decoded answer keeps each session's place, and a missing or unknown place falls back by taskId", () => {
  const decoded = decodeSessions([
    { sessionId: "g", ownerId: "p", taskId: "t1", place: "gadget", lastReadSeq: 1, unread: true, unreadCount: 2 },
    { sessionId: "m", ownerId: "p", taskId: null, lastReadSeq: 1, unread: true, unreadCount: 1 },
    { sessionId: "c", ownerId: "p", taskId: "t2", place: "elsewhere", lastReadSeq: 1, unread: true, unreadCount: 3 },
  ]);
  assert.equal(decoded[0]!.place, "gadget");
  assert.equal(decoded[1]!.place, undefined);
  assert.equal(decoded[2]!.place, undefined);
  const result = marks({ open: "p", spaces: ["p"], sessions: decoded });
  assert.deepEqual(
    [result.gadgets, result.mainChat, result.conversations, result.total],
    [2, 1, 3, 6],
  );
});

test("marks: the badge and the menu counts follow the held sessions, never a separate number", () => {
  const kept = {
    spaces: [
      { ownerId: "P", chatUnread: 9, todayNew: false },
      { ownerId: "f", chatUnread: 9, todayNew: true },
    ],
    sessions: [
      { sessionId: "m", ownerId: "p", taskId: null, place: "mainChat" as const, lastReadSeq: 1, unread: true, unreadCount: 2 },
      { sessionId: "x", ownerId: "F", taskId: "t", place: "conversation" as const, lastReadSeq: 1, unread: true, unreadCount: 1 },
    ],
    mainChats: {},
    appBadge: 9,
    sessionsRead: true,
  };
  const counts = accountMarks(kept, undefined);
  assert.equal(counts?.mainChat, 2);
  assert.equal(counts?.otherSpaces, 1);
  assert.equal(counts?.sidebar, 1);
  assert.equal(appBadgeOf(kept, counts), 3);
  assert.deepEqual(spaceRowMark(kept.spaces[0], counts), { kind: "count", count: 2, text: "2" });
  assert.deepEqual(spaceRowMark(kept.spaces[1], counts), { kind: "count", count: 1, text: "1" });
  const live = [kept.sessions[1]!];
  const after = accountMarks(kept, "f", live);
  assert.equal(after?.mainChat, 0);
  assert.equal(after?.conversations, 1);
  assert.equal(after?.total, 1);
  assert.deepEqual(spaceRowMark(kept.spaces[0], after), undefined);
  assert.deepEqual(spaceRowMark({ ownerId: "f", chatUnread: 0, todayNew: true }, accountMarks({ ...kept, sessions: [] }, "f")), { kind: "dot" });
});

test("marks: before any sessions are held, the badge is the last appBadge the server said", () => {
  const kept = { spaces: [], sessions: [], mainChats: {}, appBadge: 4 };
  assert.equal(accountMarks(kept, undefined), undefined);
  assert.equal(appBadgeOf(kept, accountMarks(kept, undefined)), 4);
  assert.equal(appBadgeOf(undefined, undefined), undefined);
});

test("marks: a space decodes from its ownerId alone, so its sessions still count without chatUnread", () => {
  const spaces = decodeSpaces([
    { ownerId: "p", todayNew: false },
    { ownerId: "f", todayNew: true },
    { ownerId: "F", chatUnread: 4 },
    { chatUnread: 2 },
  ]);
  assert.deepEqual(spaces, [
    { ownerId: "p", chatUnread: 0, todayNew: false },
    { ownerId: "f", chatUnread: 0, todayNew: true },
  ]);
  const sessions = decodeSessions([
    { sessionId: "m", ownerId: "p", taskId: null, place: "mainChat", lastReadSeq: 1, unread: true, unreadCount: 1 },
    { sessionId: "g", ownerId: "p", taskId: "t1", place: "gadget", lastReadSeq: 1, unread: true, unreadCount: 2 },
    { sessionId: "x", ownerId: "f", taskId: "t2", place: "conversation", lastReadSeq: 1, unread: true, unreadCount: 3 },
  ]);
  const answer = {
    today: { lastReadAt: null, lastReadBriefId: null, hasUnread: false },
    mainChat: { conversationId: "m", lastReadSequence: 1, hasUnread: true },
    spaces: [{ ownerId: "p" }, { ownerId: "f", todayNew: true }],
  };
  const kept = unreadFromRead(answer, undefined, { today: answer.today, mainChat: answer.mainChat, sessions });
  const counts = accountMarks(kept, undefined);
  assert.deepEqual(
    [counts?.mainChat, counts?.gadgets, counts?.otherSpaces, counts?.sidebar, counts?.total],
    [1, 2, 3, 5, 6],
  );
  assert.deepEqual(counts?.spaces, { p: 3, f: 3 });
  assert.equal(appBadgeOf(kept, counts), 6);
  assert.deepEqual(spaceRowMark(kept.spaces[1], counts), { kind: "count", count: 3, text: "3" });
});
