import assert from "node:assert/strict";
import test from "node:test";
import { switchFamilies, switchRows, type OwnerContext } from "../src/family";
import { decodeSpaces, unreadFromRead, unreadWithContexts, type AccountUnread } from "../src/read-state-logic";

const first = "2026-12-04T08:00:00.000Z";
const second = "2026-12-04T09:00:00.000Z";
const third = "2026-12-04T10:00:00.000Z";
const personal: OwnerContext = { ownerId: "person", kind: "personal", name: "Personal", role: null, lastActivityAt: third };

const group = (id: string, lastActivityAt?: string | null): OwnerContext => ({
  ownerId: id, kind: "family", name: id, role: "member", lastActivityAt,
});

const space = (ownerId: string, lastActivityAt: string | null, unread = false) => ({
  ownerId, chatUnread: Number(unread), todayNew: unread, lastActivityAt,
});

function read(kept: AccountUnread, owner: string | undefined, spaces: ReturnType<typeof space>[]) {
  const state = {
    mainChat: { conversationId: null, lastReadSequence: 0, hasUnread: false },
    today: { lastReadAt: null, lastReadBriefId: null, hasUnread: false },
    sessions: [],
  };
  return unreadFromRead({ ...state, spaces }, owner, state, kept);
}

function order(kept: AccountUnread, owner?: string) {
  return switchRows({
    owner,
    familyOnly: false,
    families: switchFamilies(kept.groupContexts, undefined, owner, undefined),
    groupActivity: kept.groupActivity,
    invite: undefined,
    canCreate: false,
  }).map((row) => row.title);
}

test("opening and reading a group does not move it, even when its unread marks clear", () => {
  const joined = unreadWithContexts(undefined, [personal, group("Older", first), group("Newer", second)]);
  const spaces = [space("person", third), space("Older", first, true), space("Newer", second)];
  const before = read(joined, undefined, spaces);
  assert.equal(before.spaces[1]?.todayNew, true);
  assert.deepEqual(order(before), ["Personal", "Newer", "Older"]);
  assert.deepEqual(order(before, "Older"), ["Personal", "Newer", "Older"]);
  const after = read(before, "Older", spaces);
  assert.equal(after.spaces[1]?.todayNew, false);
  assert.equal(after.spaces[1]?.chatUnread, 0);
  assert.deepEqual(order(after, "Older"), ["Personal", "Newer", "Older"]);
});

test("a new item moves its group up and older or null responses from either route keep it there", () => {
  const joined = unreadWithContexts(undefined, [personal, group("Older", first), group("Newer", second)]);
  const fresh = read(joined, undefined, [space("person", third), space("older", third), space("Newer", first)]);
  assert.deepEqual(order(fresh), ["Personal", "Older", "Newer"]);
  assert.equal(fresh.groupActivity?.has("person"), false);
  assert.equal(fresh.groupActivity?.get("newer"), Date.parse(second));

  const oldContexts = unreadWithContexts(fresh, [personal, group("Older", null), group("Newer", second)]);
  const oldRead = read(oldContexts, undefined, [space("person", null), space("Older", first), space("Newer", null)]);
  assert.deepEqual(order(oldRead), ["Personal", "Older", "Newer"]);
  assert.equal(oldRead.groupActivity, fresh.groupActivity);
});

test("null, missing and tied activity times preserve server order", () => {
  const joined = unreadWithContexts(undefined, [personal, group("Z", null), group("B"), group("A", null)]);
  assert.deepEqual(order(joined), ["Personal", "Z", "B", "A"]);
  const tied = unreadWithContexts(joined, [personal, group("Z", first), group("B", "2026-12-04T16:00:00+08:00"), group("A", null)]);
  assert.deepEqual(order(tied), ["Personal", "Z", "B", "A"]);
  assert.deepEqual(tied.groupContexts?.map((entry) => entry.name), ["Personal", "Z", "B", "A"]);
});

test("read-state decoding keeps valid activity times and nulls and skips malformed values", () => {
  assert.deepEqual(decodeSpaces([
    { ownerId: "older", lastActivityAt: first },
    { ownerId: "empty", lastActivityAt: null },
    { ownerId: "bad", lastActivityAt: "not a timestamp" },
  ]), [space("older", first), space("empty", null), { ownerId: "bad", chatUnread: 0, todayNew: false }]);
});
