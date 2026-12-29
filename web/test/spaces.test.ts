import test from "node:test";
import assert from "node:assert/strict";
import { clearAccountStorage } from "../src/api/outbox.ts";
import { switchRows, type FamilyMember, type OwnerContext } from "../src/family.ts";
import { mergeGroupActivity } from "../src/group-activity";
import {
  drawnLook,
  familyOnlyProfile,
  keepBrowserAvailability,
  keepContexts,
  keepFamily,
  keepGroupActivity,
  keepFlags,
  keepJoinedFamily,
  keepMembers,
  keepOwner,
  keptRole,
  keptGroupContexts,
  launchOwner,
  lookPeople,
  noSpaces,
  readSpaces,
  spacesKey,
  stillListed,
  takenByProfile,
  writeSpaces,
  type KeptSpaces,
} from "../src/spaces.ts";

// contracts/family-everyday.md, The switch's look: the parts a client decides; the same cases as iOS and Android.

const smiths = "7d1f0e2a-3b4c-4d5e-8f60-718293a4b5c6";
const chens = "9e8d7c6b-5a49-4382-9170-6f5e4d3c2b1a";

test("Browser availability stays with its owner and survives a background look refresh", () => {
  let kept = keepBrowserAvailability(noSpaces, undefined, true);
  kept = keepBrowserAvailability(kept, smiths, true);
  kept = keepBrowserAvailability(kept, chens, false);
  assert.equal(kept.personal?.browserEnabled, true);
  assert.equal(kept.families[smiths].browserEnabled, true);
  assert.equal(kept.families[chens].browserEnabled, false);
  assert.equal(keepBrowserAvailability(kept, smiths, true), kept);
  kept = keepBrowserAvailability(kept, smiths, false);
  assert.equal(kept.personal?.browserEnabled, true);
  assert.equal(kept.families[smiths].browserEnabled, false);
});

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

const person = (name: string, self = false, imageUrl: string | null = null) => ({
  userId: `u_${name}`,
  name,
  imageUrl,
  self,
});
const member = (name: string, status: "active" | "pending" = "active", self = false): FamilyMember => ({
  id: `m_${name}`,
  status,
  role: "member",
  boosts: 0,
  person: status === "active" ? person(name, self, `https://img.example/${name}.png`) : null,
  contact: null,
  invitedAt: null,
  joinedAt: null,
  expiresAt: null,
});
const context = (ownerId: string, name: string): OwnerContext => ({ ownerId, kind: "family", name, role: "member" });

test("a cold Group column keeps server order and newer activity across reloads", () => {
  const storage = new MemoryStorage();
  const third = "aa123456-a123-4123-a123-a123456789ab";
  const contexts = [
    context(smiths, "The Smiths"),
    { ...context(chens, "The Chens"), lastActivityAt: "2026-12-05T08:00:00Z" },
    context(third, "The Lins"),
  ];
  const initial = keepContexts(keepFamily(noSpaces, third, { name: "The Lins" }), contexts);
  const ordered = (spaces: KeptSpaces, owner?: string) => {
    const kept = keptGroupContexts(spaces);
    return switchRows({
      owner, familyOnly: false, families: kept.map(({ ownerId, name }) => ({ id: ownerId, name })),
      groupActivity: mergeGroupActivity(undefined, kept), invite: undefined, canCreate: false,
    }).map((row) => row.kind === "family" ? row.id : row.kind);
  };
  assert.deepEqual(ordered(initial, third), ["personal", chens, smiths, third]);
  const active = keepGroupActivity(initial, new Map([[third, Date.parse("2026-12-05T09:00:00Z")]]));
  writeSpaces("alice", keepContexts(active, contexts), storage);
  const restored = readSpaces("alice", storage);
  assert.deepEqual(ordered(restored, smiths), ["personal", third, chens, smiths]);
  assert.deepEqual(ordered(restored, chens), ordered(restored, smiths));
  assert.deepEqual(keptGroupContexts(readSpaces("bob", storage)), []);
});

