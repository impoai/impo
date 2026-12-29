import assert from "node:assert/strict";
import test from "node:test";
import { endedLabel, initialLiveState, liveReducer, liveSocketURL, reconnectDelay, runningTools } from "../src/live-session.ts";

const fold = (messages: Record<string, unknown>[]) => messages.reduce(liveReducer, initialLiveState);

test("a snapshot seeds the screen; turns build the transcript in order", () => {
  let state = fold([
    { type: "snapshot", live: { by: "gadget", started_at: 5 }, name: "Desk Buddy", phase: "listening", readings: { battery: 40 }, transcript: [{ at: 1, who: "live", text: "Hello" }], tools: [], mic: false, max_ms: 1000 },
  ]);
  assert.equal(state.name, "Desk Buddy");
  assert.equal(state.by, "gadget");
  assert.equal(state.phase, "listening");
  assert.equal(state.maxMs, 1000);
  assert.equal(state.mic, "free");
  state = fold([
    { type: "heard", text: "How much " }, { type: "heard", text: "battery?" },
    { type: "phase", phase: "thinking" },
    { type: "said", text: "About " }, { type: "said", text: "forty percent." },
    { type: "turn" },
  ]);
  assert.deepEqual(state.transcript.map((e) => [e.who, e.text]), [["you", "How much battery?"], ["live", "About forty percent."]]);
  assert.equal(state.heard, "");
  assert.equal(state.said, "");
  assert.equal(state.phase, "listening");
});

test("an interruption keeps what was said, marked as cut off", () => {
  const state = fold([{ type: "said", text: "Let me tell you about" }, { type: "interrupted" }, { type: "turn" }]);
  assert.deepEqual(state.transcript.map((e) => e.text), ["Let me tell you about …"]);
});

test("tool cards update in place; an agent result joins the transcript", () => {
  const state = fold([
    { type: "tool", id: "a", lane: "gadget", name: "led.set", args: { color: "red" }, state: "running" },
    { type: "tool", id: "b", lane: "agent", name: "execute", args: { task: "remind me" }, state: "running" },
    { type: "tool", id: "b", lane: "agent", name: "execute", state: "running", text: "Adding" },
    { type: "tool", id: "a", lane: "gadget", name: "led.set", state: "done", text: "{\"color\":\"red\"}", ms: 12 },
    { type: "tool", id: "b", lane: "agent", name: "execute", state: "done", text: "Added to your calendar.", ms: 4000 },
  ]);
  assert.equal(state.tools.length, 2);
  assert.deepEqual(state.tools.map((t) => [t.id, t.state]), [["a", "done"], ["b", "done"]]);
  assert.deepEqual(state.tools[1].args, { task: "remind me" }, "later updates keep the arguments");
  assert.deepEqual(state.transcript.map((e) => [e.who, e.text]), [["agent", "Added to your calendar."]]);
  assert.deepEqual(runningTools(state, "agent"), []);
  const running = fold([{ type: "tool", id: "c", lane: "agent", name: "execute", state: "running" }]);
  assert.equal(runningTools(running, "agent").length, 1);
});

test("readings, events, the microphone and the end", () => {
  const state = fold([
    { type: "stream", name: "battery", value: 19 },
    { type: "event", name: "battery_low", data: { battery: 19 } },
    { type: "event", name: "button_pressed", data: {} },
    { type: "mic", yours: true, free: false },
    { type: "latency", ms: 812 },
    { type: "typed", text: "bye" },
    { type: "live", on: false, reason: "voice" },
    { type: "phase", phase: "listening" },
  ]);
  assert.deepEqual(state.readings, { battery: 19 });
  assert.deepEqual(state.transcript.map((e) => [e.who, e.text]), [["gadget", "battery_low {\"battery\":19}"], ["gadget", "button_pressed"], ["you", "bye"]]);
  assert.equal(state.mic, "mine");
  assert.equal(state.latencyMs, 812);
  assert.equal(state.phase, "ended", "nothing reopens an ended Live");
  assert.equal(state.endedReason, "voice");
  assert.equal(liveReducer(state, { type: "mic", yours: false, free: false }).mic, "taken");
  assert.equal(liveReducer(state, { type: "live", on: false, reason: "app" }).endedReason, "voice", "the first end stays");
  assert.equal(endedLabel("voice"), "Ended by voice");
  assert.equal(endedLabel("gadget_offline"), "The gadget went offline");
  assert.equal(endedLabel("connection_lost"), "Ended: the connection was lost");
  assert.equal(endedLabel("something_new"), "Ended: something new");
  assert.equal(endedLabel(null), "Ended");
});

test("a lost connection waits for the next snapshot", () => {
  const lost = fold([
    { type: "snapshot", name: "Impo", phase: "listening", transcript: [], tools: [], mic: true },
    { type: "heard", text: "What is" },
    { type: "reconnecting" },
  ]);
  assert.equal(lost.phase, "connecting");
  assert.equal(lost.reconnecting, true);
  const back = liveReducer(lost, { type: "snapshot", name: "Impo", phase: "thinking", transcript: [{ at: 1, who: "you", text: "What is new?" }], tools: [], mic: true });
  assert.equal(back.reconnecting, false);
  assert.equal(back.phase, "thinking");
  assert.equal(back.heard, "");
  assert.equal(back.transcript.length, 1);
});

test("a socket names its page, and the pauses between tries grow to a limit", () => {
  assert.equal(liveSocketURL({ url: "wss://gadgets.impo.ai/live", ticket: "a b" }, "c1"), "wss://gadgets.impo.ai/live?ticket=a%20b&client=c1");
  assert.deepEqual([0, 1, 2, 3, 4, 9].map(reconnectDelay), [500, 1000, 2000, 4000, 5000, 5000]);
});
