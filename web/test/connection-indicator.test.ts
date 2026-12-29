import assert from "node:assert/strict";
import test from "node:test";
import { connectionIndicator } from "../src/connection-indicator";

const base = { listVisible: false, main: true, history: true, disconnected: false, receiving: false, reconnecting: false };

test("the list owns the only connection indicator when the list and conversation share the window", () => {
  assert.equal(connectionIndicator({ ...base, listVisible: true, disconnected: true }), undefined);
  assert.equal(connectionIndicator({ ...base, listVisible: true, main: false, receiving: true }), undefined);
});

test("Main Chat uses the header with history and the pill while empty; a Task uses the pill", () => {
  assert.deepEqual(connectionIndicator({ ...base, disconnected: true, receiving: true }), { status: "offline", slot: "header" });
  assert.deepEqual(connectionIndicator({ ...base, history: false, disconnected: true }), { status: "offline", slot: "pill" });
  assert.deepEqual(connectionIndicator({ ...base, main: false, reconnecting: true }), { status: "reconnecting", slot: "pill" });
  assert.equal(connectionIndicator(base), undefined);
});
