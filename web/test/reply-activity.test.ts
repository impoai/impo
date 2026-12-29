import test from "node:test";
import assert from "node:assert/strict";
import { replyActivity } from "../src/reply-activity.ts";
import { StreamReducer } from "../src/api/stream.ts";
import type { Part } from "../src/api/types.ts";

const step = (
  kind: string,
  title: string,
  detail?: unknown,
  status = "in_progress",
): Part => ({
  type: "data-instant-step",
  id: title,
  data: {
    schemaVersion: 1,
    kind,
    title,
    detail,
    status,
    result: "Private tool output",
  },
});

test("legacy progress titles display tool names, commands and summaries", () => {
  const cases = [
    [
      "tool",
      "Use tool",
      "calendar.search_events",
      "Using calendar.search_events",
    ],
    [
      "command",
      "Run command",
      "\n npm test\nsecond command",
      "Running npm test",
    ],
    [
      "search",
      "Search the web",
      "quiet\n walking routes",
      "Searching the web: quiet walking routes",
    ],
    [
      "reasoning",
      "Thinking",
      "Checking available\n dates",
      "Checking available dates",
    ],
    ["note", "Update", "Comparing two options", "Comparing two options"],
  ];
  for (const [kind, title, detail, expected] of cases) {
    assert.equal(
      replyActivity({ text: "", parts: [step(kind, title, detail)] }),
      expected,
    );
  }
});

test("specific summaries win over details and raw results for every status", () => {
  for (const status of ["in_progress", "completed", "failed"]) {
    assert.equal(
      replyActivity({
        text: "",
        parts: [
          step(
            "tool",
            "Checking\n available dates",
            "Private arguments",
            status,
          ),
        ],
      }),
      "Checking available dates",
    );
  }
});

test("one latest active summary wins over earlier and later completed steps", () => {
  const parts = [
    step("tool", "Earlier step", undefined, "completed"),
    step("command", "Run command", "npm test"),
    step("tool", "Finished later", undefined, "completed"),
  ];
  assert.equal(replyActivity({ text: "", parts }), "Running npm test");
  assert.equal(parts.length, 3);
});

test("empty or malformed details keep the title and existing waiting fallbacks", () => {
  for (const detail of [undefined, null, " \n ", { private: "input" }]) {
    assert.equal(
      replyActivity({ text: "", parts: [step("tool", "Use tool", detail)] }),
      "Use tool",
    );
  }
  assert.equal(replyActivity({ text: "", parts: [] }), "Thinking…");
  assert.equal(replyActivity({ text: "Hello", parts: [] }), "Thinking…");
  assert.equal(replyActivity({ text: "", status: "waiting_device" }), "Waiting for your phone to read the requested data…");
  assert.equal(replyActivity({ text: "" }, "Reconnecting"), "Reconnecting");
  assert.equal(replyActivity({ text: "", parts: [step("command", "Run command", "npm test")] }, "Reconnecting"), "Running npm test");
  assert.equal(
    replyActivity({
      text: "",
      parts: [{ type: "data-instant-device-request" }],
    }),
    "Waiting for your phone to read the requested data…",
  );
});

test("stream updates replace the label without appending another activity", () => {
  const reducer = new StreamReducer();
  reducer.apply(JSON.stringify({ type: "start", messageId: "reply" }));
  reducer.apply(
    JSON.stringify({ ...step("command", "Run command"), id: "command" }),
  );
  assert.equal(replyActivity(reducer.state), "Run command");
  reducer.apply(
    JSON.stringify({
      ...step("command", "Run command", "npm test"),
      id: "command",
    }),
  );
  assert.equal(replyActivity(reducer.state), "Running npm test");
  assert.equal(reducer.state.parts.length, 1);
});
