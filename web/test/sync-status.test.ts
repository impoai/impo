import assert from "node:assert/strict";
import test from "node:test";
import { catchUpNoticeTiming, isCatchUpSync } from "../src/sync-status";

test("only catch-up syncs show the delayed notice and keep it visible for one second", () => {
  assert.equal(isCatchUpSync(0, undefined, false), true);
  assert.equal(isCatchUpSync(1, 0, true), true);
  assert.equal(isCatchUpSync(299_999, 0, false), false);
  assert.equal(isCatchUpSync(300_000, 0, false), true);
  assert.deepEqual(catchUpNoticeTiming(599, 0), { visible: false, delay: 1 });
  assert.deepEqual(catchUpNoticeTiming(599), { visible: false });
  assert.deepEqual(catchUpNoticeTiming(600, 0), { visible: true });
  assert.deepEqual(catchUpNoticeTiming(1_599, undefined, 600), { visible: true, delay: 1 });
  assert.deepEqual(catchUpNoticeTiming(1_600, undefined, 600), { visible: false });
  assert.deepEqual(catchUpNoticeTiming(5_000, 0, 600), { visible: true });
  assert.deepEqual(catchUpNoticeTiming(5_000, undefined, 600), { visible: false });
});
