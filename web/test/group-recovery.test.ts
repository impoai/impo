import test from "node:test";
import assert from "node:assert/strict";
import { ImpoClient, ownerScope } from "../src/api/client";
import { Outbox } from "../src/api/outbox";
import { discardGroupChatDrafts, groupChatWork, restoredGroup, retryGroupChat, unlistedChatGroups } from "../src/group-recovery";
import { forgetFamily, noSpaces, readSpaces, rememberGroupRecovery, writeSpaces } from "../src/spaces";
import type { OwnerContext } from "../src/family";

const original = "4e789972-fde4-4a20-a9f5-37470b06ae4b";
const other = "c7b88efa-1138-46a2-ab81-da1638cc0fbc";
const group: OwnerContext = { ownerId: original, name: "Team", kind: "family", role: "member" };
const draftKey = (account: string, owner?: string) => `impo:draft:${encodeURIComponent(ownerScope(account, owner))}:main`;

function keptStorage() {
  const data = new Map<string, string>();
  return {
    get length() { return data.size; },
    getItem: (key: string) => data.get(key) ?? null,
    setItem: (key: string, value: string) => { data.set(key, value); },
    removeItem: (key: string) => { data.delete(key); },
    key: (index: number) => Array.from(data.keys())[index] ?? null,
  };
}

test("lost Group recovery preserves the name separately from membership and can be read after restart", () => {
  const storage = keptStorage();
  const before = { ...noSpaces, families: { [original]: { name: group.name, people: [] } } };
  writeSpaces("reader", forgetFamily(rememberGroupRecovery(before, original.toUpperCase()), original), storage);
  const after = readSpaces("reader", storage);
  assert.deepEqual(after.families, {});
  assert.deepEqual(after.recoveryGroups, { [original]: group.name });
  assert.equal(readSpaces("other-account", storage).recoveryGroups, undefined);
  assert.equal(restoredGroup([{ ...group, ownerId: other }], original), undefined);
  assert.equal(restoredGroup([group], original.toUpperCase()), group);
});

test("confirmed discard removes only this Group's pending work and keeps admitted messages", () => {
  const storage = keptStorage();
  const outbox = new Outbox(ownerScope("reader", original), "main", storage);
  const admitted = { command: { receipt: { messageId: "accepted" } } };
  const delivery = outbox.key.replace("outbox:", "delivery:");
  outbox.save({ path: "/family/main-chat/messages", body: { clientMessageId: "queued" }, createdAt: "2026-12-10" });
  storage.setItem(delivery, JSON.stringify([admitted, { command: {} }]));
  storage.setItem(draftKey("reader", original), "unsent");
  storage.setItem(draftKey("reader", other), "other group");
  storage.setItem(draftKey("reader"), "Personal");
  storage.setItem(draftKey("other-account", original), "other account");
  assert.deepEqual(groupChatWork(storage, "reader", original), { queued: ["main"], drafts: 1 });
  assert.deepEqual(unlistedChatGroups(storage, "reader", [other.toUpperCase()]), [original]);
  discardGroupChatDrafts(storage, "reader", original);
  assert.deepEqual(groupChatWork(storage, "reader", original), { queued: [], drafts: 0 });
  assert.equal(storage.getItem(delivery), JSON.stringify([admitted]));
  assert.equal(storage.getItem(draftKey("reader", other)), "other group");
  assert.equal(storage.getItem(draftKey("reader")), "Personal");
  assert.equal(storage.getItem(draftKey("other-account", original)), "other account");
});

test("Group retry reuses the same owner and client message ID while leaving Personal alone", async () => {
  const storage = keptStorage();
  const command = { path: "/family/main-chat/messages", body: { clientMessageId: "queued", text: "hi" }, createdAt: "2026-12-10" };
  const pending = new Outbox(ownerScope("reader", original), "main", storage);
  const personal = new Outbox("reader", "main", storage);
  pending.save(command);
  personal.save({ ...command, path: "/conversation/messages" });
  const posts: Array<{ path: string; owner: string | null; body: unknown }> = [];
  const api = new ImpoClient("reader", async () => "synthetic", async (url, request) => {
    posts.push({ path: String(url), owner: new Headers(request?.headers).get("Impo-Owner"), body: JSON.parse(String(request?.body)) });
    return Response.json({ messageId: "accepted", sequence: 1, text: "hi" });
  });
  const restored = restoredGroup([group], original);
  assert.ok(restored);
  await retryGroupChat(api, restored, storage);
  assert.deepEqual(posts, [{ path: "/api/v1/family/main-chat/messages", owner: original, body: command.body }]);
  assert.equal(pending.read(), null);
  assert.equal(personal.read()?.body.clientMessageId, "queued");
});
