import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import {
  accountMarks,
  appBadgeOf,
  controlMarkLabel,
  decodeSessions,
  decodeSpaces,
  expandButtonMark,
  otherSpacesMark,
  sidebarButtonMark,
  unreadFromRead,
  marks,
  spaceRowMark,
  type ControlMark,
  type MarkSession,
  type Marks,
} from "../src/read-state-logic.ts";

interface MarksCase {
  name: string;
  open: string;
  spaces: string[];
  sessions: MarkSession[];
  todayNew?: string[];
  muted?: string[];
  expect: Marks & { otherSpacesMark?: ControlMark; sidebarButtonMark?: ControlMark };
}

const marked = (mark: ControlMark) => mark !== "none";

function assertMarksCarried(name: string, open: string, spaces: string[], todayNew: string[], result: Marks, muted: string[] = []) {
  const others = spaces.filter((id) => id.toLowerCase() !== open.toLowerCase() &&
    !muted.some((mutedId) => mutedId.toLowerCase() === id.toLowerCase()));
  const rowMarked = others.some((ownerId) =>
    spaceRowMark(
      { ownerId, chatUnread: 0, todayNew: todayNew.some((id) => id.toLowerCase() === ownerId.toLowerCase()) },
      result,
    ),
  );
  const other = otherSpacesMark(result);
  if (rowMarked) assert.ok(marked(other), `${name}: a marked menu row is carried by Other spaces`);
  if (result.otherSpaces > 0) assert.equal(other, result.otherSpaces, `${name}: Other spaces' count wins`);
  else assert.notEqual(typeof other, "number");
  for (const moreDot of [false, true]) {
    const button = sidebarButtonMark(result, moreDot);
    const expand = expandButtonMark(result, moreDot);
    if (marked(other) || moreDot || result.sidebar > 0)
      assert.ok(marked(button), `${name}: the sidebar button carries what it hides (moreDot ${moreDot})`);
    if (marked(other) || moreDot || result.conversations + result.otherSpaces > 0)
      assert.ok(marked(expand), `${name}: the folded expand button carries what it hides (moreDot ${moreDot})`);
    if (result.sidebar > 0) assert.equal(button, result.sidebar, `${name}: the sidebar button's count wins`);
    else assert.notEqual(typeof button, "number");
    const folded = result.conversations + result.otherSpaces;
    if (folded > 0) assert.equal(expand, folded, `${name}: the expand button's count wins`);
    else assert.notEqual(typeof expand, "number");
  }
}

const fixture = JSON.parse(
  readFileSync(
    new URL("../../contracts/fixtures/read-state-marks.json", import.meta.url),
    "utf8",
  ),
) as { cases: MarksCase[] };

for (const { name, open, spaces, sessions, todayNew, muted = [], expect } of fixture.cases)
  test(`marks: ${name}`, () => {
    const result = marks({ open, spaces, sessions, todayNew, muted });
    const { otherSpacesMark: wantOther, sidebarButtonMark: wantButton, ...want } = expect;
    assert.deepEqual(result, want);
    if (wantOther !== undefined) assert.equal(otherSpacesMark(result), wantOther);
    if (wantButton !== undefined) assert.equal(sidebarButtonMark(result, false), wantButton);
    assertMarksCarried(name, open, spaces, todayNew ?? [], result, muted);
    const isMuted = (id: string | undefined) => !!id && muted.some((mutedId) => mutedId.toLowerCase() === id.toLowerCase());
    const mutedOpen = isMuted(open) ? result.mainChat + result.gadgets + result.conversations : 0;
    assert.equal(result.mainChat + result.sidebar, result.total + mutedOpen);
    assert.equal(
      Object.entries(result.spaces).reduce((sum, [id, count]) => isMuted(id) ? sum : sum + count, 0),
      result.total,
    );
    assert.equal(
      result.gadgets + result.conversations + result.otherSpaces,
      result.sidebar,
    );
    const ownerOf = new Map(sessions.map((row) => [row.sessionId, row.ownerId]));
    assert.equal(
      Object.entries(result.sessions).reduce((sum, [id, count]) => isMuted(ownerOf.get(id)) ? sum : sum + count, 0),
      result.total,
    );
  });