test("a redeem answer opens a new member's Group before any follow-up reads", () => {
  const joined = keepJoinedFamily(noSpaces, {
    id: smiths, name: "The Smiths", role: "member", owner: person("Ann"),
    members: 2, pending: 0, createdAt: "2026-12-05T01:00:00Z", boosted: true, boosts: 1,
  });
  assert.equal(launchOwner(joined), smiths);
  assert.equal(joined.ready, true);
  assert.equal(joined.switch, true);
  assert.equal(keptRole(joined, smiths), "member");
  assert.deepEqual(drawnLook(smiths, joined, {}), {
    kind: "family", name: "The Smiths", count: 2, people: [], known: false,
  });
});

test("last known chat modes survive reload for their own Group only", () => {
  const storage = new MemoryStorage();
  const first = keepFamily(noSpaces, smiths, { familyChat: false });
  const both = keepFamily(first, chens, { familyChat: true });
  writeSpaces("alice", both, storage);
  const restored = readSpaces("alice", storage);
  assert.equal(restored.families[smiths]?.familyChat, false);
  assert.equal(restored.families[chens]?.familyChat, true);
  assert.deepEqual(readSpaces("bob", storage).families, {});
});

test("a Family's look is up to nine people who joined, the reader first", () => {
  const people = lookPeople([member("Ann"), member("Bo"), member("Me", "active", true), member("Cy", "pending"), member("Di"), member("Ed"),
    member("Fa"), member("Go"), member("Hu"), member("Ida"), member("Jo")]);
  assert.deepEqual(
    people.map((p) => p.name),
    ["Me", "Ann", "Bo", "Di", "Ed", "Fa", "Go", "Hu", "Ida"],
  );
  assert.equal(people[0]!.imageUrl, "https://img.example/Me.png");
});

test("the switch draws only the open space's own look; with none the slot stays empty", () => {
  const kept: KeptSpaces = {
    ...noSpaces,
    families: { [smiths]: { name: "The Smiths", people: [{ name: "Ann", imageUrl: null }] } },
  };
  assert.deepEqual(drawnLook(undefined, kept, {}), { kind: "personal", known: true });
  assert.deepEqual(drawnLook(undefined, noSpaces, {}), { kind: "personal", known: true });
  // A Family: its kept faces at once, then the members read; never Personal's look.
  assert.deepEqual(drawnLook(smiths, kept, {}), {
    kind: "family",
    name: "The Smiths",
    people: [{ name: "Ann", imageUrl: null }],
    known: true,
  });
  const read = drawnLook(smiths.toUpperCase(), kept, { members: [member("Me", "active", true)], familyName: "Smiths" });
  assert.equal(read.kind, "family");
  assert.deepEqual(read.kind === "family" && read.people.map((p) => p.name), ["Me"]);
  assert.equal(read.kind === "family" && read.name, "Smiths");
  // A Family never seen on this device: its name if a read gave it, and an empty picture slot.
  assert.deepEqual(drawnLook(chens, kept, { familyName: "The Chens" }), {
    kind: "family",
    name: "The Chens",
    people: [],
    known: false,
  });
});

test("the kept spaces belong to one account and survive a reload; unreadable data is no data", () => {
  const storage = new MemoryStorage();
  let spaces = keepOwner(noSpaces, smiths);
  spaces = keepFlags(spaces, { switch: true, ready: true });
  spaces = keepFamily(spaces, smiths, { name: "The Smiths", members: [member("Me", "active", true)] });
  writeSpaces("alice", spaces, storage);
  const read = readSpaces("alice", storage);
  assert.deepEqual(read, spaces);
  assert.equal(launchOwner(read), smiths);
  storage.setItem(spacesKey("alice"), JSON.stringify({ ...spaces, personal: { name: "Robin", avatarIndex: 6, browserEnabled: true } }));
  assert.deepEqual(readSpaces("alice", storage).personal, { browserEnabled: true });
  assert.deepEqual(readSpaces("bob", storage), noSpaces, "another account keeps its own");
  storage.setItem(spacesKey("alice"), "{not json");
  assert.deepEqual(readSpaces("alice", storage), noSpaces);
  // A picture that is not a web address is not kept: it would never be drawn.
  storage.setItem(spacesKey("alice"), JSON.stringify({ families: { [smiths]: { people: [{ name: "Ann", imageUrl: "javascript:x" }] } } }));
  assert.deepEqual(readSpaces("alice", storage).families[smiths]!.people, [{ name: "Ann", imageUrl: null }]);
  const broken = {
    getItem: () => {
      throw new Error("blocked");
    },
    setItem: () => {
      throw new Error("blocked");
    },
    removeItem: () => {},
  };
  assert.deepEqual(readSpaces("alice", broken), noSpaces);
  assert.doesNotThrow(() => writeSpaces("alice", spaces, broken));
});

