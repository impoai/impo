import test from "node:test";
import assert from "node:assert/strict";
import { ApiError, ImpoClient, ownerScope, personalOnly } from "../src/api/client.ts";
import { clearAccountStorage, Outbox } from "../src/api/outbox.ts";
import { queryKeysFor } from "../src/api/sync-logic.ts";
import type { Message } from "../src/api/types.ts";
import {
  activeMembers,
  allow,
  autoEnterFamily,
  callAvailable,
  canChangeRole,
  canDissolve,
  canInvite,
  canRemove,
  canTransferTo,
  confirmingFamilyGate,
  isDissolveFinished,
  authorLabel,
  othersAuthor,
  familyEnabled,
  familyErrorMessage,
  familyRow,
  familyText,
  groupInviteRequired,
  groupMemberCount,
  hasPersonal,
  lostFamilyNotice,
  initials,
  isFamilyOwnerDeletion,
  isManager,
  isOwnerUnavailable,
  memberDetail,
  memberTitle,
  pendingMembers,
  pendingTitle,
  withMemberRole,
  moveGadgetError,
  pageAvailable,
  noRefusals,
  peopleLine,
  refuse,
  settingsText,
  startedBy,
  recordedBy,
  switchFamilies,
  switchRows,
  switchShown,
  validName,
  type Family,
  type FamilyInvite,
  type FamilyMember,
  type OwnerContext,
} from "../src/family.ts";

test("group work uses a kept count while reads refresh and follows active membership", () => {
  const owner = { status: "active", role: "owner" } as FamilyMember;
  const pending = { status: "pending", role: "member" } as FamilyMember;
  const member = { ...pending, status: "active" } as const;
  assert.equal(groupInviteRequired("owner", groupMemberCount(1)), true);
  assert.equal(groupInviteRequired("owner", groupMemberCount(undefined)), false);
  assert.equal(groupInviteRequired("member", 1), false);
  assert.equal(groupInviteRequired(undefined, 1), false);
  assert.equal(groupInviteRequired("owner", groupMemberCount(2, undefined, { members: [owner, pending], at: 1 })), true);
  assert.equal(groupInviteRequired("owner", groupMemberCount(1, { count: 1, at: 1 }, { members: [owner, member], at: 2 })), false);
  assert.equal(groupInviteRequired("owner", groupMemberCount(1, { count: 2, at: 3 }, { members: [owner, pending], at: 2 })), false);
});

// contracts/family.md, the parts a client decides.
const familyId = "7d1f0e2a-3b4c-4d5e-8f60-718293a4b5c6";
const personal: OwnerContext = {
  ownerId: "11111111-1111-4111-8111-111111111111",
  kind: "personal",
  name: "Personal",
  role: null,
};
const smiths: OwnerContext = {
  ownerId: familyId,
  kind: "family",
  name: "The Smiths",
  role: "member",
};

/** Like the browser's Storage: each item is an own key, which clearAccountStorage enumerates. */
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

test("the Family gate is only an explicit true on the profile", () => {
  assert.equal(familyEnabled({ family: true }), true);
  assert.equal(familyEnabled({}), false);
  assert.equal(familyEnabled(undefined), false);
  assert.equal(familyEnabled({ family: "true" } as never), false);
});

function recordingClient(owner?: string, status = 200, body: unknown = {}) {
  const headers: Headers[] = [];
  const api = new ImpoClient(
    "alice",
    async () => "token",
    async (_url, init) => {
      headers.push(new Headers(init?.headers));
      return new Response(JSON.stringify(body), { status });
    },
    "/api/v1",
    owner,
  );
  return { api, headers };
}

test("a Family client sends Impo-Owner on every request; Personal sends none", async () => {
  const family = recordingClient(familyId);
  await family.api.get("/tasks");
  await family.api.mutate("/conversation/messages", { text: "hi" });
  assert.deepEqual(
    family.headers.map((h) => h.get("Impo-Owner")),
    [familyId, familyId],
  );
  const personalClient = recordingClient();
  await personalClient.api.get("/tasks");
  assert.equal(personalClient.headers[0]!.get("Impo-Owner"), null);
  // A switch makes a new client for the same sign-in.
  const switched = personalClient.api.forOwner(familyId);
  assert.equal(switched.account, "alice");
  assert.equal(switched.owner, familyId);
  assert.equal(switched.forOwner(undefined).owner, undefined);
});

