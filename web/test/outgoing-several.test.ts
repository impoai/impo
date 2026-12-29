import assert from "node:assert/strict";
import test from "node:test";
import { drainOutgoing, OutgoingCommands, type AdmissionReceipt } from "../src/api/outgoing-commands.ts";
import { Outbox, type PendingCommand, type StorageLike } from "../src/api/outbox.ts";
import { ChatTimeline } from "../src/api/timeline.ts";
import { t } from "../src/i18n/runtime.ts";

class Storage implements StorageLike {
  values = new Map<string, string>();
  getItem(key: string) { return this.values.get(key) ?? null; }
  setItem(key: string, value: string) { this.values.set(key, value); }
  removeItem(key: string) { this.values.delete(key); }
}
const command = (id: string): PendingCommand => ({ path: "/conversation/messages", createdAt: "2026-12-12T10:00:00Z",
  body: { clientMessageId: id, text: `Message ${id}`, steer: true } });
const receipt = (id: string): AdmissionReceipt => ({ messageId: `server-${id}`, submissionId: `run-${id}` });
function fixture(storage = new Storage()) {
  const box = new Outbox("alice", "main", storage);
  return { storage, box, adapter: new OutgoingCommands(box, "alice:main", storage) };
}
function deferred<T>() {
  let resolve!: (value: T) => void, reject!: (error: Error) => void;
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
}
const settle = () => new Promise<void>((resolve) => setImmediate(resolve));
const order = (adapter: OutgoingCommands) => adapter.get().map((row) => row.delivery.clientId);
const phases = (adapter: OutgoingCommands) => Object.fromEntries(adapter.get().map((row) => [row.delivery.clientId, row.delivery.phase]));

function sender(adapter: OutgoingCommands, answer: (id: string) => Promise<AdmissionReceipt>) {
  const posts: PendingCommand[] = [];
  let inFlight = 0, most = 0;
  const drain = () => drainOutgoing(adapter, adapter.next, async (row) => {
    await adapter.dispatch(row.delivery.clientId, async (frozen) => {
      posts.push(frozen);
      most = Math.max(most, ++inFlight);
      try { return await answer(String(frozen.body.clientMessageId)); } finally { inFlight--; }
    }).catch(() => {});
  });
  return { posts, drain, most: () => most };
}

test("a failed message never blocks the next send: the new one is captured and posted, the failed one stays failed", async () => {
  const f = fixture();
  f.adapter.capture(command("a"));
  await assert.rejects(f.adapter.dispatch("a", async () => { throw new Error("offline"); }));
  const send = sender(f.adapter, async (id) => receipt(id));
  f.adapter.capture(command("b"));
  assert.equal(f.adapter.next()?.delivery.clientId, "b");
  await send.drain();
  assert.deepEqual(send.posts.map((value) => value.body.clientMessageId), ["b"]);
  assert.deepEqual(phases(f.adapter), { a: "failed", b: "accepted" });
  assert.deepEqual(order(f.adapter), ["a", "b"], "the failed row keeps its place");
  assert.deepEqual(f.box.list(), [command("a")], "only the failed message is still saved");
});

test("three quick sends leave in capture order, one at a time", async () => {
  const f = fixture();
  const answers = new Map(["a", "b", "c"].map((id) => [id, deferred<AdmissionReceipt>()]));
  const send = sender(f.adapter, (id) => answers.get(id)!.promise);
  for (const id of ["a", "b", "c"]) f.adapter.capture(command(id));
  const drained = send.drain();
  await settle();
  assert.deepEqual(send.posts.map((value) => value.body.clientMessageId), ["a"]);
  assert.equal(f.adapter.next(), undefined, "nothing else starts while one is sending");
  await assert.rejects(f.adapter.dispatch("b", async () => assert.fail("out of turn")));
  await sender(f.adapter, () => assert.fail("a second drain sends nothing")).drain();
  answers.get("a")!.resolve(receipt("a"));
  await settle();
  assert.deepEqual(send.posts.map((value) => value.body.clientMessageId), ["a", "b"]);
  answers.get("b")!.reject(new Error("offline"));
  await settle();
  assert.deepEqual(send.posts.map((value) => value.body.clientMessageId), ["a", "b", "c"], "a failure never holds back later messages");
  answers.get("c")!.resolve(receipt("c"));
  await drained;
  assert.equal(send.most(), 1);
  assert.deepEqual(phases(f.adapter), { a: "accepted", b: "failed", c: "accepted" });
  assert.deepEqual(order(f.adapter), ["a", "b", "c"]);
});

