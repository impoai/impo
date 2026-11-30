import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { ApiError, ImpoClient, ownerScope, personalOnly } from "../src/api/client.ts";
import { clearAccountStorage, Outbox } from "../src/api/outbox.ts";
import { queryKeysFor } from "../src/api/sync-logic.ts";
import type { Message } from "../src/api/types.ts";
import {
  allow,
  autoEnterFamily,
  callAvailable,
  canCreateFamily,
  canDissolve,
  canInvite,
  canLeave,
  canRemove,
  confirmingFamilyGate,
  isDissolveFinished,
  authorLabel,
  othersAuthor,
  familyEnabled,
  familyErrorMessage,
  familyRow,
  familySettingsShown,
  familyText,
  hasPersonal,
  lostFamilyNotice,
  initials,
  inviteMessage,
  isFamilyOwnerDeletion,
  isOwnerUnavailable,
  mayJoin,
  memberDetail,
  memberTitle,
  moveGadgetError,
  pageAvailable,
  noRefusals,
  peopleLine,
  refuse,
  seatsLeft,
  settingsText,
  spaceNavigation,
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

test("a lost Family never tells someone with only a Family that they are back in Personal", () => {
  // Personal set up: the notice says where they are now.
  assert.equal(lostFamilyNotice("unavailable", true), "This group is no longer available. You're back in Personal.");
  assert.equal(lostFamilyNotice("left", true), "You're back in Personal.");
  // Only a Family (joined by code, never set up Impo): nothing to be back in.
  assert.equal(lostFamilyNotice("unavailable", false), "This group is no longer available.");
  assert.equal(lostFamilyNotice("left", false), undefined);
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
  assert.equal(autoEnterFamily([personal], { id: chens.ownerId }, noRefusals), chens.ownerId);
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

test("family notices refresh the Family reads and the invites", () => {
  assert.deepEqual(queryKeysFor("family"), [["family"]]);
  assert.deepEqual(queryKeysFor("familyInvites"), [["family-invites"]]);
  // The server announces `profile` to everyone whose gate a Family change can open or close.
  assert.deepEqual(queryKeysFor("profile"), [["/profile"], ["personal-profile"]]);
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
};
const ownerRow: FamilyMember = {
  id: "m0",
  status: "active",
  role: "owner",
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
  person: null,
  contact: "ca•••@example.com",
  invitedAt: "2026-11-11T00:00:00Z",
  joinedAt: null,
  expiresAt: "2026-11-25T00:00:00Z",
};

test("Family errors read by their code", () => {
  const error = (code: string, status = 409) => new ApiError("server text", status, code);
  assert.match(familyErrorMessage(error("member_limit")), /up to 10/);
  assert.match(familyErrorMessage(error("family_owner_cannot_leave")), /Delete the group/);
  assert.match(familyErrorMessage(error("family_required")), /Open the group first/);
  assert.equal(familyErrorMessage(error("something_new")), "server text");
  assert.equal(isFamilyOwnerDeletion(error("family_owner")), true);
  assert.equal(isFamilyOwnerDeletion(error("family_owner", 403)), false);
  assert.match(moveGadgetError(error("already_family_gadget")), /already in the group/);
  assert.match(moveGadgetError(error("not_found", 404)), /paired this gadget/);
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

test("Create a Family shows when the server says so, also for a super admin already in one", () => {
  assert.equal(canCreateFamily({ family: null, canCreate: true }), true);
  // An invitee or a former member passes the gate through someone else's Family only.
  assert.equal(canCreateFamily({ family: null, canCreate: false }), false);
  // The server does not say; the client does not guess.
  assert.equal(canCreateFamily({ family: null }), false);
  assert.equal(canCreateFamily(undefined), false);
  // Several Families (contracts/family.md): a super admin in one can create another.
  assert.equal(canCreateFamily({ family: { id: "f" } as never, canCreate: true }), true);
  // One Family each, except a super admin.
  assert.equal(mayJoin(false, false), true);
  assert.equal(mayJoin(true, false), false);
  assert.equal(mayJoin(true, true), true);
});

test("joining or creating a Family says that location is shared, in the same words as iOS and Android", () => {
  assert.equal(familyText.locationTitle, "Your location:");
  assert.equal(
    familyText.locationDetail("The Smiths"),
    "everyone in The Smiths sees where you are when you open The Smiths on your phone, and where you went while its Home is open. You can turn off Share my location in Group settings.",
  );
  assert.equal(
    familyText.locationDetail("the group"),
    "everyone in the group sees where you are when you open the group on your phone, and where you went while its Home is open. You can turn off Share my location in Group settings.",
  );
  assert.match(
    readFileSync(new URL("../src/FamilySettings.tsx", import.meta.url), "utf8"),
    /"Your group sees where you are when you open the group on your phone, and where you went while its Home is open\."/,
  );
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
  person: null,
  contact: null,
  invitedAt: "2026-11-11T00:00:00Z",
  joinedAt: null,
  expiresAt: "2026-11-25T00:00:00Z",
};
const day = (iso: string) => iso.slice(0, 10);

test("the Family owner invites and removes; nobody removes the Family owner or themselves", () => {
  assert.equal(canInvite(family), true);
  assert.equal(canInvite({ ...family, role: "member" }), false);
  assert.equal(canRemove(ownerRow, family), false);
  assert.equal(canRemove(bob, family), true);
  assert.equal(canRemove(invite, family), true);
  assert.equal(canRemove(bob, { ...family, role: "member" }), false);
  assert.equal(canRemove({ ...bob, person: { ...bob.person!, self: true } }, family), false);
  assert.equal(canLeave(family), false);
  assert.equal(canLeave({ ...family, role: "member" }), true);
  assert.equal(canDissolve(family), true);
  assert.equal(canDissolve({ ...family, role: "member" }), false);
});

test("member rows name the person, the contact an invite went to, else a code invite", () => {
  assert.equal(memberTitle(ownerRow), "Alice");
  assert.equal(memberTitle(bob), "Bob");
  assert.equal(memberTitle(invite), "ca•••@example.com");
  assert.equal(memberTitle(codeInvite), "Invite with a code");
  assert.equal(memberDetail(ownerRow), "Group owner");
  assert.equal(memberDetail(bob), "Member");
  assert.equal(memberDetail(codeInvite, day), "Expires 2026-11-25");
  assert.equal(memberDetail({ ...codeInvite, expiresAt: null }, day), "Invited");
});

test("ten members and invites fill a Family; the Family owner is not counted", () => {
  const others = (n: number) => Array.from({ length: n }, (_, i) => ({ ...bob, id: `m${i}` }));
  assert.equal(seatsLeft([ownerRow, bob, invite]), 8);
  assert.equal(seatsLeft([ownerRow, ...others(10)]), 0);
  assert.equal(seatsLeft([ownerRow, ...others(11)]), 0);
});

test("the invite message makes sense to someone who never heard of Impo, with the link and the code", () => {
  const text = inviteMessage("Mei", "The Lins", "KMTQ-7H2C", "Nov 25, 2026");
  assert.match(text, /^Mei invited you to join “The Lins” on Impo/);
  assert.match(text, /Tap to join: https:\/\/impo\.ai\/join\/KMTQ-7H2C/);
  assert.match(text, /type KMTQ-7H2C\./);
  assert.match(text, /good until Nov 25, 2026\.$/);
  assert.match(inviteMessage(" ", "The Lins", "KMTQ-7H2C"), /^You're invited to join/);
  assert.match(inviteMessage("Mei", "The Lins", "KMTQ-7H2C"), /The code works once\.$/);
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
  assert.equal(familyRow(false, undefined, true), "Create a group");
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
    shownFamily: familyId,
    people: 3,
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
    ["create", "Create a group"],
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
    ["create", "Create a group"],
  ]);
  // Someone with only a Family: no Personal row, and Set up your own Impo.
  assert.deepEqual(switchRows({ ...input, familyOnly: true }).map((row) => row.kind), ["family", "setUp"]);
  // In no Family: the invite that waits, else Create a Family.
  assert.deepEqual(switchRows({ ...input, owner: undefined, families: [], invite: waiting }), [
    { kind: "personal", title: "Personal", detail: "Only you", selected: true },
    { kind: "familyPage", title: "Lin invited you to The Chens" },
  ]);
  assert.deepEqual(switchRows({ ...input, owner: undefined, families: [], canCreate: true }).map((row) => [row.kind, row.title]), [
    ["personal", "Personal"],
    ["familyPage", "Create a group"],
  ]);
  assert.deepEqual(switchRows({ ...input, owner: undefined, families: [] }).map((row) => row.kind), ["personal"]);
});

test("the group settings button shows only while a Family is open and the reader's role in it is owner", () => {
  const owned: OwnerContext = { ...smiths, role: "owner" };
  assert.equal(familySettingsShown(familyId, [personal, owned], undefined, null), true);
  assert.equal(familySettingsShown(familyId.toUpperCase(), [personal, owned], undefined, null), true);
  assert.equal(familySettingsShown(familyId, [personal, smiths], undefined, null), false);
  assert.equal(familySettingsShown(chens.ownerId, [personal, smiths, chens], undefined, null), true);
  assert.equal(familySettingsShown(familyId, [personal, smiths, chens], undefined, null), false);
  assert.equal(familySettingsShown(familyId, undefined, undefined, undefined), false);
  assert.equal(familySettingsShown(familyId, undefined, undefined, null), false);
  assert.equal(familySettingsShown(familyId, [{ ...smiths, role: null }], undefined, undefined), false);
  assert.equal(familySettingsShown(undefined, [personal, owned], "owner", family), false);
});

test("the group settings role: this launch's contexts, else the kept role before they answer, else the open Family read", () => {
  const owned: OwnerContext = { ...smiths, role: "owner" };
  assert.equal(familySettingsShown(familyId, [personal, smiths], "owner", family), false);
  assert.equal(familySettingsShown(familyId, [personal, owned], "member", { ...family, role: "member" }), true);
  assert.equal(familySettingsShown(familyId, undefined, "owner", undefined), true);
  assert.equal(familySettingsShown(familyId, undefined, "owner", { ...family, role: "member" }), true);
  assert.equal(familySettingsShown(familyId, undefined, "member", family), false);
  assert.equal(familySettingsShown(familyId, undefined, undefined, family), true);
  assert.equal(familySettingsShown(familyId, undefined, undefined, { ...family, role: "member" }), false);
  assert.equal(familySettingsShown(chens.ownerId, undefined, undefined, family), false);
  assert.equal(familySettingsShown(familyId, [personal], "owner", null), false);
  assert.equal(familySettingsShown(familyId, [personal], "member", family), true);
  assert.equal(familySettingsShown(familyId, [{ ...smiths, role: null }], "owner", { ...family, role: "member" }), false);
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

test("a Family's navigation has Home (the map) and Photo Recap, and no Rewind; pages of the other space open Main Chat", () => {
  assert.deepEqual(spaceNavigation(false).main, ["/", "/gadgets", "/rewind", "/feed"]);
  assert.deepEqual(spaceNavigation(true).main, ["/", "/gadgets", "/location", "/feed"]);
  assert.deepEqual(spaceNavigation(true).dock, ["/", "/location", "/feed"]);
  assert.equal(spaceNavigation(true).photos, "Photo Recap");
  assert.equal(spaceNavigation(false).photos, "Photo Recap");
  assert.equal(spaceNavigation(false).photos, "Photo Recap");
  assert.equal(spaceNavigation(true).group, "Group space");
  assert.equal(spaceNavigation(true).rewind, false);
  assert.equal(pageAvailable("/rewind", true), false);
  assert.equal(pageAvailable("/rewind", false), true);
  assert.equal(pageAvailable("/location", false), false);
  assert.equal(pageAvailable("/location", true), true);
  assert.equal(pageAvailable("/feed", true), true);
});

test("Personal's phone dock is Main Chat, the Rewind page and Moments; Gadgets is in the More menu under Main Chat", () => {
  for (const inFamily of [false, true]) {
    const { main, dock } = spaceNavigation(inFamily);
    assert.equal(dock.length, 3);
    assert.equal(dock[0], "/");
    assert.equal(dock[2], "/feed");
    assert.ok(!dock.includes("/gadgets"));
    assert.deepEqual(main.slice(0, 2), ["/", "/gadgets"]);
    assert.ok(dock.every((path) => main.includes(path)));
  }
  assert.deepEqual(spaceNavigation(false).dock, ["/", "/rewind", "/feed"]);
  const app = readFileSync(new URL("../src/App.tsx", import.meta.url), "utf8");
  assert.doesNotMatch(app, /label="Open Rewind"/);
  assert.match(app, /\{nav\.map\(\(entry\) => \[\s*item\(entry\),\s*entry\.to === "\/feed" && \(\s*<BrowserNavItem/);
  assert.match(app, /\{nav\.map\(\(entry\) => \[\s*sideItem\(entry\),\s*entry\.to === "\/feed" && \(\s*<BrowserNavItem/);
});

test("Settings rows name the Family's agent and About while a Family is open", () => {
  assert.equal(settingsText.agent("The Smiths"), "Group agent");
  assert.equal(settingsText.agent(undefined), "Your agent");
  assert.equal(settingsText.about("The Smiths"), "About The Smiths");
  assert.equal(settingsText.about(undefined), "About you");
  assert.equal(settingsText.agentNameQuestion("The Smiths"), "What should the group call its agent?");
  assert.equal(settingsText.familyDetail(family, 0, false), "The Smiths · 2 people");
  assert.equal(settingsText.familyDetail(null, 1, true), "You have a group invite");
  assert.equal(settingsText.familyDetail(null, 0, true), "Create a group to share a chat, Moments and gadgets");
  assert.equal(settingsText.familyDetail(null, 0, false), "Join a group with an invite code");
});
