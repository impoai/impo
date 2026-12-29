import assert from "node:assert/strict";
import test from "node:test";
import { handleComposerSlash } from "../src/composer-shortcut";

const free = { available: true, focusTaken: false, dialogOpen: false };

function invoke(keyOverrides = {}, accessOverrides = {}, canFocus = true) {
  let consumed = false;
  let attempts = 0;
  const key = {
    key: "/", keyCode: 191, isComposing: false, defaultPrevented: false, repeat: false,
    shiftKey: false, metaKey: false, ctrlKey: false, altKey: false,
    preventDefault: () => { consumed = true; },
    ...keyOverrides,
  };
  const handled = handleComposerSlash(key, () => ({ ...free, ...accessOverrides }), () => {
    attempts++;
    return canFocus;
  });
  return { handled, consumed, attempts };
}

test("plain slash consumes the key only if it can focus the composer", () => {
  assert.deepEqual(invoke(), { handled: true, consumed: true, attempts: 1 });
  assert.deepEqual(invoke({}, {}, false), { handled: false, consumed: false, attempts: 1 });
});

test("a layout that uses Shift to type slash still focuses the composer", () => {
  assert.deepEqual(invoke({ shiftKey: true, keyCode: 55 }), { handled: true, consumed: true, attempts: 1 });
  assert.deepEqual(invoke({ shiftKey: true, key: "?" }), { handled: false, consumed: false, attempts: 0 });
});

test("slash respects focused controls, dialogs, unavailable input, and IME composition", () => {
  const ignored = { handled: false, consumed: false, attempts: 0 };
  for (const access of [{ available: false }, { focusTaken: true }, { dialogOpen: true }]) {
    assert.deepEqual(invoke({}, access), ignored);
  }
  for (const key of [
    { isComposing: true }, { keyCode: 229 }, { defaultPrevented: true }, { repeat: true },
    { metaKey: true }, { ctrlKey: true }, { altKey: true }, { key: " " },
  ]) {
    assert.deepEqual(invoke(key), ignored);
  }
});
