import assert from "node:assert/strict";
import test from "node:test";
import { OutgoingCommands, waitsForAuthorization } from "../src/api/outgoing-commands.ts";
import { chatDeliveryClient, chatOutgoingCommands } from "../src/api/chat-delivery.ts";
import { ApiError, ImpoClient } from "../src/api/client.ts";
import { keepOutgoingUploads, outgoingUpload } from "../src/api/download-cache.ts";
import { Outbox, outgoingStorage, type PendingCommand, type StorageLike } from "../src/api/outbox.ts";
import { projectDelivery } from "../src/api/outgoing-delivery.ts";
class Storage implements StorageLike {
  values = new Map<string, string>();
  fail = false;
  failRemove = false;
  unreadable = new Set<string>();
  getItem(key: string) { if (this.unreadable.has(key)) throw new Error("storage read unavailable"); return this.values.get(key) ?? null; }
  setItem(key: string, value: string) { if (this.fail) throw new Error("quota"); this.values.set(key, value); }
  removeItem(key: string) { if (this.failRemove) throw new Error("cleanup unavailable"); this.values.delete(key); }
}
const command = (id = "intent"): PendingCommand => ({ path: "/conversation/messages", createdAt: "2026-11-27T10:00:00Z",
  body: { clientMessageId: id, text: "Hello", attachmentIds: ["file"], clientContext: { currentDate: "original" }, steer: true, deviceId: "original-device" },
  parts: [{ type: "data-instant-file", data: { schemaVersion: 1, fileId: "upload_file", name: "report.pdf", mediaType: "application/pdf", sizeBytes: 42 } }] });
