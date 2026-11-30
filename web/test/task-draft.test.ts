import assert from "node:assert/strict";
import test from "node:test";
import { taskDraftPath, taskDraftSource, taskDraftKey } from "../src/task-draft";
import { Outbox } from "../src/api/outbox";

test("a Today draft retains its source and exact first command across reload", () => {
  const source = { briefId: "11111111-1111-4111-8111-111111111111", cardId: "a".repeat(24) };
  const restored = taskDraftSource(taskDraftPath(source).split("?")[1]);
  assert.deepEqual(restored, source);
  assert.notEqual(taskDraftKey(source), taskDraftKey());
  const values = new Map<string, string>();
  const storage = { getItem: (key: string) => values.get(key) ?? null, setItem: (key: string, value: string) => { values.set(key, value); }, removeItem: (key: string) => { values.delete(key); } };
  const box = new Outbox("alice", taskDraftKey(source), storage);
  assert.equal(box.read(), null);
  const command = { path: "/tasks", body: { clientMessageId: "stable", text: "Edited draft", feedSource: source }, createdAt: "2026-10-26T10:00:00Z" };
  box.save(command);
  assert.deepEqual(new Outbox("alice", taskDraftKey(restored), storage).read(), command);
  assert.equal(new Outbox("bob", taskDraftKey(source), storage).read(), null);
  assert.equal(new Outbox("alice", taskDraftKey(), storage).read(), null);
});
test("malformed draft source is never sent", () => {
  for (const search of ["", "brief=invalid&item=invalid", "brief=11111111-1111-4111-8111-111111111111"]) assert.equal(taskDraftSource(search), undefined);
});
