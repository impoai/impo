import test from "node:test";
import assert from "node:assert/strict";
import { deliveredImages, isDeliveredImage } from "../src/delivered-images";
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
