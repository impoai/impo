import test from "node:test";
import assert from "node:assert/strict";
import { deliveredFileIds, deliveredImages, imageGapBetween, inChatImageOrder, isDeliveredImage } from "../src/delivered-images";
import type { Message } from "../src/api/types";

test("image presentation respects explicit MIME types and generic filename fallbacks", () => {
  for (const [name, mediaType, expected] of [
    ["photo.bin", "IMAGE/JPEG; charset=binary", true],
    ["photo.HEIC", "application/octet-stream", true],
    ["photo.PNG", "", true],
    ["document.jpg", "application/pdf", false],
    ["document.pdf", "application/octet-stream", false],
  ] as const) assert.equal(isDeliveredImage({ name, mediaType }), expected);
});

test("a message gallery preserves image order, deduplicates IDs and excludes invalid files", () => {
  const image = (fileId: string, extra = {}) => ({
    type: "data-instant-file",
    data: { schemaVersion: 1, fileId, name: `${fileId}.jpg`, mediaType: "image/jpeg", sizeBytes: 200, ...extra },
  });
  const message = { parts: [
    image("first"), image("pdf", { mediaType: "application/pdf" }), image("second"),
    image("first"), image("incomplete", { sizeBytes: -1 }), image("oversized", { sizeBytes: 104_857_601 }),
    image("future", { schemaVersion: 2 }),
  ] } as Message;
  assert.deepEqual(deliveredImages(message).map(file => file.fileId), ["first", "second"]);
});

test("the chat viewer orders placed messages by sequence and keeps a queued image after its newest message", () => {
  const messages = [
    { id: "own", sequence: 6 },
    { id: "new-reply", sequence: 9 },
    { id: "another-member", sequence: 7 },
    { id: "queued", sequence: 0, unplaced: true as const },
  ];
  assert.deepEqual(inChatImageOrder(messages).map((row) => row.id), ["own", "another-member", "new-reply", "queued"]);
});

test("removing a message evicts its original downloads and valid previews", () => {
  const part = (fileId: string, preview: unknown) => ({ type: "data-instant-file", data: { schemaVersion: 1, fileId, preview } });
  assert.deepEqual(deliveredFileIds({ parts: [
    part("original", { fileId: "preview", width: 80, height: 40 }),
    part("legacy", { fileId: "invalid", width: 0, height: 40 }),
  ] }), ["original", "preview", "legacy"]);
});

test("moving between photos fills the nearest history gap in the requested direction", () => {
  const first = { afterSequence: 6, beforeSequence: 9 };
  const second = { afterSequence: 12, beforeSequence: 15 };
  assert.equal(imageGapBetween([first, second], 5, 15), first);
  assert.equal(imageGapBetween([first, second], 15, 5), second);
  assert.equal(imageGapBetween([first], 9, 10), undefined);
  assert.equal(imageGapBetween([first], 9, 9), undefined);
  assert.equal(imageGapBetween([first], undefined, 10), undefined);
});