test("403 owner_unavailable reports the Family as gone, only for a Family client", async () => {
  const refused = {
    error: { code: "owner_unavailable", message: "Unavailable", retryable: false },
  };
  const family = recordingClient(familyId, 403, refused);
  let told = 0;
  family.api.onOwnerUnavailable = () => told++;
  const error = await family.api.get("/tasks").catch((e) => e);
  assert.equal(told, 1);
  assert.equal(isOwnerUnavailable(error), true);
  const personalClient = recordingClient(undefined, 403, refused);
  personalClient.api.onOwnerUnavailable = () => told++;
  await personalClient.api.get("/tasks").catch(() => {});
  assert.equal(told, 1);
  assert.equal(isOwnerUnavailable(new ApiError("x", 403, "forbidden")), false);
});

test("a lost Family says only that it is no longer available, and leaving says nothing, as on iOS", () => {
  assert.equal(lostFamilyNotice("unavailable"), "This group is no longer available.");
  assert.equal(lostFamilyNotice("left"), undefined);
  // The profile decides; before it answers, the device's kept state does.
  assert.equal(hasPersonal({ onboarded: true }, true), true);
  assert.equal(hasPersonal({ onboarded: false }, false), false);
  assert.equal(hasPersonal(undefined, false), true);
  assert.equal(hasPersonal(undefined, true), false);
  // A refused request's own message is true for everyone; the notice with the switch says the rest.
  assert.equal(familyErrorMessage(new ApiError("x", 403, "owner_unavailable")), "This group is no longer available.");
});

test("a Family that refused this launch is not entered by itself again in this launch", () => {
  const listed = [personal, smiths];
  // Someone with only a Family is put into the first listed, else the one read.
  assert.equal(autoEnterFamily(listed, undefined, noRefusals), familyId);
  assert.equal(autoEnterFamily([personal], { id: chens.ownerId }, noRefusals), undefined);
  assert.equal(autoEnterFamily(undefined, { id: chens.ownerId }, noRefusals), chens.ownerId);
  assert.equal(autoEnterFamily(undefined, null, noRefusals), undefined);

  // A 403 refuses it (any case of the id): not while it is listed, not as the one read.
  const refused = refuse(noRefusals, familyId.toUpperCase());
  assert.equal(autoEnterFamily(listed, undefined, refused), undefined);
  assert.equal(autoEnterFamily([personal], { id: familyId }, refused), undefined);
  // Another Family that did not refuse is still entered.
  assert.equal(autoEnterFamily([personal, smiths, chens], undefined, refused), chens.ownerId);
  // A repeat 403 changes nothing (same set, no new state).
  assert.equal(refuse(refused, familyId), refused);

  // The rest of the launch: /contexts can answer anything, the refused Family stays out.
  let state = noRefusals;
  let entries = 0;
  const read = (contexts: OwnerContext[]) => {
    const enter = autoEnterFamily(contexts, undefined, state);
    if (enter) {
      entries++;
      state = refuse(state, enter); // 403 owner_unavailable
    }
  };
  for (let i = 0; i < 50; i++) read(listed);
  for (let i = 0; i < 50; i++) read([personal, { ...smiths, name: "The Smith family", role: "owner" }]);
  assert.equal(entries, 1);

  // The person's own switch, a join or an offer takes the refusal away; a new 403 records it again.
  const opened = allow(state, familyId.toUpperCase());
  assert.equal(autoEnterFamily(listed, undefined, opened), familyId);
  assert.equal(allow(opened, familyId), opened);
  assert.equal(autoEnterFamily(listed, undefined, refuse(opened, familyId)), undefined);
});

