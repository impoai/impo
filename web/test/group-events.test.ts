import test from "node:test";
import assert from "node:assert/strict";
import { groupEventMessage, groupEventOf, groupEventText } from "../src/group-events.ts";
import { timelineRules } from "../src/timeline-rows.ts";
import { projectSyncedMessage } from "../src/space-last-message.ts";
import { mayDeleteMainChatMessage } from "../src/group-permissions.ts";
import { messageSyncHeaders } from "../src/api/message-sync-types.ts";

const part = (data: unknown) => [{ type: "data-impo-group-event", data }];
const row = (data: unknown) => ({
  id: "6f9619ff-8b86-4d01-b42d-00cf4fc964ff", role: "system", sequence: 7, text: "", status: "completed",
  createdAt: "2026-12-12T10:00:00.000Z", parts: part(data),
});

test("a Group event is one typed part; anything else is not an event", () => {
  assert.deepEqual(groupEventOf(part({ kind: "joined", userId: "u2" })), { kind: "joined", userId: "u2" });
  assert.deepEqual(groupEventOf(part({ kind: "ownerChanged", userId: "u2" })), { kind: "ownerChanged", userId: "u2" });
  assert.deepEqual(groupEventOf(part({ kind: "renamed", name: "Trip", userId: "u1" })), { kind: "renamed", name: "Trip", userId: "u1" });
  assert.deepEqual(groupEventOf(part({ kind: "renamed", name: "Trip" })), { kind: "renamed", name: "Trip" });
  assert.deepEqual(groupEventOf(part({ kind: "boosted", userId: "u2" })), { kind: "boosted", userId: "u2" });
  assert.equal(groupEventOf(part({ kind: "boosted" })), undefined);
  assert.equal(groupEventOf(part({ kind: "joined" })), undefined);
  assert.equal(groupEventOf(part({ kind: "renamed", name: "" })), undefined);
  assert.equal(groupEventOf(part({ kind: "left", userId: "u2" })), undefined);
  assert.equal(groupEventOf([{ type: "text", text: "hi" }]), undefined);
  assert.equal(groupEventMessage({ role: "user", parts: part({ kind: "joined", userId: "u2" }) }), undefined);
  assert.deepEqual(groupEventMessage({ role: "system", parts: part({ kind: "joined", userId: "u2" }) }), { kind: "joined", userId: "u2" });
});

test("the line reads like iOS: the reader is You, a gone account is Former member, the agent renames by name", () => {
  const me = { name: "Ana", self: true };
  const other = { name: "Ben", self: false };
  assert.equal(groupEventText({ kind: "joined", userId: "u1" }, me, "Impo"), "You joined the group");
  assert.equal(groupEventText({ kind: "joined", userId: "u2" }, other, "Impo"), "Ben joined the group");
  assert.equal(groupEventText({ kind: "ownerChanged", userId: "u1" }, me, "Impo"), "You are now the group owner");
  assert.equal(groupEventText({ kind: "ownerChanged", userId: "u2" }, other, "Impo"), "Ben is now the group owner");
  assert.equal(groupEventText({ kind: "renamed", userId: "u1", name: "Trip" }, me, "Impo"), "You renamed the group to “Trip”");
  assert.equal(groupEventText({ kind: "renamed", userId: "u2", name: "Trip" }, other, "Impo"), "Ben renamed the group to “Trip”");
  assert.equal(groupEventText({ kind: "renamed", name: "Trip" }, undefined, "Lumi"), "Lumi renamed the group to “Trip”");
  assert.equal(groupEventText({ kind: "boosted", userId: "u1" }, me, "Impo"), "You boosted this group");
  assert.equal(groupEventText({ kind: "boosted", userId: "u2" }, other, "Impo"), "Ben boosted this group");
  assert.equal(groupEventText({ kind: "joined", userId: "gone" }, undefined, "Impo"), "Former member joined the group");
  assert.equal(groupEventText({ kind: "joined", userId: "gone" }, { name: "", self: false }, "Impo"), "Former member joined the group");
});

test("a system line is listed only when it is a known event, is never a preview and is never deleted", () => {
  assert.equal(timelineRules.listed(row({ kind: "joined", userId: "u2" })), true);
  assert.equal(timelineRules.listed(row({ kind: "boosted", userId: "u2" })), true);
  assert.equal(timelineRules.listed(row({ kind: "left", userId: "u2" })), false);
  assert.equal(timelineRules.clientId(row({ kind: "joined", userId: "u2" })), undefined);
  assert.equal(projectSyncedMessage(row({ kind: "joined", userId: "u2" }), "u1", "Impo", "Ana", false), undefined);
  assert.equal(mayDeleteMainChatMessage(true, "owner", row({ kind: "joined", userId: "u2" })), false);
});

test("message sync reads ask for system lines together with Impo-Message-Sync", () => {
  assert.deepEqual(messageSyncHeaders, { "Impo-Message-Sync": "1", "Impo-System-Messages": "1" });
});
