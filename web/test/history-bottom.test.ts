import test from "node:test";
import assert from "node:assert/strict";
import { KEEP_BOTTOM_TOLERANCE, keepsBottom } from "../src/history-bottom.ts";

const atBottom = (scrollHeight: number, viewport: number) => ({
  scrollHeight,
  scrollTop: scrollHeight - viewport,
});

test("a list at the bottom follows when the failed row's status makes the footer taller", () => {
  const before = { viewport: 600, footer: 76 };
  const scroll = { scrollHeight: 2044, scrollTop: 1400 };
  assert.equal(
    keepsBottom(scroll, before, { viewport: 600, footer: 120 }),
    true,
  );
});

test("a list at the bottom follows when a notice above the composer makes the view shorter", () => {
  const before = { viewport: 600, footer: 120 };
  assert.equal(
    keepsBottom(atBottom(2000, 600), before, { viewport: 548, footer: 120 }),
    true,
  );
});

test("the status and the notice in one step keep the bottom", () => {
  const before = { viewport: 600, footer: 76 };
  const scroll = { scrollHeight: 2044, scrollTop: 1400 };
  assert.equal(
    keepsBottom(scroll, before, { viewport: 548, footer: 120 }),
    true,
  );
});

test("a reader above the bottom is not moved", () => {
  const before = { viewport: 600, footer: 76 };
  const reading = { scrollHeight: 2044, scrollTop: 900 };
  assert.equal(
    keepsBottom(reading, before, { viewport: 600, footer: 120 }),
    false,
  );
  assert.equal(
    keepsBottom(reading, before, { viewport: 548, footer: 76 }),
    false,
  );
});

test("nothing moves when the footer gets shorter or the view gets taller", () => {
  const before = { viewport: 548, footer: 120 };
  assert.equal(
    keepsBottom(atBottom(2000, 548), before, { viewport: 548, footer: 96 }),
    false,
  );
  assert.equal(
    keepsBottom(atBottom(2000, 548), before, { viewport: 600, footer: 120 }),
    false,
  );
  assert.equal(keepsBottom(atBottom(2000, 548), before, before), false);
});

test("a shorter footer in the same step as a shorter view still keeps the bottom", () => {
  const before = { viewport: 600, footer: 120 };
  const scroll = { scrollHeight: 1976, scrollTop: 1400 };
  assert.equal(
    keepsBottom(scroll, before, { viewport: 548, footer: 96 }),
    true,
  );
});

test("layout rounding of a few pixels counts as the bottom, more does not", () => {
  const before = { viewport: 600, footer: 0 };
  const now = { viewport: 560, footer: 0 };
  assert.equal(
    keepsBottom(
      { scrollHeight: 2000, scrollTop: 1400 - KEEP_BOTTOM_TOLERANCE },
      before,
      now,
    ),
    true,
  );
  assert.equal(
    keepsBottom(
      { scrollHeight: 2000, scrollTop: 1400 - KEEP_BOTTOM_TOLERANCE - 1 },
      before,
      now,
    ),
    false,
  );
});

test("a history shorter than the view is at the bottom", () => {
  assert.equal(
    keepsBottom(
      { scrollHeight: 580, scrollTop: 0 },
      { viewport: 600, footer: 40 },
      { viewport: 548, footer: 40 },
    ),
    true,
  );
});
