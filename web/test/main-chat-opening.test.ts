import test from "node:test";
import assert from "node:assert/strict";
import { setupRows } from "../src/main-chat-opening";

test("the set-up rows follow what the account has connected and recorded", () => {
  assert.deepEqual(
    setupRows({ connectors: undefined, rewinds: undefined, canRecord: true }),
    [],
  );
  assert.deepEqual(
    setupRows({ connectors: [], rewinds: 0, canRecord: true }).map(
      (row) => row.title,
    ),
    ["Connect Gmail and Calendar", "Start a Rewind"],
  );
  assert.deepEqual(
    setupRows({
      connectors: [{ toolkit: "gmail", status: "connected" }],
      rewinds: 2,
      canRecord: true,
    }).map((row) => row.title),
    ["Connect your calendar"],
  );
  assert.deepEqual(
    setupRows({
      connectors: [
        { toolkit: "googlecalendar", status: "expired" },
        { toolkit: "gmail", status: "pending" },
      ],
      rewinds: 1,
      canRecord: true,
    }).map((row) => row.title),
    ["Connect Gmail"],
  );
  assert.deepEqual(
    setupRows({
      connectors: [
        { toolkit: "gmail", status: "connected" },
        { toolkit: "googlecalendar", status: "connected" },
      ],
      rewinds: 0,
      canRecord: true,
    }).map((row) => row.id),
    ["rewind"],
  );
  assert.deepEqual(
    setupRows({ connectors: undefined, rewinds: 0, canRecord: false }).map(
      (row) => row.title,
    ),
    ["Rewind with Impo on your phone"],
  );
});
