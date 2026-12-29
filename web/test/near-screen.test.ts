import test from "node:test";
import assert from "node:assert/strict";
import { nearScreen } from "../src/near-screen.ts";

const box = (top: number, height = 104, width = 104) => ({ top, bottom: top + height, width, height });

test("a row on screen or within the margin is near", () => {
  assert.equal(nearScreen(box(300), 800, 0), true);
  assert.equal(nearScreen(box(-103), 800, 0), true);
  assert.equal(nearScreen(box(799), 800, 0), true);
  assert.equal(nearScreen(box(950), 800, 200), true);
  assert.equal(nearScreen(box(-290), 800, 200), true);
});

test("a row past the margin is not near", () => {
  assert.equal(nearScreen(box(800), 800, 0), false);
  assert.equal(nearScreen(box(-104), 800, 0), false);
  assert.equal(nearScreen(box(1000), 800, 200), false);
  assert.equal(nearScreen(box(-304), 800, 200), false);
});

test("a box without layout is never near", () => {
  assert.equal(nearScreen(box(0, 0, 0), 800, 200), false);
  assert.equal(nearScreen(box(10, 0), 800, 200), false);
  assert.equal(nearScreen(box(10, 104, 0), 800, 200), false);
});
