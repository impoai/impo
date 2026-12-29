import assert from "node:assert/strict";
import test from "node:test";
import { groupPermissions, mayDeleteMainChatMessage } from "../src/group-permissions";

test("group owners can manage other authors' resources without taking ownership of the content", () => {
  const owner = groupPermissions("group", "owner");
  const member = groupPermissions("group", "member");
  assert.equal(owner.editsAgent, true);
  assert.equal(owner.managesItem({ self: false }), true);
  assert.equal(owner.ownsItem({ self: false }), false);
  assert.equal(member.editsAgent, false);
  assert.equal(member.managesItem({ self: true }), true);
  assert.equal(member.managesItem({ self: false }), false);
  assert.equal(groupPermissions("group", undefined).editsAgent, false);
  const admin = groupPermissions("group", "admin");
  assert.equal(admin.editsAgent, true);
  assert.equal(admin.managesItem({ self: false }), true);
  assert.equal(admin.ownsItem({ self: false }), false);
});

test("Main Chat deletion follows the current role and the message author", () => {
  const reply = { role: "assistant", status: "completed", id: "8d4fcddc-ec71-4551-a874-0063ed298020", sequence: 2 };
  const own = { ...reply, role: "user", author: { name: "Member", self: true } };
  assert.equal(mayDeleteMainChatMessage(false, undefined, reply), true);
  assert.equal(mayDeleteMainChatMessage(true, "owner", reply), true);
  assert.equal(mayDeleteMainChatMessage(true, "member", reply), false);
  assert.equal(mayDeleteMainChatMessage(true, "admin", reply), true);
  assert.equal(mayDeleteMainChatMessage(true, "admin", { ...own, author: { ...own.author, self: false } }), true);
  assert.equal(mayDeleteMainChatMessage(true, "member", own), true);
  assert.equal(mayDeleteMainChatMessage(true, "member", { ...own, author: { ...own.author, self: false } }), false);
  assert.equal(mayDeleteMainChatMessage(true, undefined, own), false);
  assert.equal(mayDeleteMainChatMessage(false, undefined, { ...own, id: "pending", sequence: 1 }), false);
  assert.equal(mayDeleteMainChatMessage(false, undefined, { ...own, sequence: 0 }), false);
});

test("placement and ownership also gate Delete for a running reply", () => {
  const running = { role: "assistant", status: "streaming", id: "8d4fcddc-ec71-4551-a874-0063ed298020", sequence: 2 };
  assert.equal(mayDeleteMainChatMessage(false, undefined, running), true);
  assert.equal(mayDeleteMainChatMessage(true, "owner", running), true);
  assert.equal(mayDeleteMainChatMessage(true, "member", running), false);
  assert.equal(mayDeleteMainChatMessage(true, undefined, running), false);
  assert.equal(mayDeleteMainChatMessage(true, "owner", { ...running, sequence: 0 }), false);
  assert.equal(mayDeleteMainChatMessage(true, "owner", { ...running, id: "reply:local" }), false);
});
