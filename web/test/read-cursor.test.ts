import test from "node:test";
import assert from "node:assert/strict";
import {
  CursorReporter,
  PendingReads,
  type CursorWrite,
} from "../src/read-cursor.ts";
import { attended } from "../src/attention.ts";
import { withPendingInventory } from "../src/read-state-logic.ts";

const flush = () => new Promise((resolve) => setImmediate(resolve));

function memory() {
  const items = new Map<string, string>();
  return {
    getItem: (key: string) => items.get(key) ?? null,
    setItem: (key: string, value: string) => void items.set(key, value),
    items,
  };
}

function reporterWith(
  send: (write: CursorWrite) => Promise<number>,
  visible: () => boolean = () => true,
  storage = memory(),
) {
  const sent: CursorWrite[] = [];
  const pending = new PendingReads(storage, "reads");
  const reporter = new CursorReporter({
    send: (write) => {
      sent.push(write);
      return send(write);
    },
    visible,
    pending,
  });
  return { reporter, sent, pending, storage };
}

test("a read is sent at once, with no wait", async () => {
  const { reporter, sent, pending } = reporterWith(async (write) => write.seq);
  reporter.learn("s", 5);
  reporter.report("S", 9, true);
  assert.equal(pending.get("s"), 9, "the read waits on the device until the answer");
  assert.equal(reporter.cursor("s"), 9);
  await flush();
  assert.deepEqual(sent, [{ sessionId: "S", seq: 9, coversNewest: true }]);
  assert.equal(pending.get("s"), undefined);
  assert.equal(reporter.cursor("s"), 9);
});

test("the cursor only moves forward: a sequence at or below the known one is never sent", async () => {
  const { reporter, sent } = reporterWith(async (write) => write.seq);
  reporter.learn("s", 9);
  reporter.report("s", 9, true);
  reporter.report("s", 4, true);
  reporter.report("s", -1, true);
  reporter.report("s", 1.5, true);
  reporter.learn("s", 3);
  assert.equal(reporter.cursor("s"), 9);
  reporter.report("s", 10, true);
  await flush();
  assert.deepEqual(sent.map((write) => write.seq), [10]);
});

test("an answered read keeps its position until the synced counts include it", async () => {
  const { reporter, pending } = reporterWith(async () => 8);
  reporter.report("S", 9, true);
  assert.deepEqual(pending.positions(), { s: 9 });
  await flush();
  assert.deepEqual(pending.snapshot(), {}, "the answer removes the waiting read");
  assert.deepEqual(pending.positions(), { s: 8 }, "the server's own position is the one kept");
  const inventory = [{ conversationId: "S", lastReadSequence: 7, unreadCount: 1, newestUnreadSequence: 8 }];
  assert.equal(withPendingInventory(inventory, pending.positions())[0]!.unreadCount, 0, "an inventory from before the read");
  const newer = [{ conversationId: "S", lastReadSequence: 7, unreadCount: 2, newestUnreadSequence: 9 }];
  assert.equal(withPendingInventory(newer, pending.positions())[0]!.unreadCount, 1, "an item after the read counts");
});

test("a visible page reads only while the person is at it", () => {
  const page = { shown: true, away: false, systemActive: undefined, sinceInput: 0 };
  assert.equal(attended(page), true);
  assert.equal(attended({ ...page, shown: false }), false);
  assert.equal(attended({ ...page, away: true }), false, "another window has the focus");
  assert.equal(attended({ ...page, sinceInput: 60_000 }), false, "left open");
  assert.equal(attended({ ...page, systemActive: false }), false, "an idle or locked Mac");
  assert.equal(attended({ ...page, systemActive: true, sinceInput: 600_000 }), true, "the Desktop app answers for itself");
  assert.equal(attended({ ...page, systemActive: true, away: true }), false, "a Mac window behind another one");
});

