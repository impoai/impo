import test from "node:test";
import assert from "node:assert/strict";
import {
  CANCEL_DISTANCE,
  canHoldWith,
  composerActionsBlocked,
  composerControl,
  HoldGesture,
  holdCenter,
  holdZone,
  INPUT_MODE_KEY,
  readInputMode,
  saveInputMode,
  showsVoiceKeyHint,
  zoneHint,
} from "../src/composer-hold.ts";
import { mainChatPreview } from "../src/main-chat-preview";

test("profile and history loading leave the group composer available", () => {
  const state = {
    keepingFiles: false, recovering: false, recording: false, voiceBusy: false,
    profileLoading: true, historyLoading: true,
  };
  assert.equal(mainChatPreview(undefined, {}), true);
  assert.equal(mainChatPreview(undefined, { familyChat: false }), false);
  assert.equal(mainChatPreview({ familyChat: true }, { familyChat: false }), true);
  assert.equal(mainChatPreview({ familyChat: false }, { familyChat: true }), false);
  assert.equal(composerActionsBlocked(state), false);
  assert.equal(composerActionsBlocked({ ...state, keepingFiles: true }), true);
  assert.equal(composerActionsBlocked({ ...state, recovering: true }), true);
  assert.equal(composerActionsBlocked({ ...state, recording: true }), true);
});

const phone = { width: 390, height: 800 };

test("the Hold to talk bar records at once and sends on release", () => {
  const hold = new HoldGesture();
  assert.equal(hold.down(1, 195, 760, true), true);
  assert.equal(hold.move(1, 199, 750, phone), null);
  assert.equal(hold.up(1, { x: 199, y: 750 }, phone), "send");
  assert.equal(hold.phase, "idle");
});

test("holding the empty field waits, so a click is still a click", () => {
  const hold = new HoldGesture();
  assert.equal(hold.down(1, 195, 760, false), false);
  assert.equal(hold.up(1), null, "released before the delay: no recording");
  assert.equal(hold.down(2, 195, 760, false), false);
  assert.equal(hold.elapsed(), true);
  assert.equal(hold.up(2), "send");
});

test("moving before the delay abandons the press", () => {
  const hold = new HoldGesture();
  hold.down(1, 195, 760, false);
  hold.move(1, 195, 730, phone);
  assert.equal(hold.elapsed(), false);
  assert.equal(hold.phase, "idle");
});

test("up and left cancels, up and right turns into text, and sliding back sends", () => {
  const hold = new HoldGesture();
  hold.down(1, 195, 760, true);
  assert.equal(hold.move(1, 60, 640, phone), null, "the band over the bar still sends");
  assert.equal(hold.move(1, 60, 600, phone), "cancel");
  assert.equal(hold.move(1, 330, 600, phone), "text");
  assert.equal(hold.move(1, 330, 590, phone), null);
  assert.equal(hold.move(1, 330, 760, phone), "send");
  assert.equal(hold.up(1, { x: 60, y: 500 }, phone), "cancel", "a release counts where it happens, even without a move");
});

test("a short window still needs the slide", () => {
  assert.equal(holdZone({ x: 60, y: 500 - CANCEL_DISTANCE }, { x: 195, y: 500 }, phone), "send", "exactly the threshold still sends");
  assert.equal(holdZone({ x: 60, y: 500 - CANCEL_DISTANCE - 1 }, { x: 195, y: 500 }, phone), "cancel");
});

test("a microphone at the edge of a wide window keeps room for both circles", () => {
  const wide = { width: 1440, height: 900 };
  assert.equal(holdCenter(1400, wide.width), 1280);
  assert.equal(holdCenter(20, wide.width), 160);
  assert.equal(holdCenter(undefined, wide.width), 720, "a key has no place, so the circles stand in the middle");
  assert.equal(holdCenter(300, phone.width), 195);
  assert.equal(holdZone({ x: 1390, y: 300 }, { x: 1400, y: 860 }, wide), "text");
  assert.equal(holdZone({ x: 1270, y: 300 }, { x: 1400, y: 860 }, wide), "cancel");
});

test("the arrow keys choose a zone only while a key holds", () => {
  const hold = new HoldGesture();
  assert.equal(hold.steer("cancel"), null);
  hold.down(-1, 0, 0, true);
  assert.equal(hold.steer("text"), "text");
  assert.equal(hold.steer("text"), null);
  assert.equal(hold.up(-1), "text");
});

test("other pointers are ignored and a lost pointer ends the hold", () => {
  const hold = new HoldGesture();
  hold.down(1, 195, 760, true);
  assert.equal(hold.down(2, 0, 0, true), false);
  assert.equal(hold.move(2, 0, 0, phone), null);
  assert.equal(hold.up(2), null);
  assert.equal(hold.end(), true);
  assert.equal(hold.end(), false);
  assert.equal(hold.up(1), null, "the lift after an ended hold does nothing");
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

test("the hold screen names what a release does in each zone", () => {
  assert.equal(zoneHint("send", false), "Release to send");
  assert.equal(zoneHint("send", true), "Release to insert");
  assert.equal(zoneHint("cancel", false), "Release to cancel");
  assert.equal(zoneHint("text", false), "Release to edit the text");
});

test("Send replaces the mode toggle while there is text or a file, in either mode", () => {
  assert.equal(composerControl({ mode: "voice", hasText: false, files: 2 }), "send");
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