test("local data is keyed by the owner, so a switch never shows another owner's drafts", () => {
  assert.equal(ownerScope("alice"), "alice");
  assert.equal(ownerScope("alice", familyId), `alice~${familyId}`);
  assert.equal(new ImpoClient("alice", async () => "t").scope, "alice");
  assert.equal(
    new ImpoClient("alice", async () => "t", fetch, "/api/v1", familyId).scope,
    `alice~${familyId}`,
  );
  const storage = new MemoryStorage();
  const mine = new Outbox(ownerScope("alice"), "main", storage);
  const ours = new Outbox(ownerScope("alice", familyId), "main", storage);
  assert.notEqual(mine.key, ours.key);
  const command = (id: string) => ({
    path: "/conversation/messages",
    body: { clientMessageId: id },
    createdAt: "2026-11-11T00:00:00Z",
  });
  mine.save(command("a"));
  assert.equal(ours.read(), null);
  ours.save(command("b"));
  storage.setItem(`impo:draft:${encodeURIComponent(`alice~${familyId}`)}:main`, "draft");
  storage.setItem("impo:draft:bob:main", "bob's");
  // Signing out clears the account's drafts in every context, and nobody else's.
  clearAccountStorage("alice", storage as unknown as Storage);
  assert.deepEqual(Object.keys(storage), ["impo:draft:bob:main"]);
});

test("family notices refresh the Family reads, the usage and the invites", () => {
  assert.deepEqual(queryKeysFor("family"), [["family"], ["/usage"]]);
  assert.deepEqual(queryKeysFor("familyInvites"), [["family-invites"]]);
  // The server announces `profile` to everyone whose gate a Family change can open or close.
  assert.deepEqual(queryKeysFor("profile"), [["/profile"], ["personal-profile"], ["/usage"]]);
});

test("a Family read that answers 404 waits for a newer profile read before it offers Try again", () => {
  const gone = new ApiError("gone", 404, "not_found");
  const profile = (dataUpdatedAt: number, isFetching = false, errorUpdatedAt = 0) => ({ dataUpdatedAt, errorUpdatedAt, isFetching });
  // The profile was read before the 404 (a leave on this or another device): read it again and wait.
  assert.equal(confirmingFamilyGate(gone, 200, profile(100)), true);
  assert.equal(confirmingFamilyGate(gone, 200, profile(100, true)), true);
  // A newer read still holds the gate: the error shows, with Try again.
  assert.equal(confirmingFamilyGate(gone, 200, profile(300)), false);
  // A profile read that failed after the 404 ends the wait too, so it never loops.
  assert.equal(confirmingFamilyGate(gone, 200, profile(100, false, 300)), false);
  // Other failures show at once.
  assert.equal(confirmingFamilyGate(new ApiError("later", 503, "family_unavailable"), 200, profile(100)), false);
  assert.equal(confirmingFamilyGate(new Error("offline"), 200, profile(100)), false);
  assert.equal(confirmingFamilyGate(null, 0, profile(100)), false);
});

test("Family names follow the server's rule", () => {
  assert.equal(validName("The Smiths"), "The Smiths");
  assert.equal(validName("  The Smiths  "), "The Smiths");
  assert.equal(validName("   "), undefined);
  assert.equal(validName("x".repeat(60)), "x".repeat(60));
  assert.equal(validName("x".repeat(61)), undefined);
  // Characters, not UTF-16 units.
  assert.equal(validName("🏠".repeat(60)), "🏠".repeat(60));
  assert.equal(validName("a\0b"), undefined);
  assert.equal(initials("Ada Lovelace"), "AL");
  assert.equal(initials("mei"), "M");
  assert.equal(initials("  "), "?");
});

const family: Family = {
  id: familyId,
  name: "The Smiths",
  role: "owner",
  owner: { userId: "u1", name: "Alice", imageUrl: null, self: true },
  members: 2,
  pending: 1,
  createdAt: "2026-11-11T00:00:00Z",
  boosted: false,
  boosts: 0,
};
const ownerRow: FamilyMember = {
  id: "m0",
  status: "active",
  role: "owner",
  boosts: 0,
  person: family.owner,
  contact: null,
  invitedAt: null,
  joinedAt: "2026-11-11T00:00:00Z",
  expiresAt: null,
};
const bob: FamilyMember = {
  id: "m1",
  status: "active",
  role: "member",
  boosts: 0,
  person: { userId: "u2", name: "Bob", imageUrl: null, self: false },
  contact: "bo•••@example.com",
  invitedAt: "2026-11-10T00:00:00Z",
  joinedAt: "2026-11-11T00:00:00Z",
  expiresAt: null,
};
const invite: FamilyMember = {
  id: "i1",
  status: "pending",
  role: "member",
  boosts: 0,
  person: null,
  contact: "ca•••@example.com",
  invitedAt: "2026-11-11T00:00:00Z",
  joinedAt: null,
  expiresAt: "2026-11-25T00:00:00Z",
};

