import assert from "node:assert/strict";
import test from "node:test";
import type { Gadget } from "../src/api/types";
import { keepUnreadGadgets } from "../src/gadget-list";

const gadget = (pairingId: string, online = true): Gadget => ({
  pairingId, nodeId: `node-${pairingId}`, name: pairingId, online, platform: null, version: null,
  capabilities: null, events: [], instructions: null,
});

test("a partial list keeps the gadgets that it could not read", () => {
  const shown = { gadgets: [gadget("a"), gadget("b")] };
  const partial = keepUnreadGadgets({ gadgets: [gadget("a", false)], incomplete: true }, shown);
  assert.deepEqual(partial.gadgets.map((value) => [value.pairingId, value.online, value.unread]),
    [["a", false, undefined], ["b", true, true]]);
  assert.equal(partial.incomplete, true);
  const again = keepUnreadGadgets({ gadgets: [gadget("b")], incomplete: true }, partial);
  assert.deepEqual(again.gadgets.map((value) => [value.pairingId, value.unread]), [["b", undefined], ["a", true]]);
});

test("a complete list replaces the one that was shown", () => {
  const shown = { gadgets: [gadget("a"), gadget("b")], incomplete: true };
  assert.deepEqual(keepUnreadGadgets({ gadgets: [gadget("a")] }, shown), { gadgets: [gadget("a")] });
  assert.deepEqual(keepUnreadGadgets({ gadgets: [], incomplete: true }, undefined), { gadgets: [], incomplete: true });
});
