import test from "node:test";
import assert from "node:assert/strict";
import { composerThumbnailSize, isComposerImage } from "../src/composer-thumbnails";

test("composer images follow the sent image rule", () => {
  for (const [name, type, expected] of [
    ["Photo 2026-11-27 10.00.00.jpg", "image/jpeg", true],
    ["scan.HEIC", "application/octet-stream", true],
    ["screenshot.png", "", true],
    ["report.pdf", "application/pdf", false],
    ["clip.mp4", "video/mp4", false],
    ["notes.txt", "application/octet-stream", false],
  ] as const) assert.equal(isComposerImage({ name, type }), expected, name);
});

test("a composer thumbnail covers the tile at the screen's pixel ratio without upscaling", () => {
  assert.deepEqual(composerThumbnailSize(4032, 3024, 3), { width: 256, height: 192 });
  assert.deepEqual(composerThumbnailSize(3024, 4032, 4), { width: 192, height: 256 });
  assert.deepEqual(composerThumbnailSize(1000, 1000, 2), { width: 128, height: 128 });
  assert.deepEqual(composerThumbnailSize(4032, 3024, 1.25), { width: 107, height: 80 });
  assert.deepEqual(composerThumbnailSize(4032, 3024, 0), { width: 85, height: 64 });
  assert.deepEqual(composerThumbnailSize(100, 80, 3), { width: 100, height: 80 });
  assert.deepEqual(composerThumbnailSize(12000, 1000, 3), { width: 1536, height: 128 });
});
