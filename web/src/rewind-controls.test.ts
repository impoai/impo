import assert from "node:assert/strict";
import test from "node:test";
import { rewindClock, rewindShortcutAction } from "./rewind-controls";

test("the group list opens Start Rewind while idle and opens the local live controls while recording or ending", () => {
  assert.equal(rewindShortcutAction(undefined), "start");
  assert.equal(rewindShortcutAction("idle"), "start");
  assert.equal(rewindShortcutAction("starting"), "starting");
  assert.equal(rewindShortcutAction("recording"), "live");
  assert.equal(rewindShortcutAction("ending"), "live");
});

test("the shortcut and floating controls count down to the local planned end", () => {
  const end = "2026-12-05T05:00:00Z";
  const deadline = Date.parse(end);
  assert.equal(rewindClock({ plannedEndAt: end }, deadline - 3661_000), "1:01:01");
  assert.equal(rewindClock({ plannedEndAt: end }, deadline - 62_000), "1:02");
  assert.equal(rewindClock({ plannedEndAt: end }, deadline - 1), "0:01");
  assert.equal(rewindClock({ plannedEndAt: end }, deadline + 1500), "0:00");
});

test("the clock uses elapsed time when only the start time is present", () => {
  const startedAt = "2026-12-05T04:00:00Z";
  assert.equal(rewindClock({ startedAt }, Date.parse(startedAt) + 68_999), "1:08");
  assert.equal(rewindClock({}, 0), "0:00");
});