function fixture(storage = new Storage(), lane = "main") {
  const box = new Outbox("alice", lane, storage);
  return { storage, box, adapter: new OutgoingCommands(box, `alice:${lane}`, storage) };
}
function deferred<T>() { let resolve!: (value: T) => void, reject!: (error: Error) => void;
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; }
const receipt = { messageId: "canonical", submissionId: "run" };
test("capture publishes files before transport; persistence observation cannot clear signal recovery", async () => {
  const f = fixture(), response = deferred<typeof receipt>(), original = command();
  f.adapter.capture(original);
  assert.equal(f.adapter.get()[0].delivery.phase, "preparing");
  let sent: PendingCommand | undefined;
  const request = f.adapter.dispatch("intent", async (body) => { sent = body; return response.promise; });
  assert.equal(f.adapter.get()[0].delivery.phase, "sending");
  assert.equal(f.adapter.get()[0].command.parts?.length, 1);
  await Promise.resolve();
  f.adapter.observe([{ id: "canonical", clientMessageId: "intent", role: "user", text: "Hello", sequence: 41, status: "completed", createdAt: "server" }]);
  assert.equal(f.adapter.get()[0].delivery.phase, "sending");
  response.reject(new Error("DB committed, Temporal signal failed"));
  await assert.rejects(request);
  const failed = f.adapter.get()[0];
  assert.equal(failed.delivery.phase, "failed");
  assert.equal(failed.delivery.serverMessageId, "canonical");
  assert.deepEqual(f.box.read(), original);
  assert.equal(projectDelivery("alice:main", failed.delivery, [{ scope: "alice:main", id: "canonical", role: "user", clientId: "intent" }]).localVisible, false);
  await f.adapter.dispatch("intent", async (body) => { assert.deepEqual(body, sent); return receipt; });
  assert.equal(f.adapter.get()[0].delivery.phase, "accepted");
  assert.equal(f.box.read(), null);
});
test("double retry shares one transport and acceptance never reposts after a run failure", async () => {
  const f = fixture(), response = deferred<typeof receipt>(); let calls = 0;
  f.adapter.capture(command());
  const transport = async () => { calls++; return response.promise; };
  const first = f.adapter.dispatch("intent", transport), duplicate = f.adapter.dispatch("intent", transport);
  assert.equal(first, duplicate);
  response.resolve(receipt); await first;
  await f.adapter.dispatch("intent", transport);
  assert.equal(calls, 1);
});
test("a pending upload can finish and send once in its original Group after reopening the chat", async () => {
  const storage = new Storage();
  const requests: { owner: string | null; path: string; body: unknown }[] = [];
  const uploading = deferred<void>();
  const put = deferred<void>();
  const receipt = { messageId: "group-message", sequence: 4, text: "Hello" };
  const account = new ImpoClient("alice", async () => "token", async (url, options) => {
    const path = String(url);
    requests.push({ owner: new Headers(options?.headers).get("Impo-Owner"), path, body: JSON.parse(String(options?.body)) });
    if (path.endsWith("/complete")) {
      uploading.resolve();
      await put.promise;
    }
    return Response.json(path.endsWith("/complete") ? {} : receipt);
  });
  const view = account.forOwner("original");
  const api = chatDeliveryClient(account, view.owner);
  const commands = chatOutgoingCommands(account, view.owner, "main", storage);
  const input = { ...command(), path: "/family/main-chat/messages" };
  commands.capture(input);
  const sending = commands.dispatch("intent", async (snapshot) => {
    await api.mutate("/attachments/file/complete", {});
    return api.mutate<typeof receipt>(snapshot.path, snapshot.body);
  });
  await uploading.promise;
  view.close();
  assert.deepEqual(chatOutgoingCommands(account, "other", "main", storage).get(), []);
  const returned = chatOutgoingCommands(account, "original", "main", storage);
  assert.equal(returned.get()[0].delivery.phase, "sending");
  assert.equal(returned.outbox.read()?.body.clientMessageId, "intent");
  assert.equal(returned.dispatch("intent", async () => assert.fail("duplicate dispatch")), sending);
  const phases: string[] = [];
  const unsubscribe = returned.subscribe(() => phases.push(returned.get()[0].delivery.phase));
  put.resolve();
  assert.deepEqual(await sending, receipt);
  unsubscribe();
  assert.deepEqual(phases, ["accepted"]);
  assert.equal(returned.outbox.read(), null);
  assert.deepEqual(requests, [
    { owner: "original", path: "/api/v1/attachments/file/complete", body: {} },
    { owner: "original", path: "/api/v1/family/main-chat/messages", body: input.body },
  ]);
  account.close();
  assert.equal(api.controller.signal.aborted, true);
});
test("a known recovery keeps an unattempted command queued and restores an uncertain attempt for manual retry", async () => {
  const f = fixture();
  const input = { ...command(), awaitingAuthorization: true };
  f.adapter.capture(input);
  const reopened = fixture(f.storage).adapter;
  assert.equal(waitsForAuthorization(reopened.get()[0]), true);
  const response = deferred<typeof receipt>();
  const sending = reopened.dispatch("intent", async (body) => {
    assert.deepEqual(body, input);
    return response.promise;
  });
  const uncertain = fixture(f.storage).adapter.get()[0];
  assert.equal(waitsForAuthorization(uncertain), false);
  assert.equal(uncertain.delivery.phase, "failed");
  assert.equal(uncertain.delivery.retryable, true);
  response.resolve(receipt);
  await sending;
});
test("definitive refusals suppress Retry and transient API failures keep it", async () => {
  for (const [status, code, retryable, expected] of [
    [422, "empty_transcript", false, false], [409, "idempotency_conflict", false, false],
    [401, "unauthorized", false, true], [429, "throttled", false, true], [503, "unavailable", true, true],
  ] as const) {
    const f = fixture();
    f.adapter.capture(command());
    await assert.rejects(f.adapter.dispatch("intent", async () => { throw new ApiError("failed", status, code, retryable); }));
    const [row] = f.adapter.get();
    assert.equal(row.delivery.retryable, expected);
    assert.equal(row.delivery.failureCode, expected ? "admission_unconfirmed" : code);
  }
});
test("in-flight attachment bytes stay with the pending scope and are released after durable admission", async (context) => {
  const files = new Map<string, Response>();
  const cache = {
    async put(url: string, response: Response) { files.set(url, response); },
    async match(url: string) { return files.get(url)?.clone(); },
    async delete(url: string) { return files.delete(url); },
  };
  const original = Object.getOwnPropertyDescriptor(globalThis, "caches");
  Object.defineProperty(globalThis, "caches", { configurable: true, value: { open: async () => cache } });
  context.after(() => {
    if (original) Object.defineProperty(globalThis, "caches", original);
    else Reflect.deleteProperty(globalThis, "caches");
  });
  const f = fixture();
  const file = new File(["draft"], "report.txt", { type: "text/plain" });
  const pendingUploads = [{ id: "file", previewId: "preview", name: file.name, mediaType: file.type, size: file.size }];
  const input = { ...command(), pendingUploads };
  await keepOutgoingUploads("alice", f.box.key, "intent", [{ id: "file", file }], new AbortController().signal);
  f.adapter.capture(input);
  assert.equal(await outgoingUpload("bob", "file"), undefined);
  assert.equal(await (await outgoingUpload("alice", "file", file.size))?.text(), "draft");
  const reopened = fixture(f.storage).adapter;
  assert.deepEqual(reopened.get()[0].command.pendingUploads, pendingUploads);
  await reopened.dispatch("intent", async ({ body }) => { assert.deepEqual(body, command().body); return receipt; });
  assert.equal(f.box.read(), null);
  await new Promise<void>((resolve) => setImmediate(resolve));
  assert.equal(await outgoingUpload("alice", "file"), undefined);
});
test("reopen restores an explicit same-command retry without transport or text deduplication", async () => {
  const f = fixture(); f.adapter.capture(command());
  await assert.rejects(f.adapter.dispatch("intent", async () => { throw new Error("offline"); }));
  const reopened = fixture(f.storage).adapter;
  assert.equal(reopened.get()[0].delivery.phase, "failed");
  assert.deepEqual(reopened.get()[0].command, command());
  reopened.observe([{ id: "other", clientMessageId: "another-intent", role: "user", text: "Hello", sequence: 1, status: "completed", createdAt: "server" }]);
  assert.equal(reopened.get()[0].delivery.serverMessageId, null);
  await reopened.dispatch("intent", async (body) => { assert.deepEqual(body, command()); return receipt; });
});
test("creation persists its receipt before target handoff and retains descriptors through history lag", async () => {
  const f = fixture(new Storage(), "new"), initial = { ...command(), path: "/tasks" };
  f.adapter.capture(initial);
  const created = { ...receipt, taskId: "task", conversationId: "conversation" };
  await f.adapter.dispatch("intent", async () => created);
  const row = f.adapter.get()[0];
  const target = fixture(f.storage, "task"); target.adapter.adopt(row);
  assert.deepEqual(fixture(f.storage, "task").adapter.get()[0].command.receipt, created);
  assert.equal(target.adapter.get()[0].command.parts?.length, 1);
  assert.throws(() => fixture(f.storage, "other-task").adapter.adopt(row));
  f.adapter.capture({ ...command("next-intent"), path: "/tasks" });
  assert.deepEqual(f.adapter.get().map((value) => value.delivery.clientId), ["next-intent"]);
  assert.deepEqual(fixture(f.storage, "new").adapter.get().map((value) => value.delivery.clientId), ["next-intent"]);
});
test("local persistence failure keeps capture unconsumed and creates no transport work", () => {
  const f = fixture(); let consumed = false; f.storage.fail = true;
  assert.throws(() => { f.adapter.capture(command()); consumed = true; });
  assert.equal(consumed, false); assert.deepEqual(f.adapter.get(), []); assert.equal(f.box.read(), null);
});
test("dismissal removes only local recovery and a late callback cannot recreate it", async () => {
  const f = fixture(); f.adapter.capture(command());
  await assert.rejects(f.adapter.dispatch("intent", async () => { throw new Error("offline"); }));
  f.adapter.dismiss("intent");
  assert.deepEqual(f.adapter.get(), []); assert.equal(f.box.read(), null);
  await assert.rejects(f.adapter.dispatch("intent", async () => receipt));
});

