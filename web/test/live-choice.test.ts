import assert from "node:assert/strict";
import { test } from "node:test";
import type { Gadget } from "../src/api/types";
import { liveChoice, livePath } from "../src/live-choice";

const gadget = (pairingId: string, online: boolean): Gadget => ({
  pairingId, nodeId: `node-${pairingId}`, name: `Gadget ${pairingId}`, online, platform: null, version: null,
  capabilities: null, events: [], instructions: null,
});

test("no gadget paired asks the person to pair one", () => {
  assert.deepEqual(liveChoice([]), { kind: "notice", text: "Pair a gadget to go Live with it." });
});

test("no gadget online says so and opens nothing", () => {
  assert.deepEqual(liveChoice([gadget("a", false), gadget("b", false)]), { kind: "notice", text: "None of your gadgets is online." });
});

test("one gadget online starts Live on it", () => {
  const online = gadget("b", true);
  assert.deepEqual(liveChoice([gadget("a", false), online]), { kind: "start", gadget: online });
});

test("several online offers only the online ones", () => {
  const choice = liveChoice([gadget("a", true), gadget("b", false), gadget("c", true)]);
  assert.equal(choice.kind, "pick");
  assert.deepEqual(choice.kind === "pick" && choice.gadgets.map((g) => g.pairingId), ["a", "c"]);
});

test("Live opens on the gadget's page", () => {
  assert.equal(livePath(gadget("x/1", true)), "/gadgets/x%2F1?view=live");
});