test("Family errors read by their code", () => {
  const error = (code: string, status = 409) => new ApiError("server text", status, code);
  assert.match(familyErrorMessage(error("member_limit")), /up to 10/);
  assert.match(familyErrorMessage(error("family_required")), /Open the group first/);
  assert.equal(familyErrorMessage(error("something_new")), "server text");
  assert.equal(familyErrorMessage(error("family_owner_only", 403)), "server text");
  assert.equal(familyErrorMessage(new ApiError("", 403, "family_owner_only")), "Only the group owner or an admin can do that.");
  assert.equal(isFamilyOwnerDeletion(error("family_owner")), true);
  assert.equal(isFamilyOwnerDeletion(error("family_owner", 403)), false);
  assert.match(moveGadgetError(error("already_family_gadget")), /already in the group/);
  assert.match(moveGadgetError(error("not_found", 404)), /paired this gadget/);
});

test("Group permission refusals preserve the server's message", async () => {
  const examples = [
    {
      path: "/profile", method: "PATCH", status: 403, code: "family_owner_only",
      message: "Only the group owner, Alice, can change Impo's settings in this group.",
    },
    ...["/scheduled-tasks/example", "/connectors/custom/example"].map((path) => ({
      path, method: "PUT", status: 403, code: "author_only",
      message: "Only the person who added this or the group owner can change it.",
    })),
    {
      path: "/vault/logins/example", method: "GET", status: 403, code: "author_only",
      message: "Only the person who saved this login can see or change its password.",
    },
    {
      path: "/family/leave", method: "POST", status: 409, code: "family_owner_cannot_leave",
      message: "Make another member the group owner before you leave, or delete the group.",
    },
  ];

  for (const { path, method, status, code, message } of examples) {
    const api = new ImpoClient("member", async () => "token",
      async () => Response.json({ error: { code, message } }, { status })).forOwner(familyId);
    const request = method === "GET" ? api.get(path) : api.mutate(path, {}, method);
    await assert.rejects(request, (error: unknown) =>
      error instanceof ApiError && error.status === status && error.code === code &&
      error.message === message && familyErrorMessage(error) === message);
  }
});

const typed = (author?: Message["author"]): Message => ({
  id: "u1",
  role: "user",
  sequence: 1,
  text: "Who is picking up the kids?",
  status: "completed",
  createdAt: "2026-11-11T09:00:00Z",
  ...(author ? { author } : {}),
});

test("in a Family someone else's message goes on the left with their picture and name; own and Personal ones keep their side", () => {
  const bobAuthor = { kind: "member" as const, userId: "u2", name: "Bob", imageUrl: "https://faces/bob.png", self: false };
  assert.deepEqual(othersAuthor(typed(bobAuthor), undefined), { kind: "member", name: "Bob", imageUrl: "https://faces/bob.png" });
  // Own messages stay on the right, with no picture and no name.
  assert.equal(othersAuthor(typed({ ...bobAuthor, self: true }), undefined), undefined);
  // A gadget's message: the gadget icon, never a photo.
  assert.deepEqual(
    othersAuthor(typed({ kind: "gadget", pairingId: "p1", name: "Kitchen", self: false }), undefined),
    { kind: "gadget", name: "Kitchen", imageUrl: null },
  );
  // Words said to the gadget are the gadget's too, on the left above their "Said to" caption.
  assert.deepEqual(
    othersAuthor(
      { ...typed({ kind: "gadget", pairingId: "p1", name: "Kitchen", self: false }), parts: [{ type: "data-impo-gadget", data: { origin: "voice" } }] },
      undefined,
    ),
    { kind: "gadget", name: "Kitchen", imageUrl: null },
  );
  // A deleted account: initials of "Former member".
  assert.deepEqual(
    othersAuthor(typed({ kind: "member", userId: null, name: "Former member", imageUrl: null, self: false }), undefined),
    { kind: "member", name: "Former member", imageUrl: null },
  );
  // Agent replies have no side to change.
  assert.equal(othersAuthor({ ...typed(bobAuthor), role: "assistant" }, undefined), undefined);
  // Personal: no author, the right side as today.
  assert.equal(othersAuthor(typed(), undefined), undefined);
  // Gadget sharing's older author shape still needs a shared conversation.
  assert.equal(othersAuthor(typed({ name: "Ann", self: false }), undefined), undefined);
  assert.equal(startedBy(bobAuthor), "Started by Bob");
  assert.equal(startedBy({ ...bobAuthor, self: true }), undefined);
  assert.equal(startedBy(undefined), undefined);
  // A Rewind's list row and detail header share this label: someone else's Family Rewind only.
  assert.equal(recordedBy(bobAuthor), "Recorded by Bob");
  assert.equal(recordedBy({ ...bobAuthor, self: true }), undefined);
  assert.equal(recordedBy(undefined), undefined);
  assert.equal(authorLabel({ name: "  ", self: false }), undefined);
});

