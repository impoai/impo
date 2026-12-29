import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { canCapture, nextToSend, queueActions, reduceQueue, unconfirmedLimit, type QueueAction, type QueueEntry } from "../src/api/outgoing-queue.ts";

const fixture = JSON.parse(readFileSync(new URL("../../contracts/outgoing-queue.v1.json", import.meta.url), "utf8"));
const only = (value: object, allowed: string[], where: string) => {
  for (const key of Object.keys(value)) assert.ok(allowed.includes(key), `${where}: unknown field ${key}`);
};
only(fixture, ["contract", "version", "description", "events", "cases"], "fixture");
assert.equal(fixture.contract, "impo-outgoing-queue/v1");
assert.equal(fixture.version, 1);
assert.deepEqual(Object.keys(fixture.events).sort(), [...queueActions].sort());
assert.equal(unconfirmedLimit, 50);
assert.equal(fixture.cases.length, 17);
assert.equal(new Set(fixture.cases.map((value: { id: string }) => value.id)).size, fixture.cases.length);

for (const value of fixture.cases) test(value.id, () => {
  only(value, ["id", "unconfirmedLimit", "entries", "actions", "expected"], value.id);
  only(value.expected, ["order", "phases", "next", "canSend", "lastCaptureRefused"], value.id);
  const limit: number = value.unconfirmedLimit ?? unconfirmedLimit;
  let entries: QueueEntry[] = value.entries.map((entry: QueueEntry) => {
    only(entry, ["clientId", "phase", "retryable"], value.id);
    assert.ok(["preparing", "sending", "failed", "accepted"].includes(entry.phase), `${value.id}: unknown phase ${entry.phase}`);
    return entry;
  });
  let lastCaptureRefused: boolean | undefined;
  for (const action of value.actions as QueueAction[]) {
    only(action, ["type", "clientId", "retryable"], value.id);
    assert.ok(queueActions.includes(action.type), `${value.id}: unknown event ${action.type}`);
    const result = reduceQueue(entries, action, limit);
    entries = result.entries;
    if (action.type === "capture") lastCaptureRefused = result.refused;
  }
  assert.deepEqual(entries.map((entry) => entry.clientId), value.expected.order);
  assert.deepEqual(Object.fromEntries(entries.map((entry) => [entry.clientId, entry.phase])), value.expected.phases);
  assert.equal(nextToSend(entries), value.expected.next);
  assert.equal(canCapture(entries, limit), value.expected.canSend);
  if ("lastCaptureRefused" in value.expected) assert.equal(lastCaptureRefused, value.expected.lastCaptureRefused);
});

test("an unknown queue event fails", () => {
  assert.throws(() => reduceQueue([], { type: "unknown" } as never));
});
