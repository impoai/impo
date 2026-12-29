import test from "node:test";
import assert from "node:assert/strict";
import { composerMayTakeFocus, desktopComposerControls } from "../src/desktop-composer.ts";

const idle = { hasText: false, files: 0, working: false, microphoneStarting: false, holding: false };

test("the desktop row shows the microphone until there is text, and Send once there is a draft", () => {
  assert.deepEqual(desktopComposerControls(idle), ["mic"]);
  assert.deepEqual(desktopComposerControls({ ...idle, hasText: true }), ["send"]);
  assert.deepEqual(desktopComposerControls({ ...idle, files: 2 }), ["mic", "send"], "files alone can be sent or talked over");
  assert.deepEqual(desktopComposerControls({ ...idle, hasText: true, files: 1 }), ["send"]);
});

test("Stop takes the send place only while a reply runs and the draft is empty", () => {
  assert.deepEqual(desktopComposerControls({ ...idle, working: true }), ["mic", "stop"]);
  assert.deepEqual(desktopComposerControls({ ...idle, working: true, hasText: true }), ["send"]);
  assert.deepEqual(desktopComposerControls({ ...idle, working: true, files: 1 }), ["mic", "send"]);
});

test("a microphone request can be cancelled, but never by swapping the button under a hold", () => {
  assert.deepEqual(desktopComposerControls({ ...idle, microphoneStarting: true }), ["cancel-microphone"]);
  assert.deepEqual(desktopComposerControls({ ...idle, microphoneStarting: true, holding: true }), ["mic"]);
});

function element(selector: string | null, inside = false) {
  const node = { closest: (query: string) => (selector && query.split(", ").includes(selector) ? node : null), inside };
  return node as unknown as Element & { inside: boolean };
}

test("the field takes the focus unless a dialog is open or another text field has it", () => {
  const body = element(null);
  const composer = { contains: (node: Element) => (node as Element & { inside?: boolean }).inside === true } as unknown as Element;
  const base = { dialogOpen: false, composer, body, activeShown: true, returning: false };
  assert.equal(composerMayTakeFocus({ ...base, active: null }), true);
  assert.equal(composerMayTakeFocus({ ...base, active: body }), true);
  assert.equal(composerMayTakeFocus({ ...base, active: element("button") }), true, "a sidebar row that opened the chat");
  assert.equal(composerMayTakeFocus({ ...base, active: element("input") }), false, "the sidebar search keeps its typing");
  assert.equal(composerMayTakeFocus({ ...base, active: element("textarea", true) }), true, "the composer's own field");
  assert.equal(composerMayTakeFocus({ ...base, active: body, dialogOpen: true }), false);
});

test("a closed popover gives the focus back only when nothing else took it", () => {
  const body = element(null);
  const composer = { contains: (node: Element) => (node as Element & { inside?: boolean }).inside === true } as unknown as Element;
  const base = { dialogOpen: false, composer, body, activeShown: true, returning: true };
  assert.equal(composerMayTakeFocus({ ...base, active: body }), true, "Escape, or a click on the conversation");
  assert.equal(composerMayTakeFocus({ ...base, active: element("button", true) }), true, "the + button after a keyboard close");
  assert.equal(composerMayTakeFocus({ ...base, active: element("button"), activeShown: false }), true, "a sticker in the closed panel");
  assert.equal(composerMayTakeFocus({ ...base, active: element("button") }), false, "a message action the person clicked");
  assert.equal(composerMayTakeFocus({ ...base, active: body, dialogOpen: true }), false, "the camera dialog from the + menu");
});