test("marks: a muted Group stays out of the badge through the kept spaces, and its own row keeps its count", () => {
  const kept = {
    spaces: decodeSpaces([
      { ownerId: "p", chatUnread: 0, todayNew: false },
      { ownerId: "f", chatUnread: 3, todayNew: true, muted: true, mentioned: true },
    ]),
    sessions: [
      { sessionId: "m", ownerId: "p", taskId: null, place: "mainChat" as const, lastReadSeq: 1, unread: true, unreadCount: 1 },
      { sessionId: "x", ownerId: "f", taskId: null, place: "mainChat" as const, lastReadSeq: 1, unread: true, unreadCount: 3 },
    ],
    mainChats: {},
    appBadge: 1,
    sessionsRead: true,
  };
  assert.deepEqual(kept.spaces[1], { ownerId: "f", chatUnread: 3, todayNew: true, muted: true, mentioned: true });
  const counts = accountMarks(kept, undefined);
  assert.deepEqual([counts?.otherSpaces, counts?.otherSpacesNew, counts?.total], [0, false, 1]);
  assert.equal(appBadgeOf(kept, counts), 1);
  assert.deepEqual(spaceRowMark(kept.spaces[1], counts), { kind: "count", count: 3, text: "3" });
  const inside = accountMarks(kept, "f");
  assert.deepEqual([inside?.mainChat, inside?.otherSpaces, inside?.total], [3, 1, 1]);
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
  assert.equal(counts?.otherSpaces, 0);
  assert.equal(counts?.otherSpacesNew, false);
  assert.equal(counts?.sidebar, 0);
  assert.equal(appBadgeOf(kept, counts), 2);
  assert.deepEqual(spaceRowMark(kept.spaces[0], counts), { kind: "count", count: 2, text: "2" });
  assert.equal(spaceRowMark(kept.spaces[1], counts), undefined);
  const after = accountMarks(kept, "f", [kept.sessions[1]!]);
  assert.equal(after?.mainChat, 0);
  assert.equal(after?.conversations, 0);
  assert.equal(after?.total, 0);
  assert.equal(spaceRowMark(kept.spaces[0], after), undefined);
  assert.equal(spaceRowMark({ ownerId: "f", chatUnread: 0, todayNew: true }, accountMarks({ ...kept, sessions: [] }, "f")), undefined);
});

test("the server aggregate cannot supply a main-chat badge before the first session inventory", () => {
  const kept = { spaces: [], sessions: [], mainChats: {}, appBadge: 4 };
  assert.equal(accountMarks(kept, undefined), undefined);
  assert.equal(appBadgeOf(kept, accountMarks(kept, undefined)), undefined);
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
    [1, 0, 0, 0, 1],
  );
  assert.deepEqual(counts?.spaces, { p: 1, f: 0 });
  assert.equal(appBadgeOf(kept, counts), 1);
  assert.equal(spaceRowMark(kept.spaces[1], counts), undefined);
});

test("marks: new posts only in another space mark Other spaces with a dot and leave every count at 0", () => {
  const spaces = ["personal", "family-a"];
  const only = marks({ open: "personal", spaces, sessions: [], todayNew: ["FAMILY-A"] });
  assert.equal(only.otherSpacesNew, true);
  assert.deepEqual([only.otherSpaces, only.sidebar, only.total], [0, 0, 0]);
  assert.equal(marks({ open: "family-a", spaces, sessions: [], todayNew: ["family-a"] }).otherSpacesNew, false);
  assert.equal(marks({ open: "personal", spaces, sessions: [], todayNew: ["family-z"] }).otherSpacesNew, false);
  assert.equal(marks({ open: "personal", spaces, sessions: [] }).otherSpacesNew, false);
});

test("marks: whatever opens a mark carries it, and a count wins over a dot", () => {
  const spaces = ["personal", "family-a"];
  const none = marks({ open: "personal", spaces, sessions: [] });
  assert.deepEqual([otherSpacesMark(none), sidebarButtonMark(none, false), expandButtonMark(none, false)], ["none", "none", "none"]);
  assert.deepEqual([sidebarButtonMark(none, true), expandButtonMark(none, true)], ["dot", "dot"]);
  const posts = marks({ open: "personal", spaces, sessions: [], todayNew: ["family-a"] });
  assert.deepEqual([otherSpacesMark(posts), sidebarButtonMark(posts, false), expandButtonMark(posts, false)], ["dot", "dot", "dot"]);
  const chat = marks({
    open: "personal",
    spaces,
    sessions: [{ sessionId: "m", ownerId: "family-a", taskId: null, place: "mainChat", unreadCount: 2 }],
    todayNew: ["family-a"],
  });
  assert.deepEqual([otherSpacesMark(chat), sidebarButtonMark(chat, true), expandButtonMark(chat, true)], [2, 2, 2]);
  assert.equal(otherSpacesMark(undefined), "none");
  assert.equal(controlMarkLabel("Open sidebar", "none"), "Open sidebar");
  assert.equal(controlMarkLabel("Open sidebar", "dot"), "Open sidebar, new items");
  assert.equal(controlMarkLabel("Expand sidebar", 2), "Expand sidebar, 2 unread messages");
});
