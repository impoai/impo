import assert from "node:assert/strict";
import test from "node:test";
import { ImpoClient } from "../src/api/client";
import {
  canHideDriveItem, createDriveItem, getDriveItems, undoDriveVersion, validDriveName, type DriveItem,
} from "../src/api/drive";

test("drive reads and writes preserve owner, folder, upload and version identities", async () => {
  const requests: { path: string; method?: string; owner: string | null; body: unknown }[] = [];
  const fetcher: typeof fetch = async (path, options) => {
    requests.push({
      path: String(path),
      method: options?.method,
      owner: new Headers(options?.headers).get("Impo-Owner"),
      body: options?.body ? JSON.parse(String(options.body)) : undefined,
    });
    return new Response(JSON.stringify({ items: [], nextCursor: null }));
  };
  const api = new ImpoClient("person", async () => "session", fetcher).forOwner("group");
  await getDriveItems(api, "folder", { kind: "photo", author: "member" }, "next+page", new AbortController().signal);
  await createDriveItem(api, { id: "new", kind: "file", attachmentId: "uploaded", parentId: "folder" });
  await undoDriveVersion(api, "item", "undo", "latest", "older");
  assert.deepEqual(requests, [
    { path: "/api/v1/drive/items?parentId=folder&kind=photo&author=member&cursor=next%2Bpage", method: undefined, owner: "group", body: undefined },
    { path: "/api/v1/drive/items", method: "POST", owner: "group", body: { id: "new", kind: "file", attachmentId: "uploaded", parentId: "folder" } },
    { path: "/api/v1/drive/items/item/versions", method: "POST", owner: "group", body: { id: "undo", baseVersionId: "latest", fromVersionId: "older" } },
  ]);
});

test("hide respects the server's permission and protects folders with files", () => {
  const item: DriveItem = {
    id: "item", name: "Folder", parentId: null, kind: "folder", source: "drive", sourceMessageId: null,
    canHide: true, childCount: 0, createdBy: null, createdAt: "", updatedAt: "",
  };
  assert.equal(canHideDriveItem(item), true);
  assert.equal(canHideDriveItem({ ...item, system: "chatFiles" }), false);
  assert.equal(canHideDriveItem({ ...item, childCount: 1 }), false);
  assert.equal(canHideDriveItem({ ...item, kind: "file", canHide: false }), false);
  assert.equal(validDriveName("  Travel photos  "), "Travel photos");
  assert.equal(validDriveName("a/b"), undefined);
  assert.equal(validDriveName("a\\b"), undefined);
  assert.equal(validDriveName("a".repeat(201)), undefined);
});