test("attempting to create a sixth group shows the server's group limit reason", () => {
  assert.match(familyErrorMessage(new ApiError("Limit", 409, "family_creation_limit")), /5 groups/);
});

test("deleting a group explains who loses content and that deletion is permanent", () => {
  assert.equal(familyText.dissolveWarning, "Deletes everything in this group for everyone. You can't undo this.");
});

test("a repeated dissolve that answers 404 counts as finished; other errors do not", () => {
  assert.equal(isDissolveFinished(new ApiError("gone", 404, "not_found")), true);
  assert.equal(isDissolveFinished(new ApiError("no", 403, "family_owner_only")), false);
  assert.equal(isDissolveFinished(new ApiError("later", 503, "family_unavailable")), false);
  assert.equal(isDissolveFinished(new Error("offline")), false);
});

test("subscription routes always act on the person, even from a Family client", async () => {
  const family = recordingClient(familyId);
  await family.api.get("/subscription/stripe");
  await family.api.mutate("/subscription/stripe/checkout", {});
  await family.api.mutate("/subscription/stripe/portal", {});
  await family.api.get("/subscriptionish");
  await family.api.get("/profile");
  assert.deepEqual(
    family.headers.map((h) => h.get("Impo-Owner")),
    [null, null, null, familyId, familyId],
  );
  for (const path of ["/subscription", "/subscription/apple", "/subscription/google", "/subscription?x=1"])
    assert.equal(personalOnly(path), true, path);
  for (const path of ["/subscriptions-old", "/profile", "/x/subscription"])
    assert.equal(personalOnly(path), false, path);
});

test("Call is offered in Personal only", () => {
  assert.equal(callAvailable(undefined), true);
  assert.equal(callAvailable(familyId), false);
});

const codeInvite: FamilyMember = {
  id: "i2",
  status: "pending",
  role: "member",
  boosts: 0,
  person: null,
  contact: null,
  invitedAt: "2026-11-11T00:00:00Z",
  joinedAt: null,
  expiresAt: "2026-11-25T00:00:00Z",
};
test("the Family owner invites and removes; nobody removes the Family owner or themselves", () => {
  assert.equal(canInvite(family), true);
  assert.equal(canInvite({ ...family, role: "member" }), false);
  assert.equal(canRemove(ownerRow, family), false);
  assert.equal(canRemove(bob, family), true);
  assert.equal(canRemove(invite, family), false);
  assert.equal(canRemove(bob, { ...family, role: "member" }), false);
  assert.equal(canRemove({ ...bob, person: { ...bob.person!, self: true } }, family), false);
  assert.equal(canDissolve(family), true);
  assert.equal(canDissolve({ ...family, role: "member" }), false);
});

