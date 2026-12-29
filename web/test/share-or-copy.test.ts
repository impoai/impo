import assert from "node:assert/strict";
import test from "node:test";
import { shareOrCopy } from "../src/share-or-copy";

test("text sharing supports a navigator with share but no canShare", async () => {
  const payload = { text: "Message body" };
  const target = {
    share: async (data?: ShareData) => assert.deepEqual(data, payload),
    clipboard: { writeText: async () => assert.fail("Native sharing should not also copy") },
  };
  assert.equal(await shareOrCopy(target, payload), "shared");
});

test("unsupported shares copy the text, while cancelled shares leave the clipboard alone", async () => {
  const payload = { text: "photo.jpg\nnotes.txt" };
  const copied: string[] = [];
  const clipboard = { writeText: async (text: string) => { copied.push(text); } };
  const unavailable = async () => { throw new DOMException("Unavailable", "NotAllowedError"); };
  const cancel = async () => { throw new DOMException("Cancelled", "AbortError"); };
  assert.equal(await shareOrCopy({ clipboard }, payload), "copied");
  assert.equal(await shareOrCopy({ clipboard, share: unavailable }, payload), "copied");
  assert.equal(await shareOrCopy({ clipboard, share: cancel }, payload), "cancelled");
  assert.deepEqual(copied, [payload.text, payload.text]);
});
