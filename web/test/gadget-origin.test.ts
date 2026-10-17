import test from "node:test";
import assert from "node:assert/strict";
import { gadgetIsSetUp, gadgetOriginLabel, type Gadget } from "../src/api/types.ts";

const base: Gadget = {
  pairingId: "p",
  nodeId: "desk",
  name: "Desk",
  online: true,
  platform: null,
  version: null,
  capabilities: null,
  events: [],
  instructions: null,
};

const product = { id: "impo-desk", name: "Impo Desk" };

test("a gadget without a bound product, origin or a known origin is not set up", () => {
  for (const gadget of [
    base,
    { ...base, origin: "custom", product: null, environment: null },
    { ...base, origin: "official", product: null, environment: "dev" },
    { ...base, origin: "partner", product, environment: null } as unknown as Gadget,
    { ...base, product },
  ] as Gadget[]) {
    assert.equal(gadgetIsSetUp(gadget), false);
    assert.equal(gadgetOriginLabel(gadget), "Custom · Not set up");
  }
});

test("an official gadget shows its product, and Dev for a dev unit", () => {
  assert.equal(
    gadgetOriginLabel({ ...base, origin: "official", product, environment: "dev" }),
    "Impo Desk · Official · Dev",
  );
  assert.equal(
    gadgetOriginLabel({ ...base, origin: "official", product, environment: "production" }),
    "Impo Desk · Official",
  );
});

test("a bound custom gadget shows its product and Custom", () => {
  const lamp = { ...base, origin: "custom", product: { id: "lamp", name: "Lamp" }, environment: null } as const;
  assert.equal(gadgetIsSetUp(lamp), true);
  assert.equal(gadgetOriginLabel(lamp), "Lamp · Custom");
});