test("a group admin manages members like the owner but never transfers, deletes or touches the owner", () => {
  const admin: Family = { ...family, role: "admin" };
  const carol: FamilyMember = { ...bob, id: "m2", role: "admin", person: { ...bob.person!, userId: "u3", name: "Carol" } };
  assert.deepEqual([isManager("owner"), isManager("admin"), isManager("member"), isManager(null), isManager(undefined)],
    [true, true, false, false, false]);
  assert.equal(canInvite(admin), true);
  assert.equal(canRemove(bob, admin), true);
  assert.equal(canRemove(carol, admin), true);
  assert.equal(canRemove(ownerRow, admin), false);
  assert.equal(canChangeRole(bob, admin), true);
  assert.equal(canChangeRole(carol, family), true);
  assert.equal(canChangeRole(ownerRow, admin), false);
  assert.equal(canChangeRole(invite, family), false);
  assert.equal(canChangeRole({ ...carol, person: { ...carol.person!, self: true } }, admin), false);
  assert.equal(canChangeRole(bob, { ...family, role: "member" }), false);
  assert.equal(canTransferTo(bob, family), true);
  assert.equal(canTransferTo(carol, family), true);
  assert.equal(canTransferTo(bob, admin), false);
  assert.equal(canTransferTo(invite, family), false);
  assert.equal(canDissolve(admin), false);
  assert.equal(memberDetail(carol), "Admin");
  assert.deepEqual(withMemberRole([ownerRow, bob], { ...bob, role: "admin" }).map((member) => member.role), ["owner", "admin"]);
});

test("member lists keep owners and joined people and omit pending invitations", () => {
  assert.deepEqual(activeMembers([ownerRow, invite, bob, codeInvite]), [ownerRow, bob]);
  assert.equal(memberTitle(ownerRow), "Alice");
  assert.equal(memberTitle(bob), "Bob");
  assert.equal(memberDetail(ownerRow), "Group owner");
  assert.equal(memberDetail(bob), "Member");
  assert.equal(memberDetail(invite), "Invited");
});

test("pending invites sit after the members, newest first, named by person, then contact", () => {
  const older: FamilyMember = { ...invite, id: "i0", invitedAt: "2026-11-09T00:00:00Z", person: bob.person };
  assert.deepEqual(pendingMembers([ownerRow, older, bob, invite]).map((member) => member.id), ["i1", "i0"]);
  assert.equal(pendingTitle(invite), "ca•••@example.com");
  assert.equal(pendingTitle(older), "Bob");
  assert.equal(pendingTitle({ ...invite, contact: null }), "Impo user");
});

const waiting: FamilyInvite = {
  id: "inv1",
  family: { name: "The Chens" },
  from: { userId: "u9", name: "Lin", imageUrl: null, self: false },
  invitedAt: "2026-11-11T00:00:00Z",
  expiresAt: "2026-11-25T00:00:00Z",
};
const chens: OwnerContext = { ownerId: "9e8d7c6b-5a49-4382-9170-6f5e4d3c2b1a", kind: "family", name: "The Chens", role: "owner" };

test("the switch shows for someone in a Family, or who can start or join one, behind the gate", () => {
  const base = { familyEnabled: true, inFamilyContext: false, families: 0, invite: undefined, canCreate: false };
  assert.equal(switchShown(base), false);
  assert.equal(switchShown({ ...base, familyEnabled: false, families: 1 }), false);
  assert.equal(switchShown({ ...base, families: 1 }), true);
  assert.equal(switchShown({ ...base, inFamilyContext: true }), true);
  assert.equal(switchShown({ ...base, invite: waiting }), true);
  assert.equal(switchShown({ ...base, canCreate: true }), true);
  assert.equal(familyRow(true, waiting, true), undefined);
  assert.equal(familyRow(false, waiting, true), "Lin invited you to The Chens");
  assert.equal(familyRow(false, undefined, true), "Create a Circle");
  assert.equal(familyRow(false, undefined, false), undefined);
  assert.equal(peopleLine(0), "Everyone in it");
  assert.equal(peopleLine(1), "1 person");
  assert.equal(peopleLine(3), "3 people");
});

