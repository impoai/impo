import assert from "node:assert/strict";
import test from "node:test";
import { avatarCropRect, avatarOutputSize, initialAvatarCrop, maxAvatarZoom, transformAvatarCrop } from "../src/avatar-crop";

test("fit places the largest square at the center of either orientation", () => {
  const landscape = { width: 2400, height: 1600 };
  const portrait = { width: 1600, height: 2400 };
  assert.deepEqual(avatarCropRect(landscape, initialAvatarCrop(landscape)), { x: 400, y: 0, side: 1600 });
  assert.deepEqual(avatarCropRect(portrait, initialAvatarCrop(portrait)), { x: 0, y: 400, side: 1600 });
});

test("pan and zoom clamp to keep each edge of the square covered", () => {
  const image = { width: 2400, height: 1600 };
  const start = initialAvatarCrop(image);
  const from = { x: 0.5, y: 0.5 };
  const maxZoom = maxAvatarZoom(image, 400);
  const topRight = transformAvatarCrop(image, start, 9, maxZoom, from, { x: -10, y: 10 });
  assert.equal(topRight.zoom, 4);
  assert.deepEqual(avatarCropRect(image, topRight), { x: 2000, y: 0, side: 400 });
  const bottomLeft = transformAvatarCrop(image, topRight, 0.1, maxZoom, from, { x: 10, y: -10 });
  assert.equal(bottomLeft.zoom, 1);
  assert.deepEqual(avatarCropRect(image, bottomLeft), { x: 0, y: 0, side: 1600 });
});

test("a pinch keeps the same photo point under the moving gesture center", () => {
  const image = { width: 2400, height: 1600 };
  const start = initialAvatarCrop(image);
  const zoomed = transformAvatarCrop(image, start, 2, 5, { x: 0.25, y: 0.75 }, { x: 0.5, y: 0.5 });
  assert.deepEqual(avatarCropRect(image, zoomed), { x: 400, y: 800, side: 800 });
});

test("zoom caps at five times or native size and the output never enlarges the crop", () => {
  const large = { width: 4000, height: 3000 };
  const small = { width: 600, height: 240 };
  assert.equal(maxAvatarZoom(large, 400), 5);
  assert.equal(maxAvatarZoom({ width: 700, height: 900 }, 400), 1.75);
  assert.equal(maxAvatarZoom(small, 400), 1);
  assert.equal(avatarOutputSize(avatarCropRect(large, initialAvatarCrop(large)).side), 1024);
  assert.equal(avatarOutputSize(avatarCropRect(small, initialAvatarCrop(small)).side), 240);
  assert.equal(avatarOutputSize(511.9), 511);
});
