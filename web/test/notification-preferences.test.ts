import test from "node:test";
import assert from "node:assert/strict";
import { remainingPreferences } from "../src/notification-preferences.ts";

test("a notification write acknowledges only the category values it sent", () => {
  assert.deepEqual(
    remainingPreferences({ chat: false, tasks: false }, { chat: true, tasks: false, brief: false }),
    { chat: true, brief: false },
  );
});