test("the switch's menu: Personal and each Family with its people; no row about a Family's people, no settings", () => {
  const input = {
    owner: familyId,
    familyOnly: false,
    families: [{ id: familyId, name: "The Smiths" }],
    peopleOf: (family: string) => (family === familyId ? 3 : undefined),
    invite: undefined,
    canCreate: false,
  };
  assert.deepEqual(switchRows(input), [
    { kind: "personal", title: "Personal", detail: "Only you", selected: false },
    { kind: "family", id: familyId, title: "The Smiths", detail: "3 people", selected: true },
  ]);
  assert.deepEqual(
    switchRows({ ...input, owner: undefined }).map((row) => [row.kind, "selected" in row && row.selected]),
    [["personal", true], ["family", false]],
  );
  assert.deepEqual(switchRows({ ...input, invite: waiting }).map((row) => row.kind), ["personal", "family"]);
  assert.deepEqual(switchRows({ ...input, canCreate: true }).map((row) => [row.kind, "detail" in row ? row.detail : row.title]), [
    ["personal", "Only you"],
    ["family", "3 people"],
    ["create", "Create a Circle"],
  ]);
  const several = switchRows({
    ...input,
    owner: undefined,
    families: [{ id: familyId, name: "The Smiths" }, { id: chens.ownerId, name: "The Chens" }],
    canCreate: true,
  });
  assert.deepEqual(several.map((row) => [row.kind, "detail" in row ? row.detail : row.title]), [
    ["personal", "Only you"],
    ["family", "3 people"],
    ["family", "Group"],
    ["create", "Create a Circle"],
  ]);
  const kept = switchRows({
    ...input,
    families: [{ id: familyId, name: "The Smiths" }, { id: chens.ownerId, name: "The Chens" }],
    peopleOf: (family) => ({ [familyId]: 4, [chens.ownerId]: 1 })[family],
  });
  assert.deepEqual(kept.map((row) => "detail" in row && row.detail), ["Only you", "4 people", "1 person"]);
  // Someone with only a Family: no Personal row, and Set up your own Impo.
  assert.deepEqual(switchRows({ ...input, familyOnly: true }).map((row) => row.kind), ["family", "setUp"]);
  // In no Family: the invite that waits, else Create a Family.
  assert.deepEqual(switchRows({ ...input, owner: undefined, families: [], invite: waiting }), [
    { kind: "personal", title: "Personal", detail: "Only you", selected: true },
    { kind: "familyPage", title: "Lin invited you to The Chens" },
  ]);
  assert.deepEqual(switchRows({ ...input, owner: undefined, families: [], canCreate: true }).map((row) => [row.kind, row.title]), [
    ["personal", "Personal"],
    ["familyPage", "Create a Circle"],
  ]);
  assert.deepEqual(switchRows({ ...input, owner: undefined, families: [] }).map((row) => row.kind), ["personal"]);
});

test("the switch lists the contexts, else the Family read, else the open one by its kept name", () => {
  assert.deepEqual(switchFamilies([personal, smiths, chens], null, undefined, undefined), [
    { id: familyId, name: "The Smiths" },
    { id: chens.ownerId, name: "The Chens" },
  ]);
  assert.deepEqual(switchFamilies(undefined, { ...family, name: "Smiths" }, undefined, undefined), [{ id: familyId, name: "Smiths" }]);
  assert.deepEqual(switchFamilies(undefined, undefined, familyId, "Kept"), [{ id: familyId, name: "Kept" }]);
  assert.deepEqual(switchFamilies(undefined, undefined, familyId, undefined), [{ id: familyId, name: "Group" }]);
  assert.deepEqual(switchFamilies([personal], null, undefined, undefined), []);
});

test("member locations and Toymix belong to circles and Rewind stays personal", () => {
  assert.equal(pageAvailable("/toymix", false), false);
  assert.equal(pageAvailable("/toymix", true), true);
  assert.equal(pageAvailable("/rewind", true), false);
  assert.equal(pageAvailable("/rewind", false), true);
  assert.equal(pageAvailable("/rewind/start", true), true);
  assert.equal(pageAvailable("/location", false), false);
  assert.equal(pageAvailable("/location", true), true);
  assert.equal(pageAvailable("/feed", true), false);
});

test("Settings rows name the Family's agent and About while a Family is open", () => {
  assert.equal(settingsText.agent("The Smiths"), "Group agent");
  assert.equal(settingsText.agent(undefined), "Your agent");
  assert.equal(settingsText.about("The Smiths"), "About The Smiths");
  assert.equal(settingsText.about(undefined), "About you");
});
