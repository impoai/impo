import test from "node:test";
import assert from "node:assert/strict";
import {
  CANCEL_DISTANCE,
  canHoldWith,
  composerControl,
  HoldGesture,
  holdHint,
  holdSends,
  voiceTextGoes,
  INPUT_MODE_KEY,
  readInputMode,
  saveInputMode,
  showsVoiceKeyHint,
} from "../src/composer-hold.ts";

test("the Hold to talk bar records at once and sends on release", () => {
  const hold = new HoldGesture();
  assert.equal(hold.down(1, 100, 500, true, 0), "begin");
  assert.equal(hold.move(1, 104, 490), null);
  assert.equal(hold.up(1, 490, 1_000), "send");
  assert.equal(hold.phase, "idle");
});

test("a quick tap on the Hold to talk bar keeps listening hands-free", () => {
  const hold = new HoldGesture();
  assert.equal(hold.down(1, 100, 500, true, 0), "begin");
  assert.equal(hold.up(1, 500, 349), "tap");
  assert.equal(hold.down(2, 100, 500, true, 0), "begin");
  assert.equal(hold.up(2, 500, 350), "send", "350 ms is a hold");
  assert.equal(hold.down(3, 100, 500, true, 0), "begin");
  hold.move(3, 120, 500);
  assert.equal(hold.up(3, 500, 100), "send", "a moved press is a hold");
  assert.equal(hold.down(4, 100, 500, false, 0), null);
  assert.equal(hold.elapsed(), "begin");
  assert.equal(hold.up(4, 500, 360), "send", "the field never starts hands-free");
});

test("holding the empty field waits, so a click is still a click", () => {
  const hold = new HoldGesture();
  assert.equal(hold.down(1, 100, 500, false), null);
  assert.equal(hold.up(1, 500), null, "released before the delay: no recording");
  assert.equal(hold.down(2, 100, 500, false), null);
  assert.equal(hold.elapsed(), "begin");
  assert.equal(hold.up(2, 500), "send");
});

test("moving before the delay abandons the press", () => {
  const hold = new HoldGesture();
  hold.down(1, 100, 500, false);
  hold.move(1, 100, 470);
  assert.equal(hold.elapsed(), null);
  assert.equal(hold.phase, "idle");
});

test("sliding up past the threshold cancels; sliding back resumes", () => {
  const hold = new HoldGesture();
  hold.down(1, 100, 500, true);
  assert.equal(hold.move(1, 100, 500 - CANCEL_DISTANCE), null, "exactly the threshold is not yet cancel");
  assert.equal(hold.move(1, 100, 500 - CANCEL_DISTANCE - 1), "cancelling");
  assert.equal(hold.cancelled, true);
  assert.equal(hold.move(1, 100, 480), "resumed");
  assert.equal(hold.move(1, 100, 300), "cancelling");
  assert.equal(hold.up(1, 300), "cancel");
});

test("a release far above the start cancels even without a move event", () => {
  const hold = new HoldGesture();
  hold.down(1, 100, 500, true);
  assert.equal(hold.up(1, 300), "cancel");
});

test("other pointers are ignored and a lost pointer cancels", () => {
  const hold = new HoldGesture();
  hold.down(1, 100, 500, true);
  assert.equal(hold.down(2, 0, 0, true), null);
  assert.equal(hold.move(2, 0, 0), null);
  assert.equal(hold.up(2, 0), null);
  assert.equal(hold.abort(), "cancel");
  assert.equal(hold.abort(), null);
  hold.down(3, 100, 500, true);
  assert.equal(hold.abort("interrupt"), "interrupt", "a lost window or pointer keeps the words");
});

test("the input mode is remembered and survives broken storage", () => {
  const store = new Map<string, string>();
  const storage = { getItem: (key: string) => store.get(key) ?? null, setItem: (key: string, value: string) => void store.set(key, value) };
  assert.equal(readInputMode(storage), "text");
  saveInputMode(storage, "voice");
  assert.equal(store.get(INPUT_MODE_KEY), "voice");
  assert.equal(readInputMode(storage), "voice");
  const broken = { getItem: () => { throw new Error("blocked"); }, setItem: () => { throw new Error("blocked"); } };
  assert.equal(readInputMode(broken), "text");
  assert.doesNotThrow(() => saveInputMode(broken, "voice"));
});

test("the overlay copy names what a release does in each mode", () => {
  assert.equal(holdHint(false, "voice"), "Release to send · Slide up to cancel");
  assert.equal(holdHint(false, "text"), "Release to insert · Slide up to cancel");
  assert.equal(holdHint(true, "voice"), "Release to cancel");
  assert.equal(holdHint(true, "text"), "Release to cancel");
});

test("only a released hold in voice mode sends; text mode, hands-free and an ended hold insert", () => {
  assert.equal(holdSends("voice"), true);
  assert.equal(holdSends("text"), false);
  assert.equal(voiceTextGoes({ mode: "hold" }, "voice"), "send");
  assert.equal(voiceTextGoes({ mode: "hold" }, "text"), "insert", "a text-mode hold puts the words in the field");
  assert.equal(voiceTextGoes({ mode: "hold", stoppedBy: "interrupted" }, "voice"), "insert", "a lost window never sends");
  assert.equal(voiceTextGoes({ mode: "hold", stoppedBy: "interrupted" }, "text"), "insert");
  assert.equal(voiceTextGoes({ mode: "handsFree" }, "voice"), "insert");
  assert.equal(voiceTextGoes({ mode: "handsFree" }, "text"), "insert");
});

test("files keep voice mode: the bar stays and Send shows only for text or files in text mode", () => {
  assert.equal(composerControl({ mode: "voice", hasText: false, files: 2 }), "mode");
  assert.equal(composerControl({ mode: "text", hasText: false, files: 2 }), "send");
  assert.equal(composerControl({ mode: "voice", hasText: true, files: 0 }), "send");
  assert.equal(composerControl({ mode: "text", hasText: false, files: 0 }), "mode");
});

test("a hold records with ready files, never while one uploads or with text", () => {
  assert.equal(canHoldWith({ hasText: false, uploading: false }), true);
  assert.equal(canHoldWith({ hasText: false, uploading: true }), false);
  assert.equal(canHoldWith({ hasText: true, uploading: false }), false);
});

test("the Space and / hint shows only while the keys would start a hold", () => {
  const ready = { keyboard: true, focusFree: true, dialogFree: true, canHold: true, empty: true, idle: true };
  assert.equal(showsVoiceKeyHint(ready), true);
  assert.equal(showsVoiceKeyHint({ ...ready, keyboard: false }), false, "touch devices keep the placeholder");
  assert.equal(showsVoiceKeyHint({ ...ready, focusFree: false }), false, "a focused field or control keeps the placeholder");
  assert.equal(showsVoiceKeyHint({ ...ready, dialogFree: false }), false, "an open dialog over the composer hides it, as it stops the keys");
  assert.equal(showsVoiceKeyHint({ ...ready, empty: false }), false, "a draft hides it");
  assert.equal(showsVoiceKeyHint({ ...ready, canHold: false }), false, "while a hold cannot start");
  assert.equal(showsVoiceKeyHint({ ...ready, idle: false }), false, "while recording");
});
