import assert from "node:assert/strict";
import test from "node:test";
import { scheduleInstant, scheduleWallTime } from "../src/schedule-time";

test("one-time triggers use the selected zone for both editing and saving", () => {
  assert.equal(scheduleInstant("2026-12-10T09:00", "Asia/Shanghai"), "2026-12-10T01:00:00.000Z");
  assert.equal(scheduleWallTime("2026-12-10T01:00:00.000Z", "Asia/Shanghai"), "2026-12-10T09:00");
  assert.equal(scheduleInstant("2026-12-10T09:00:07", "Asia/Kathmandu"), "2026-12-10T03:15:07.000Z");
  assert.equal(scheduleInstant("2026-02-30T09:00", "UTC"), undefined);
});

test("one-time triggers shift across a clock gap and use the first repeated hour", () => {
  assert.equal(scheduleInstant("2026-03-08T02:30", "America/New_York"), "2026-03-08T07:30:00.000Z");
  assert.equal(scheduleInstant("2026-11-01T01:30", "America/New_York"), "2026-11-01T05:30:00.000Z");
});
