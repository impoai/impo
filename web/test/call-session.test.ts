import test from "node:test";
import assert from "node:assert/strict";
import { callLabel, callSession, callTranscriptLine } from "../src/call-session.ts";
import { endedLabel } from "../src/live-session.ts";
import type { Message } from "../src/api/types.ts";

const message = (patch: Partial<Message>): Message => ({
  id: "m", role: "user", sequence: 1, text: "", status: "completed", createdAt: "2026-10-25T10:00:00Z", ...patch,
});
const data = { startedAt: "2026-10-25T10:00:00Z", endedAt: "2026-10-25T10:04:20Z",
  transcript: [{ who: "person", text: "Hi" }, { who: "agent", text: "Hello" }, { who: "gadget", text: "x" }, { who: "person" }] };

test("a Call part on a user message becomes a session with the valid lines", () => {
  const call = callSession(message({ parts: [{ type: "data-impo-call", data }] }));
  assert.deepEqual(call, { startedAt: data.startedAt, endedAt: data.endedAt,
    transcript: [{ who: "person", text: "Hi" }, { who: "agent", text: "Hello" }] });
  assert.equal(callLabel(call!.startedAt, call!.endedAt), "Call · 4 min");
  assert.equal(callTranscriptLine(call!.transcript[1], "Mo"), "Mo: Hello");
  assert.equal(callTranscriptLine(call!.transcript[0], "Mo"), "You: Hi");
});

test("malformed parts, assistant messages and other parts are not Calls", () => {
  assert.equal(callSession(message({ role: "assistant", parts: [{ type: "data-impo-call", data }] })), undefined);
  assert.equal(callSession(message({ parts: [{ type: "data-impo-call", data: { ...data, endedAt: 1 } }] })), undefined);
  assert.equal(callSession(message({ parts: [{ type: "data-impo-gadget", data }] })), undefined);
  assert.equal(callSession(message({})), undefined);
});

test("a lost Call brain reads as Calls being unavailable", () => {
  assert.equal(endedLabel("brain_lost", true), "Calls are unavailable right now");
  assert.equal(endedLabel("brain_lost"), "Live is unavailable right now");
});
