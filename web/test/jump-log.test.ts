import assert from "node:assert/strict";
import test from "node:test";
import { JumpLog } from "../src/chat-message-list/jumpLog.ts";

const tops = (rows: Record<string, number>, following = true) => ({ following, tops: new Map(Object.entries(rows)) });

test("a row key that leaves and returns within 2 seconds is recorded, with the event that brought it back", () => {
  const log = new JumpLog();
  assert.deepEqual(log.changed(["a", "b"], "open", 0), []);
  assert.deepEqual(log.changed(["a"], "read", 100), []);
  assert.deepEqual(log.changed(["a", "b"], "stream", 600), [{ at: 600, reason: "stream", kind: "returned", key: "b" }]);
  assert.deepEqual(log.changed(["a", "b", "c"], "send", 700), [], "a new row is not a return");
  log.changed(["a", "b"], "send", 800);
  assert.deepEqual(log.changed(["a", "b", "c"], "read", 3000), [], "a row that returns later is not a jump");
  assert.equal(log.records.length, 1);
});

test("a visible row that moves down while the list follows the bottom is recorded; rows that move up are not", () => {
  const log = new JumpLog();
  assert.deepEqual(log.moved(tops({ a: 100, b: 200 }), tops({ a: 60, b: 160, c: 260 }), "send", 0), []);
  assert.deepEqual(log.moved(tops({ a: 60, b: 160, c: 260 }), tops({ a: 104, b: 204 }), "settle", 10), [
    { at: 10, reason: "settle", kind: "down", key: "a", by: 44 },
    { at: 10, reason: "settle", kind: "down", key: "b", by: 44 },
  ]);
  assert.deepEqual(log.moved(tops({ a: 100 }, false), tops({ a: 300 }, false), "older", 20), [], "not following: older rows load above");
  assert.deepEqual(log.moved(tops({ a: 100 }), tops({ a: 100.6 }), "stream", 30), [], "under one pixel is rounding");
});

test("the log keeps the last 50 records", () => {
  const log = new JumpLog();
  for (let index = 0; index < 60; index++) log.moved(tops({ a: 0 }), tops({ a: 10 }), `e${index}`, index);
  assert.equal(log.records.length, 50);
  assert.equal(log.records[0].reason, "e10");
});