test("Retry of an older failed message posts the same command after the newer ones and its row moves to the end", async () => {
  const f = fixture();
  f.adapter.capture(command("a"));
  await assert.rejects(f.adapter.dispatch("a", async () => { throw new Error("offline"); }));
  const first = deferred<AdmissionReceipt>();
  const send = sender(f.adapter, (id) => id === "b" ? first.promise : Promise.resolve(receipt(id)));
  f.adapter.capture(command("b"));
  const drained = send.drain();
  await settle();
  f.adapter.capture(command("c"));
  assert.equal(f.adapter.retry("a"), true);
  assert.deepEqual(order(f.adapter), ["b", "c", "a"], "Retry moves the row to the end at once");
  assert.deepEqual(phases(f.adapter), { b: "sending", c: "preparing", a: "preparing" });
  assert.equal(f.adapter.next(), undefined, "the retried message waits for the one in flight");
  first.resolve(receipt("b"));
  await drained;
  assert.deepEqual(send.posts.map((value) => value.body.clientMessageId), ["b", "c", "a"]);
  assert.deepEqual(send.posts[2], command("a"), "the retry posts the saved command with the same clientMessageId");
  assert.deepEqual(phases(f.adapter), { b: "accepted", c: "accepted", a: "accepted" });
  assert.deepEqual(order(fixture(f.storage).adapter), ["b", "c", "a"], "the new order is saved");
});

test("a restart restores every unsent message as failed and keeps each saved command", async () => {
  const f = fixture();
  for (const id of ["a", "b"]) f.adapter.capture(command(id));
  void f.adapter.dispatch("a", () => new Promise<AdmissionReceipt>(() => {}));
  const reopened = fixture(f.storage).adapter;
  assert.deepEqual(order(reopened), ["a", "b"]);
  assert.deepEqual(phases(reopened), { a: "failed", b: "failed" });
  assert.ok(reopened.get().every((row) => row.delivery.retryable));
  assert.equal(reopened.next(), undefined, "nothing leaves on its own after a restart");
  assert.deepEqual(f.box.list(), [command("a"), command("b")]);
  f.storage.values.delete(f.box.key.replace("impo:outbox:", "impo:delivery:"));
  assert.deepEqual(order(fixture(f.storage).adapter), ["a", "b"], "the outbox alone restores both");
});

test("the single message an older version saved migrates into the queue and still sends once", async () => {
  const storage = new Storage();
  const box = new Outbox("alice", "main", storage);
  storage.setItem(box.key, JSON.stringify(command("old")));
  const adapter = new OutgoingCommands(box, "alice:main", storage);
  assert.deepEqual(order(adapter), ["old"]);
  assert.equal(adapter.get()[0].delivery.phase, "failed");
  assert.equal(adapter.getRecovery(), undefined);
  assert.deepEqual(JSON.parse(storage.getItem(box.key)!), [command("old")], "the old key now holds a list");
  adapter.capture(command("new"));
  assert.deepEqual(box.list().map((value) => value.body.clientMessageId), ["old", "new"]);
  const send = sender(adapter, async (id) => receipt(id));
  await send.drain();
  assert.deepEqual(send.posts.map((value) => value.body.clientMessageId), ["new"]);
  await adapter.dispatch("old", async (frozen) => { assert.deepEqual(frozen, command("old")); return receipt("old"); });
  assert.equal(storage.getItem(box.key), null);
});

test("the 51st unconfirmed message is refused; accepted messages do not count and Delete frees a place", async () => {
  const f = fixture();
  for (let index = 0; index < 50; index++) f.adapter.capture(command(`m${index}`));
  let consumed = false;
  assert.throws(() => f.adapter.capture(command("m50"), () => { consumed = true; }), { message: t("outbox.tooManyUnsentMessages") });
  assert.equal(consumed, false, "a refused send keeps the composer");
  assert.equal(f.box.list().length, 50);
  await f.adapter.dispatch("m0", async () => receipt("m0"));
  f.adapter.capture(command("m50"));
  await assert.rejects(f.adapter.dispatch("m1", async () => { throw new Error("offline"); }));
  assert.throws(() => f.adapter.capture(command("m51")));
  f.adapter.dismiss("m1");
  f.adapter.capture(command("m51"));
  assert.equal(f.adapter.get().filter((row) => row.delivery.phase !== "accepted").length, 50);
});

test("a message this conversation cannot send now is set aside as failed and the next one still leaves", async () => {
  const f = fixture();
  for (const id of ["a", "b"]) f.adapter.capture(command(id));
  f.adapter.setAside("a", "not_permitted");
  assert.deepEqual(phases(f.adapter), { a: "failed", b: "preparing" });
  assert.equal(f.adapter.next()?.delivery.clientId, "b");
});

test("Retry of a failed local row moves it to the end of the timeline; a failed row otherwise stays", () => {
  const list = new ChatTimeline<string>({ listed: () => true, clientId: (message) => message.clientMessageId });
  const send = (clientId: string, phase: "sending" | "sent" | "failed") => list.send({ clientId, phase, wantsReply: false, local: clientId });
  send("a", "sending");
  send("a", "failed");
  send("b", "sending");
  send("b", "sent");
  send("c", "sending");
  assert.deepEqual(list.entries.map((entry) => entry.key), ["a", "b", "c"]);
  send("a", "failed");
  assert.deepEqual(list.entries.map((entry) => entry.key), ["a", "b", "c"]);
  send("a", "sending");
  assert.deepEqual(list.entries.map((entry) => entry.key), ["b", "c", "a"]);
  send("a", "sent");
  assert.deepEqual(list.entries.map((entry) => entry.key), ["b", "c", "a"]);
});