test("a group keeps its faces and people count after a switch, and a reload; never known is no count", () => {
  const storage = new MemoryStorage();
  const members = [member("Ann"), member("Bo"), member("Me", "active", true), member("Cy", "pending"), member("Di"), member("Ed")];
  let spaces = keepFamily(noSpaces, smiths, { name: "The Smiths", members });
  spaces = keepContexts(keepOwner(spaces, chens), [context(smiths, "The Smiths"), context(chens, "The Chens")]);
  writeSpaces("alice", spaces, storage);
  const read = readSpaces("alice", storage);
  assert.equal(read.families[smiths]!.count, 5);
  const smithsLook = drawnLook(smiths, read, { familyName: "The Smiths" });
  assert.equal(smithsLook.kind === "family" && smithsLook.count, 5);
  assert.deepEqual(smithsLook.kind === "family" && smithsLook.people.map((p) => p.name), ["Me", "Ann", "Bo", "Di"]);
  assert.equal(smithsLook.known, true);
  const chensLook = drawnLook(chens, read, { familyName: "The Chens" });
  assert.deepEqual(chensLook, { kind: "family", name: "The Chens", people: [], known: false });
  const live = drawnLook(chens, read, { members: [member("Me", "active", true), member("Lin")] });
  assert.equal(live.kind === "family" && live.count, 2);
  assert.equal(keepFamily(read, smiths, { name: "The Smiths" }).families[smiths]!.count, 5);
  storage.setItem(spacesKey("alice"), JSON.stringify({ families: { [smiths]: { people: [{ name: "Ann" }] }, [chens]: { people: [], count: -1 } } }));
  const older = readSpaces("alice", storage);
  assert.deepEqual(older.families[smiths], { people: [{ name: "Ann", imageUrl: null }] });
  assert.deepEqual(older.families[chens], { people: [] });
});

test("a members read is kept for the group it is about: the open one, or in Personal the group GET /family names", () => {
  const people = [member("Me", "active", true), member("Ann"), member("Bo")];
  const inPersonal = keepMembers(noSpaces, undefined, smiths, people);
  assert.equal(inPersonal.families[smiths]!.count, 3);
  assert.deepEqual(inPersonal.families[smiths]!.people.map((p) => p.name), ["Me", "Ann", "Bo"]);
  const open = keepMembers(noSpaces, chens, smiths, people);
  assert.equal(open.families[chens]!.count, 3);
  assert.equal(open.families[smiths], undefined);
  assert.equal(keepMembers(noSpaces, undefined, undefined, people), noSpaces);
  assert.equal(keepMembers(inPersonal, undefined, smiths, people), inPersonal);
});

test("an unchanged read keeps the same object, so nothing is written again", () => {
  const spaces = noSpaces;
  assert.equal(keepFlags(spaces, { switch: false }), spaces);
  assert.equal(keepOwner(spaces, undefined), spaces);
  const family = keepFamily(spaces, smiths, { name: "The Smiths", role: "member" });
  assert.equal(keepFamily(family, smiths, { name: "The Smiths" }), family);
  assert.equal(keepContexts(family, [context(smiths, "The Smiths")]), family);
});

