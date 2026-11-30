import test from "node:test";
import assert from "node:assert/strict";
import { gadgetBackTarget, gadgetPage } from "../src/gadget-navigation.ts";

test("Home selects the tapped pairing, including offline gadgets, and returns Home", () => {
  const first = gadgetPage("first", true);
  const second = gadgetPage("second-offline", true);
  assert.equal(first.pathname, "/gadgets/first");
  assert.equal(second.pathname, "/gadgets/second-offline");
  assert.equal(gadgetBackTarget(second.state), "/location");
});

test("list selection returns to Gadgets and pairing IDs stay one route segment", () => {
  const page = gadgetPage("gadget/with space");
  assert.equal(page.pathname, "/gadgets/gadget%2Fwith%20space");
  assert.equal(gadgetBackTarget(page.state), "/gadgets");
});

test("direct links and untrusted return targets use the Gadgets list", () => {
  for (const state of [
    null,
    undefined,
    {},
    "/location",
    { gadgetReturnTo: "https://example.com" },
    { gadgetReturnTo: "/settings" },
  ]) {
    assert.equal(gadgetBackTarget(state), "/gadgets");
  }
});