test("capture snapshots immutable input and rolls back when consuming the saved editor fails", () => {
  const f = fixture(), input = command();
  assert.throws(() => f.adapter.capture(input, () => { throw new Error("draft storage unavailable"); }));
  assert.deepEqual(f.adapter.get(), []); assert.equal(f.box.read(), null);
  f.adapter.capture(input); input.body.text = "Later edit";
  (input.body.clientContext as { currentDate: string }).currentDate = "Later time";
  (input.body.attachmentIds as string[]).push("later-file");
  (input.parts![0].data as { name: string }).name = "Later name";
  assert.equal(f.adapter.get()[0].command.body.text, "Hello");
  assert.equal((f.adapter.get()[0].command.body.clientContext as { currentDate: string }).currentDate, "original");
  assert.deepEqual(f.adapter.get()[0].command.body.attachmentIds, ["file"]);
  assert.equal((f.adapter.get()[0].command.parts![0].data as { name: string }).name, "report.pdf");
  assert.throws(() => { f.adapter.get()[0].command.body.text = "Mutation through returned row"; });
});
test("account cancellation fences a late admission response and cannot recreate cleared local data", async () => {
  const storage = new Storage(), box = new Outbox("alice", "main", storage), lifetime = new AbortController();
  const adapter = new OutgoingCommands(box, "alice:main", storage, lifetime.signal), response = deferred<typeof receipt>();
  adapter.capture(command());
  const work = adapter.dispatch("intent", async () => response.promise);
  await Promise.resolve(); lifetime.abort(); storage.values.clear(); response.resolve(receipt);
  await assert.rejects(work); assert.equal(storage.values.size, 0);
});
test("an attempt-state storage failure retains an explicit retry and never calls transport", async () => {
  const f = fixture(); f.adapter.capture(command()); f.storage.fail = true;
  let calls = 0;
  await assert.rejects(f.adapter.dispatch("intent", async () => { calls++; return receipt; }));
  assert.equal(calls, 0); assert.equal(f.adapter.get()[0].delivery.phase, "failed");
  assert.equal(f.adapter.get()[0].delivery.retryable, true); assert.deepEqual(f.box.read(), command());
  f.storage.fail = false;
  await f.adapter.dispatch("intent", async () => receipt);
  assert.equal(f.adapter.get()[0].delivery.phase, "accepted");
});
test("accepted descriptors survive partially hydrated canonical history", async () => {
  const f = fixture(), input = command();
  input.parts = [...input.parts!, { type: "data-instant-file", data: { schemaVersion: 1, fileId: "second_file", name: "photo.jpg", mediaType: "image/jpeg", sizeBytes: 5 } }];
  f.adapter.capture(input); await f.adapter.dispatch("intent", async () => receipt);
  const canonical = { id: "canonical", clientMessageId: "intent", role: "user", text: "Hello", sequence: 41, status: "completed", createdAt: "server" };
  f.adapter.observe([{ ...canonical, parts: input.parts.slice(0, 1) }]);
  assert.equal(f.adapter.get()[0].command.parts?.length, 2);
  f.adapter.observe([{ ...canonical, parts: input.parts }]);
  assert.deepEqual(f.adapter.get(), []);
});
for (const failure of ["receipt storage", "outbox cleanup"]) test(`known admission survives ${failure} failure and still returns its receipt`, async () => {
  const f = fixture(); f.adapter.capture(command()); let posts = 0;
  const accepted = await f.adapter.dispatch("intent", async () => {
    posts++;
    if (failure === "receipt storage") f.storage.fail = true; else f.storage.failRemove = true;
    return receipt;
  });
  assert.deepEqual(accepted, receipt); assert.equal(f.adapter.get()[0].delivery.phase, "accepted");
  assert.deepEqual(f.box.read(), command());
  const reopened = fixture(f.storage).adapter;
  assert.equal(reopened.get()[0].delivery.phase, "accepted");
  await reopened.dispatch("intent", async () => { posts++; return receipt; });
  assert.equal(posts, 1);
  f.storage.fail = false; f.storage.failRemove = false;
  await reopened.dispatch("intent", async () => { posts++; return receipt; });
  assert.equal(f.box.read(), null); assert.equal(posts, 1);
  reopened.observe([{ id: "canonical", clientMessageId: "intent", role: "user", text: "Hello", sequence: 41, status: "completed", createdAt: "server", parts: command().parts }]);
  assert.deepEqual(reopened.get(), []); assert.deepEqual(fixture(f.storage).adapter.get(), []);
});
test("creation target keeps the accepted preview in the current account lifetime when storage is unavailable", async () => {
  const f = fixture(new Storage(), "new"); f.adapter.capture({ ...command(), path: "/tasks" });
  const created = { ...receipt, taskId: "task", conversationId: "conversation" };
  assert.deepEqual(await f.adapter.dispatch("intent", async () => { f.storage.fail = true; return created; }), created);
  const target = fixture(f.storage, "task"); target.adapter.adopt(f.adapter.get()[0]);
  const mountedTarget = fixture(f.storage, "task").adapter;
  assert.equal(mountedTarget.get()[0].delivery.phase, "accepted");
  assert.equal(mountedTarget.get()[0].command.parts?.length, 1);
  assert.deepEqual(mountedTarget.get()[0].command.receipt, created);
});
test("unparseable delivery storage preserves a valid uncertain command and normal history until explicit same-ID recovery", async () => {
  const f = fixture(); f.adapter.capture(command());
  const key = f.box.key.replace("impo:outbox:", "impo:delivery:");
  f.storage.values.set(key, "[truncated");
  const reopened = fixture(f.storage).adapter;
  assert.match(reopened.getRecovery()!, /original data is kept/);
  assert.equal(reopened.get()[0].delivery.phase, "failed");
  const canonical = { id: "canonical", clientMessageId: "intent", role: "user", text: "Hello", sequence: 41, status: "completed", createdAt: "server" };
  const history = [canonical]; reopened.observe(history);
  assert.equal(history.length, 1); assert.equal(reopened.get()[0].delivery.serverMessageId, "canonical");
  assert.equal(f.storage.values.get(key), "[truncated"); assert.deepEqual(f.box.read(), command());
  assert.throws(() => reopened.capture(command("replacement")));
  let posts = 0;
  await reopened.dispatch("intent", async (saved) => { posts++; assert.deepEqual(saved, command()); return receipt; });
  assert.equal(posts, 1); assert.equal(reopened.get()[0].delivery.phase, "accepted");
  assert.equal(f.storage.values.get(key), "[truncated"); assert.deepEqual(f.box.read(), command());
  f.storage.values.set(key, "[]"); reopened.reload();
  assert.equal(reopened.getRecovery(), undefined); assert.equal(posts, 1);
  assert.equal(reopened.get()[0].delivery.phase, "accepted"); assert.equal(f.box.read(), null);
});
test("a malformed delivery row cannot hide valid neighbors and is preserved when canonical rows are pruned", () => {
  const f = fixture(); f.adapter.capture(command());
  const captured = f.adapter.get()[0], bad = { command: { body: { clientMessageId: "uncertain-opaque" } }, delivery: null };
  const accepted = { command: { ...captured.command, receipt }, delivery: { ...captured.delivery, phase: "accepted", receiptKey: "run", serverMessageId: "canonical" } };
  const other = { command: command("other"), delivery: { ...captured.delivery, clientId: "other" } };
  const key = f.box.key.replace("impo:outbox:", "impo:delivery:");
  f.storage.values.set(key, JSON.stringify([accepted, bad, null, other]));
  const reopened = fixture(f.storage).adapter;
  assert.deepEqual(reopened.get().map((row) => row.delivery.clientId), ["intent", "other"]);
  assert.ok(reopened.getRecovery()); assert.throws(() => reopened.capture(command("new")));
  reopened.observe([{ id: "canonical", clientMessageId: "intent", role: "user", text: "Hello", sequence: 41, status: "completed", createdAt: "server", parts: command().parts }]);
  assert.deepEqual(reopened.get().map((row) => row.delivery.clientId), ["other"]);
  const stored = JSON.parse(f.storage.values.get(key)!);
  assert.ok(stored.some((value: unknown) => JSON.stringify(value) === JSON.stringify(bad)));
  assert.ok(stored.includes(null)); assert.ok(stored.some((value: { command?: PendingCommand }) => value?.command?.body?.clientMessageId === "other"));
});
test("unreadable delivery and outbox keys do not throw during restore or replace the saved identity", () => {
  const f = fixture(); f.adapter.capture(command());
  const key = f.box.key.replace("impo:outbox:", "impo:delivery:"), original = new Map(f.storage.values);
  f.storage.unreadable.add(key); f.storage.unreadable.add(f.box.key);
  f.adapter.reload();
  assert.equal(f.adapter.get()[0].delivery.clientId, "intent"); assert.equal(f.adapter.get()[0].delivery.phase, "failed");
  const reopened = fixture(f.storage).adapter;
  assert.deepEqual(reopened.get(), []); assert.ok(reopened.getRecovery()); assert.equal(reopened.next(), undefined);
  assert.throws(() => reopened.capture(command("replacement"))); assert.deepEqual(f.storage.values, original);
  f.storage.unreadable.clear(); reopened.reload();
  assert.equal(reopened.getRecovery(), undefined); assert.deepEqual(f.box.list().map((value) => value.body.clientMessageId), ["intent"]);
  assert.equal(reopened.get()[0].delivery.phase, "failed"); assert.deepEqual(f.storage.values, original);
});
test("an unreadable uncertain outbox is kept while valid delivery rows and history remain usable", async () => {
  const f = fixture(); f.adapter.capture(command()); f.storage.values.set(f.box.key, "{broken");
  const reopened = fixture(f.storage).adapter;
  assert.equal(reopened.get()[0].delivery.clientId, "intent"); assert.ok(reopened.getRecovery());
  await reopened.dispatch("intent", async (saved) => { assert.deepEqual(saved, command()); return receipt; });
  assert.equal(reopened.get()[0].delivery.phase, "accepted"); assert.equal(f.storage.values.get(f.box.key), "{broken");
  assert.throws(() => reopened.capture(command("replacement")));
});
test("malformed saved text and presentation cannot crash restoration or overwrite the original bytes", () => {
  const f = fixture(), key = f.box.key.replace("impo:outbox:", "impo:delivery:");
  const badCommand = { ...command(), body: { ...command().body, text: { toString: 1 } } };
  const raw = JSON.stringify(badCommand); f.storage.values.set(f.box.key, raw);
  f.storage.values.set(key, JSON.stringify([{ command: command("valid"), delivery: { scope: "alice:main", clientId: "valid", text: "Hello", phase: "failed", attempt: 0, receiptKey: null, serverMessageId: null, failureCode: "unconfirmed", retryable: true } },
    { command: { ...command("bad-parts"), parts: [{ type: "data-impo-products", data: {} }] }, delivery: {} }]));
  const reopened = fixture(f.storage).adapter;
  assert.deepEqual(reopened.get().map((row) => row.delivery.clientId), ["valid"]);
  assert.ok(reopened.getRecovery()); assert.throws(() => reopened.capture(command("replacement")));
  assert.equal(f.storage.values.get(f.box.key), raw);
});
test("a browser that denies access to localStorage still gets a recoverable outgoing adapter", () => {
  const original = Object.getOwnPropertyDescriptor(globalThis, "window");
  const denied = Object.defineProperty({}, "localStorage", { get() { throw new Error("Storage access denied"); } });
  Object.defineProperty(globalThis, "window", { configurable: true, value: denied });
  try {
    const storage = outgoingStorage(), box = new Outbox("alice", "main", storage);
    const adapter = new OutgoingCommands(box, "alice:main", storage);
    assert.ok(adapter.getRecovery()); assert.deepEqual(adapter.get(), []);
    assert.throws(() => adapter.capture(command()));
  } finally {
    if (original) Object.defineProperty(globalThis, "window", original); else Reflect.deleteProperty(globalThis, "window");
  }
});

test("a saved admission receipt dominates stale delivery phase and cannot be resent on reload", async () => {
  const f = fixture(); f.adapter.capture(command());
  const row = f.adapter.get()[0], key = f.box.key.replace("impo:outbox:", "impo:delivery:");
  f.storage.values.set(key, JSON.stringify([{ ...row, command: { ...row.command, receipt } }]));
  const reopened = fixture(f.storage).adapter;
  assert.equal(reopened.get()[0].delivery.phase, "accepted"); assert.equal(f.box.read(), null);
  let posts = 0;
  assert.deepEqual(await reopened.dispatch("intent", async () => { posts++; return receipt; }), receipt);
  assert.equal(posts, 0);
});
