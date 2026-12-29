import assert from "node:assert/strict";
import test from "node:test";
import { ImpoClient } from "../src/api/client";
import type { OwnerContext } from "../src/family";
import {
  DEFAULT_GROUP_PICTURE,
  GROUP_PICTURE_BACKGROUNDS,
  groupPictureGradient,
  groupPictureFromCrop,
  parseGroupPicture,
  sameGroupPicture,
  setGroupPicture,
} from "../src/group-picture";
import { drawnLook, keepContexts, keepFamily, noSpaces, readSpaces, writeSpaces } from "../src/spaces";

const smiths = "7d1f0e2a-3b4c-4d5e-8f60-718293a4b5c6";
const hello = { sticker: "impo/hello", background: "forest" };
const heart = { sticker: "impo/heart", background: "pink" };

class MemoryStorage {
  [key: string]: unknown;
  getItem(key: string) {
    return Object.hasOwn(this, key) ? String(this[key]) : null;
  }
  setItem(key: string, value: string) {
    this[key] = value;
  }
  removeItem(key: string) {
    delete this[key];
  }
}

test("a group photo keeps the crop, detects photo-only changes and ignores arbitrary URLs", async () => {
  const jpeg = new Blob([Uint8Array.of(255, 216, 255, 217)], { type: "image/jpeg" });
  const picture = await groupPictureFromCrop(jpeg);
  assert.deepEqual(picture, { ...hello, photo: "/9j/2Q==" });
  assert.deepEqual(parseGroupPicture(picture), picture);
  assert.deepEqual(parseGroupPicture({ ...hello, photo: "https://example.org/photo.jpg" }), hello);
  assert.equal(sameGroupPicture(picture, hello), false);
  assert.equal(sameGroupPicture(picture, { ...picture, photo: "/9j/3Q==" }), false);
  await assert.rejects(groupPictureFromCrop(new Blob(["text"])));
  await assert.rejects(groupPictureFromCrop(new Blob([new Uint8Array(32_769)], { type: "image/jpeg" })));
});

test("a Group picture is read tolerantly", () => {
  assert.deepEqual(parseGroupPicture(hello), hello);
  assert.deepEqual(parseGroupPicture({ ...heart, extra: 1 }), heart);
  assert.equal(parseGroupPicture(null), null);
  assert.equal(parseGroupPicture(undefined), undefined);
  assert.equal(parseGroupPicture({ sticker: "", background: "forest" }), undefined);
  assert.equal(parseGroupPicture({ sticker: "impo/hello" }), undefined);
  assert.equal(parseGroupPicture("impo/hello"), undefined);
  assert.deepEqual(parseGroupPicture({ sticker: "impo/hello", background: "silver" }), { sticker: "impo/hello", background: "silver" });
  assert.deepEqual(DEFAULT_GROUP_PICTURE, hello);
  assert.equal(sameGroupPicture(hello, { ...hello }), true);
  assert.equal(sameGroupPicture(hello, heart), false);
  assert.equal(sameGroupPicture(null, undefined), true);
});

test("every colour has the iOS gradient and an unknown one draws forest", () => {
  assert.equal(GROUP_PICTURE_BACKGROUNDS.length, 8);
  assert.equal(groupPictureGradient("forest"), "linear-gradient(to bottom, #3F7D5E, #2A5A43)");
  assert.equal(groupPictureGradient("teal"), "linear-gradient(to bottom, #5CC7C0, #2A9C97)");
  assert.equal(groupPictureGradient("silver"), groupPictureGradient("forest"));
  assert.equal(new Set(GROUP_PICTURE_BACKGROUNDS.map(groupPictureGradient)).size, 8);
});

test("the kept look keeps the picture, clears it on null and survives a reload", () => {
  const context = (picture?: unknown): OwnerContext =>
    ({ ownerId: smiths, kind: "family", name: "The Smiths", role: "member", ...(picture === undefined ? {} : { picture }) }) as OwnerContext;
  let spaces = keepContexts(noSpaces, [context(hello)]);
  assert.deepEqual(spaces.families[smiths]?.picture, hello);
  const drawn = drawnLook(smiths, spaces, {});
  assert.equal(drawn.kind, "family");
  assert.deepEqual(drawn.kind === "family" ? drawn.picture : undefined, hello);
  assert.equal(drawn.known, true);

  spaces = keepContexts(spaces, [context()]);
  assert.deepEqual(spaces.families[smiths]?.picture, hello);
  spaces = keepFamily(spaces, smiths, { name: "The Smiths" });
  assert.deepEqual(spaces.families[smiths]?.picture, hello);
  spaces = keepFamily(spaces, smiths, { picture: heart });
  assert.deepEqual(spaces.families[smiths]?.picture, heart);

  const storage = new MemoryStorage();
  writeSpaces("alice", spaces, storage);
  assert.deepEqual(readSpaces("alice", storage).families[smiths]?.picture, heart);

  spaces = keepFamily(spaces, smiths, { picture: null });
  assert.equal(spaces.families[smiths]?.picture, undefined);
  spaces = keepContexts(spaces, [context(heart)]);
  spaces = keepContexts(spaces, [context(null)]);
  assert.equal(spaces.families[smiths]?.picture, undefined);
});

test("setting the picture patches the Group as its owner, and null clears it", async () => {
  const requests: { method: string; path: string; owner: string | null; body: unknown }[] = [];
  const api = new ImpoClient("alice", async () => "test", async (path, init) => {
    const body = JSON.parse(String(init?.body ?? "null")) as { picture: unknown };
    requests.push({ method: init?.method ?? "GET", path: String(path), owner: new Headers(init?.headers).get("Impo-Owner"), body });
    return Response.json({ family: { id: smiths, name: "The Smiths", role: "owner", picture: body.picture } });
  });
  const family = await setGroupPicture(api, smiths, heart);
  assert.deepEqual(requests.at(-1), { method: "PATCH", path: "/api/v1/family", owner: smiths, body: { picture: heart } });
  assert.deepEqual(parseGroupPicture(family.picture), heart);
  await setGroupPicture(api, smiths, null);
  assert.deepEqual(requests.at(-1)?.body, { picture: null });
});