test("a hidden page reads nothing", async () => {
  let visible = false;
  const { reporter, sent, pending } = reporterWith(async (write) => write.seq, () => visible);
  reporter.report("s", 3, true);
  await flush();
  assert.deepEqual(sent, []);
  assert.equal(pending.get("s"), undefined);
  visible = true;
  reporter.report("s", 3, true);
  await flush();
  assert.deepEqual(sent, [{ sessionId: "s", seq: 3, coversNewest: true }]);
});

test("a session without a known cursor sends once, 0 for an empty session", async () => {
  const { reporter, sent } = reporterWith(async (write) => write.seq);
  assert.equal(reporter.cursor("empty"), undefined);
  reporter.report("empty", 0, true);
  await flush();
  assert.deepEqual(sent, [{ sessionId: "empty", seq: 0, coversNewest: true }]);
  assert.equal(reporter.cursor("empty"), 0);
  reporter.report("empty", 0, true);
  await flush();
  assert.equal(sent.length, 1);
});

test("one session writes one at a time, and the newer position follows the answer", async () => {
  const answers: Array<(seq: number) => void> = [];
  const { reporter, sent } = reporterWith(
    () => new Promise<number>((resolve) => answers.push(resolve)),
  );
  reporter.report("s", 5, false);
  reporter.report("s", 8, true);
  assert.deepEqual(sent.map((write) => write.seq), [5]);
  answers[0]!(5);
  await flush();
  assert.deepEqual(sent.map((write) => write.seq), [5, 8]);
  answers[1]!(8);
  await flush();
  assert.equal(reporter.cursor("s"), 8);
});

test("the answer is the stored cursor: lower for the cap, higher from another device", async () => {
  const { reporter } = reporterWith(async (write) => (write.seq === 6 ? 4 : 20));
  reporter.report("s", 6, true);
  await flush();
  assert.equal(reporter.cursor("s"), 4);
  reporter.report("s", 7, true);
  await flush();
  assert.equal(reporter.cursor("s"), 20);
});

test("a failed write keeps the read on the device and never moves the cursor back", async () => {
  let fail = true;
  const storage = memory();
  const { reporter, sent, pending } = reporterWith(async (write) => {
    if (fail) throw new Error("offline");
    return write.seq;
  }, () => true, storage);
  reporter.learn("s", 2);
  reporter.report("s", 5, true);
  await flush();
  assert.equal(reporter.cursor("s"), 5);
  assert.equal(pending.get("s"), 5);
  assert.deepEqual(JSON.parse(storage.items.get("reads")!), { s: 5 }, "kept across a restart");
  const restarted = new PendingReads(storage, "reads");
  assert.equal(restarted.get("S"), 5);
  fail = false;
  reporter.flush();
  await flush();
  assert.deepEqual(sent.map((write) => write.seq), [5, 5]);
  assert.equal(pending.get("s"), undefined);
  assert.deepEqual(JSON.parse(storage.items.get("reads")!), {});
});

test("a dropped write (the session is gone) settles the read", async () => {
  const { reporter, pending } = reporterWith(async (write) => write.seq);
  pending.add("gone", 4);
  reporter.flush();
  await flush();
  assert.equal(pending.get("gone"), undefined);
});

test("a closed reporter sends nothing, and its reads stay for the next one", async () => {
  const { reporter, sent, pending } = reporterWith(async (write) => write.seq);
  reporter.close();
  pending.add("s", 5);
  reporter.flush();
  reporter.report("t", 3, true);
  await flush();
  assert.deepEqual(sent, []);
  assert.equal(pending.get("s"), 5);
});

test("a stored list that is not a list of reads is ignored", () => {
  const storage = memory();
  storage.setItem("reads", JSON.stringify({ s: "5", t: -1, u: 3 }));
  assert.deepEqual(new PendingReads(storage, "reads").snapshot(), { u: 3 });
  storage.setItem("reads", "not json");
  assert.deepEqual(new PendingReads(storage, "reads").snapshot(), {});
});
