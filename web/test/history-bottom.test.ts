import assert from "node:assert/strict";
import test from "node:test";
import { followsAfterScroll, measuredBottomScroll, scrollsUp } from "../src/history-bottom";

test("a following viewport pins directly to the newly measured height as a reply grows", () => {
  assert.equal(measuredBottomScroll({ scrollHeight: 2016, clientHeight: 600, scrollTop: 1400 }, true), 1416);
  assert.equal(measuredBottomScroll({ scrollHeight: 2050, clientHeight: 600, scrollTop: 1416 }, true), 1450);
});

test("a taller composer keeps the measured bottom", () => {
  assert.equal(measuredBottomScroll({ scrollHeight: 2000, clientHeight: 550, scrollTop: 1400 }, true), 1450);
});

test("a reader above the bottom and a hidden tab stay in place", () => {
  assert.equal(measuredBottomScroll({ scrollHeight: 2016, clientHeight: 600, scrollTop: 1390 }, false), undefined);
  assert.equal(measuredBottomScroll({ scrollHeight: 2016, clientHeight: 0, scrollTop: 1400 }, true), undefined);
});

test("an already clamped or fractionally rounded bottom needs no correction", () => {
  assert.equal(measuredBottomScroll({ scrollHeight: 2016, clientHeight: 600, scrollTop: 1415.5 }, true), undefined);
  assert.equal(measuredBottomScroll({ scrollHeight: 2016, clientHeight: 600, scrollTop: 1418 }, true), undefined);
});

test("a scroll the reader did not make keeps following, also when new rows already moved the bottom", () => {
  assert.equal(followsAfterScroll(true, 64, false), true);
  assert.equal(followsAfterScroll(true, 64, true), false);
  assert.equal(followsAfterScroll(false, 64, false), false);
  assert.equal(followsAfterScroll(false, 0.5, true), true);
});

test("only keys that scroll up count as the reader leaving the bottom", () => {
  for (const key of ["ArrowUp", "PageUp", "Home", " "]) assert.equal(scrollsUp(key, null), true);
  for (const key of ["ArrowDown", "PageDown", "End", "Enter", "a"]) assert.equal(scrollsUp(key, null), false);
});
