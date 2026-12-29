import { test } from "node:test";
import assert from "node:assert/strict";
import { isSyncPage, mergeGap, mergeSyncBody, sameGrant, syncFileIds, uncoveredGaps, type SyncMessage, type SyncPage } from "../src/api/message-sync-types";
import { syncedUnread } from "../src/message-sync-projections";
import { gapNearWindow, interleaveGaps } from "../src/message-sync-gaps";

const body: SyncMessage = {
  id: "row",
  sequence: 17,
  role: "assistant",
  status: "completed",
  text: "Kept reply",
  createdAt: "2026-12-08T00:00:00Z",
  parts: [{ type: "data-instant-file", data: { fileId: "original", preview: { fileId: "preview" } } }],
};

test("unavailable bodies keep text and file references while applying new metadata", () => {
  const unavailable = { ...body, body: "unavailable" as const, retryable: false, text: "", parts: [], status: "failed" };
  const stored = mergeSyncBody(unavailable, body);
  assert.equal(stored.text, body.text);
  assert.equal(stored.status, "failed");
  assert.deepEqual([...syncFileIds(stored)], ["original", "preview"]);
  assert.equal(mergeSyncBody(unavailable).text, "");
});

test("overlapping gaps merge without filling the disjoint ranges", () => {
  const early = { afterSequence: 0, beforeSequence: 10 };
  const late = { afterSequence: 20, beforeSequence: 30 };
  const gaps = mergeGap(mergeGap([], late), early);
  assert.deepEqual(gaps, [early, late]);
  assert.deepEqual(mergeGap(gaps, { afterSequence: 28, beforeSequence: 40 }),
    [early, { afterSequence: 20, beforeSequence: 40 }]);
  assert.deepEqual(mergeGap(gaps, { afterSequence: 10, beforeSequence: 11 }), gaps);
});

test("a forward read at the first unread message leaves gaps before and after that page", () => {
  const gap = { afterSequence: 0, beforeSequence: 451 };
  const covered = { afterSequence: 80, beforeSequence: 131 };
  assert.deepEqual(uncoveredGaps(gap, [covered]), [
    { afterSequence: 0, beforeSequence: 81 }, { afterSequence: 130, beforeSequence: 451 },
  ]);
});

test("gaps keep their positions with missing neighbors and an empty window", () => {
  const gaps = [{ afterSequence: 0, beforeSequence: 4 }, { afterSequence: 8, beforeSequence: 13 }];
  const row = (sequence: number) => ({ sequence, title: String(sequence) });
  const marker = (gap: { beforeSequence: number }) => ({ sequence: gap.beforeSequence, title: "gap" });
  assert.deepEqual(interleaveGaps([row(6), row(20)], gaps, (row) => row.sequence, marker).map((row) => row.title),
    ["gap", "6", "gap", "20"]);
  assert.deepEqual(interleaveGaps([], gaps, (row) => row.sequence, marker).map((row) => row.sequence), [4, 13]);
  assert.equal(gapNearWindow(gaps, 20, true), undefined);
  assert.equal(gapNearWindow(gaps, 13, true), gaps[1]);
});

test("a fresh access grant and a changed conversation invalidate older work", () => {
  const space = { ownerId: "group", kind: "family", membershipId: "grant", conversationId: "chat",
    name: "Group", role: "member", lastReadSequence: 0, unreadCount: 0 } as const;
  assert.ok(sameGrant(space, { ...space, lastReadSequence: 17 }));
  assert.ok(!sameGrant(space, { ...space, membershipId: "new grant" }));
  assert.ok(!sameGrant(space, { ...space, conversationId: "new chat" }));
});

test("each continuation belongs to the original upper version", () => {
  const page: SyncPage = { version: 100, nextCursor: "continuation", spaces: [], changes: [] };
  assert.ok(isSyncPage(page, 80, null));
  assert.ok(isSyncPage({ ...page, nextCursor: null }, 80, 100));
  assert.ok(!isSyncPage({ ...page, version: 101 }, 80, 100));
  assert.ok(!isSyncPage({ ...page, version: 50 }, 80, null));
});

test("unopened spaces get authoritative Main Chat counts alongside existing task marks", () => {
  const inventory = [
    { ownerId: "person", kind: "personal", name: null, role: null, membershipId: null,
      conversationId: "personal-chat", lastReadSequence: 5, unreadCount: 2 },
    { ownerId: "group", kind: "family", name: "Group", role: "member", membershipId: "membership",
      conversationId: "group-chat", lastReadSequence: 9, unreadCount: 100 },
  ] as const;
  const projected = syncedUnread(inventory, [{ ownerId: "person", chatUnread: 9, todayNew: true }], [
    { sessionId: "personal-chat", ownerId: "person", taskId: null, unreadCount: 9 },
    { sessionId: "task", ownerId: "person", taskId: "task", unreadCount: 3 },
    { sessionId: "revoked", ownerId: "revoked", taskId: "other task", unreadCount: 4 },
  ]);
  assert.deepEqual(projected.spaces.map(({ chatUnread, todayNew }) => [chatUnread, todayNew]), [[2, true], [100, false]]);
  assert.deepEqual(projected.sessions.map(({ sessionId, unreadCount }) => [sessionId, unreadCount]),
    [["task", 3], ["personal-chat", 2], ["group-chat", 100]]);
});

test("a bootstrap window only reopens parts of a gap that were not conclusively filled", () => {
  const gap = { afterSequence: 0, beforeSequence: 60 };
  const filled = [{ afterSequence: 10, beforeSequence: 41 }];
  assert.deepEqual(uncoveredGaps(gap, filled),
    [{ afterSequence: 0, beforeSequence: 11 }, { afterSequence: 40, beforeSequence: 60 }]);
  assert.deepEqual(uncoveredGaps(gap, [gap]), []);
});