test("this launch's reads only take away: a closed gate or an unlisted Family opens Personal", () => {
  const kept = keepFlags(keepOwner(noSpaces, smiths), { switch: true, familyOnly: true });
  // `family: true` changes nothing.
  assert.equal(takenByProfile(kept, { family: true }), kept);
  // The gate closed: the Family, the switch and the Family-only mode go.
  const closed = takenByProfile(kept, {});
  assert.equal(closed.owner, undefined);
  assert.equal(closed.switch, false);
  assert.equal(closed.familyOnly, false);
  // A profile read never adds the switch by itself.
  assert.equal(takenByProfile(noSpaces, { family: true }).switch, false);
  assert.equal(stillListed(smiths, [context(smiths.toUpperCase(), "The Smiths")]), true);
  assert.equal(stillListed(smiths, [context(chens, "The Chens")]), false);
  assert.equal(stillListed(undefined, []), true, "Personal is always listed");
  // The contexts rename kept Families and drop the ones no longer listed.
  const two = keepFamily(keepFamily(noSpaces, smiths, { name: "Smiths" }), chens, { name: "The Chens" });
  const after = keepContexts(two, [context(smiths, "The Smiths")]);
  assert.deepEqual(Object.keys(after.families), [smiths]);
  assert.equal(after.families[smiths]!.name, "The Smiths");
});

test("the reader's role in each Family is kept from the contexts, survives a reload and goes with the Family", () => {
  const storage = new MemoryStorage();
  const owned: OwnerContext = { ...context(smiths, "The Smiths"), role: "owner" };
  let spaces = keepContexts(noSpaces, [owned, context(chens, "The Chens")]);
  assert.equal(keptRole(spaces, smiths), "owner");
  assert.equal(keptRole(spaces, smiths.toUpperCase()), "owner");
  assert.equal(keptRole(spaces, chens), "member");
  assert.equal(keptRole(spaces, undefined), undefined);
  spaces = keepFamily(spaces, smiths, { name: "Smiths", members: [member("Me", "active", true)] });
  assert.equal(keptRole(spaces, smiths), "owner");
  writeSpaces("alice", spaces, storage);
  const read = readSpaces("alice", storage);
  assert.deepEqual(read, spaces);
  assert.equal(keptRole(read, smiths), "owner");
  assert.equal(keptRole(read, chens), "member");
  assert.equal(keptRole(keepContexts(spaces, [context(smiths, "The Smiths")]), smiths), "member");
  assert.equal(keptRole(keepContexts(spaces, [{ ...owned, role: null }]), smiths), "owner");
  const dropped = keepContexts(spaces, [owned]);
  assert.deepEqual(Object.keys(dropped.families), [smiths]);
  assert.equal(keptRole(dropped, chens), undefined);
  assert.equal(keptRole(keepContexts(spaces, []), smiths), undefined);
});

test("kept spaces written before the role still load, without a role", () => {
  const storage = new MemoryStorage();
  storage.setItem(
    spacesKey("alice"),
    JSON.stringify({ owner: smiths, switch: true, families: { [smiths]: { name: "The Smiths", people: [{ name: "Ann", imageUrl: null }] } } }),
  );
  const old = readSpaces("alice", storage);
  assert.equal(old.owner, smiths);
  assert.equal(old.switch, true);
  assert.deepEqual(old.families[smiths], { name: "The Smiths", people: [{ name: "Ann", imageUrl: null }] });
  assert.equal(keptRole(old, smiths), undefined);
  storage.setItem(spacesKey("alice"), JSON.stringify({ families: { [smiths]: { people: [], role: "editor" } } }));
  assert.deepEqual(readSpaces("alice", storage).families[smiths], { people: [] });
  storage.setItem(spacesKey("alice"), JSON.stringify({ families: { [smiths]: { people: [], role: "admin" } } }));
  assert.equal(keptRole(readSpaces("alice", storage), smiths), "admin");
  assert.equal(keptRole(keepContexts(old, [{ ...context(smiths, "The Smiths"), role: "owner" }]), smiths), "owner");
});

test("someone who joined with a code and never set up Impo has only the Family", () => {
  assert.equal(familyOnlyProfile({ family: true, onboarded: false }), true);
  assert.equal(familyOnlyProfile({ family: true, onboarded: true }), false);
  assert.equal(familyOnlyProfile({ onboarded: false }), false, "outside the gate it is ordinary setup");
});

test("signing out drops the account's kept looks and nobody else's", () => {
  const storage = new MemoryStorage();
  writeSpaces("alice", keepOwner(noSpaces, smiths), storage);
  writeSpaces("bob", keepOwner(noSpaces, chens), storage);
  clearAccountStorage("alice", storage as unknown as Storage);
  assert.deepEqual(readSpaces("alice", storage), noSpaces);
  assert.equal(readSpaces("bob", storage).owner, chens);
});
