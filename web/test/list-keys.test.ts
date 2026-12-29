import assert from "node:assert/strict";
import test from "node:test";
import { handlesArrowKeys, scrollStep, stepIndex } from "../src/list-keys";

test("ArrowDown and ArrowUp step to the next and previous row and stop at the ends", () => {
  assert.equal(stepIndex(4, 1, "ArrowDown"), 2);
  assert.equal(stepIndex(4, 1, "ArrowUp"), 0);
  assert.equal(stepIndex(4, 3, "ArrowDown"), undefined);
  assert.equal(stepIndex(4, 0, "ArrowUp"), undefined);
});

test("other keys and a focus outside the rows do nothing", () => {
  assert.equal(stepIndex(4, 1, "Enter"), undefined);
  assert.equal(stepIndex(4, -1, "ArrowDown"), undefined);
  assert.equal(stepIndex(0, 0, "ArrowDown"), undefined);
});

test("the message list scrolls a line with the arrows, most of a screen with the page keys, and to either end", () => {
  assert.equal(scrollStep("ArrowDown", 600), 40);
  assert.equal(scrollStep("ArrowUp", 600), -40);
  assert.equal(scrollStep("PageDown", 600), 525);
  assert.equal(scrollStep("PageUp", 600), -525);
  assert.equal(scrollStep("Home", 600), "start");
  assert.equal(scrollStep("End", 600), "end");
  assert.equal(scrollStep(" ", 600), undefined);
  assert.equal(handlesArrowKeys(null), false);
});
