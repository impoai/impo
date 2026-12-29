import test from "node:test";
import assert from "node:assert/strict";
import { ApiError } from "../src/api/client.ts";
import {
  boostEnds,
  boosterDetail,
  boosters,
  comingBoost,
  movableBoosts,
  boostFailure,
  boostIntroKey,
  boostOffer,
  boostStateText,
  boostTime,
  groupBoosted,
  leaveBoostLine,
  ownBoostsOn,
  placedGroupName,
  showsBoostIntro,
  stoppable,
  type Boost,
  type MyBoosts,
} from "../src/boosts.ts";
import { keepContexts, keepJoinedFamily, keptGroupContexts, noSpaces, readSpaces, writeSpaces } from "../src/spaces.ts";
import type { FamilyMember, OwnerContext } from "../src/family.ts";

const group = "8f1c2a6e-5b7d-4c3e-9a1f-0d2e3b4c5a6f";
const person = (userId: string, name: string, self = false) => ({ userId, name, imageUrl: null, self });
const boost = (id: string, userId: string, name: string, endsAt: string | null = null, self = false): Boost =>
  ({ id, person: person(userId, name, self), since: "2026-12-14T08:00:00.000Z", endsAt });
const member = (boosts: number, self = false, status: "active" | "pending" = "active"): FamilyMember => ({
  id: `m${boosts}${self}`, status, role: "member", boosts, person: person(self ? "me" : "lei", self ? "Ana" : "Lei", self),
  contact: null, invitedAt: null, joinedAt: null, expiresAt: null,
});

class MemoryStorage {
  private values = new Map<string, string>();
  getItem(key: string) { return this.values.get(key) ?? null; }
  setItem(key: string, value: string) { this.values.set(key, value); }
  removeItem(key: string) { this.values.delete(key); }
}

test("the badge reads /contexts first, then the open Group's GET /family, then the kept look; Personal has none", () => {
  const listed: OwnerContext[] = [{ ownerId: group.toUpperCase(), kind: "family", name: "Trip", role: "member", boosted: true }];
  const kept = keepContexts(noSpaces, [{ ownerId: group, kind: "family", name: "Trip", role: "member", boosted: false }]);
  assert.equal(groupBoosted(group, listed, { id: group, boosted: false }, kept), true);
  assert.equal(groupBoosted(group, [], { id: group, boosted: false }, kept), false);
  assert.equal(groupBoosted(group, undefined, { id: "other", boosted: true }, kept), false);
  assert.equal(groupBoosted(group, undefined, undefined, noSpaces), undefined);
  assert.equal(groupBoosted(undefined, listed, { id: group, boosted: true }, kept), undefined);
});

test("the Boosted state is kept with the spaces, so a cold start draws the badge before /contexts answers", () => {
  const storage = new MemoryStorage();
  const kept = keepContexts(noSpaces, [{ ownerId: group, kind: "family", name: "Trip", role: "member", boosted: true }]);
  writeSpaces("alice", kept, storage);
  const restored = readSpaces("alice", storage);
  assert.equal(restored.families[group]?.boosted, true);
  assert.equal(keptGroupContexts(restored)[0]?.boosted, true);
  const unknown = keepContexts(restored, [{ ownerId: group, kind: "family", name: "Trip", role: "member" }]);
  assert.equal(unknown.families[group]?.boosted, true);
  const lost = keepContexts(restored, [{ ownerId: group, kind: "family", name: "Trip", role: "member", boosted: false }]);
  assert.equal(lost.families[group]?.boosted, false);
  const created = keepJoinedFamily(noSpaces, {
    id: group, name: "Trip", role: "owner", owner: person("me", "Ana", true), members: 1, pending: 0,
    createdAt: "2026-12-14T08:00:00.000Z", boosted: true, boosts: 1,
  });
  assert.equal(created.families[group]?.boosted, true);
});

test("one person's two Boosts are one booster row with 2 Boosts, in the server's order", () => {
  const rows = boosters([boost("b1", "lei", "Lei"), boost("b2", "me", "Ana", null, true), boost("b3", "lei", "Lei")]);
  assert.deepEqual(rows.map((row) => [row.person.name, row.count]), [["Lei", 2], ["Ana", 1]]);
  assert.equal(boosterDetail(rows[0]!), "2 Boosts");
  assert.equal(boosterDetail(rows[1]!), "");
});

test("a booster row says Ends only when every one of its Boosts is ending", () => {
  const ends = "2026-12-21T00:00:00.000Z";
  const [ending] = boosters([boost("b1", "lei", "Lei", ends)]);
  assert.match(boosterDetail(ending!), /^Ends /);
  const [mixed] = boosters([boost("b1", "lei", "Lei", ends), boost("b2", "lei", "Lei")]);
  assert.equal(mixed!.endsAt, null);
  assert.equal(boosterDetail(mixed!), "2 Boosts");
  assert.equal(boostEnds(ends, "en-US", "UTC"), "Ends Monday 12:00 AM");
  assert.equal(boostTime({ since: "2026-12-14T08:00:00.000Z", endsAt: ends }, "en-US", "UTC"), "Ends Monday 12:00 AM");
  assert.match(boostTime({ since: "2026-12-14T08:00:00.000Z", endsAt: null }, "en-US", "UTC"), /^Since /);
});

test("the reader's part follows mine: Free opens the paywall, a free Boost offers Boost, none free says in use", () => {
  const placed = [{ id: "p1", ownerId: group.toUpperCase(), name: "Trip", picture: null, since: "2026-12-14T08:00:00.000Z", endsAt: null },
    { id: "p2", ownerId: "other", name: null, picture: null, since: "2026-12-14T08:00:00.000Z", endsAt: "2026-12-21T00:00:00.000Z" }];
  const free: MyBoosts = { total: 0, free: 0, placed: [] };
  assert.deepEqual(boostOffer(free), { kind: "paywall" });
  assert.deepEqual(boostOffer({ total: 2, free: 1, placed: placed.slice(0, 1) }), { kind: "boost", free: 1, total: 2 });
  assert.deepEqual(boostOffer({ total: 2, free: 0, placed }), { kind: "inUse" });
  assert.deepEqual(ownBoostsOn({ total: 2, free: 0, placed }, group).map((row) => row.id), ["p1"]);
  assert.equal(stoppable(placed[0]!), true);
  assert.equal(stoppable(placed[1]!), false);
  assert.equal(placedGroupName(placed[0]!), "Trip");
  assert.equal(placedGroupName(placed[1]!), "Deleted group");
});

test("a Boost refused for the plan opens the paywall, one refused for no free Boost says in use", () => {
  assert.equal(boostFailure(new ApiError("Pro", 402, "subscription_required", false)), "paywall");
  assert.equal(boostFailure(new ApiError("In use", 409, "no_free_boost", false)), "inUse");
  assert.equal(boostFailure(new ApiError("Gone", 404, "not_found", false)), "other");
  assert.equal(boostFailure(new Error("offline")), "other");
});

test("leave and remove add the Boost line only when that person has a Boost on the Group", () => {
  assert.equal(leaveBoostLine([member(1, true)], "self"), "Your Boost here keeps counting until the group's weekly reset.");
  assert.equal(leaveBoostLine([member(0, true)], "self"), undefined);
  assert.equal(leaveBoostLine(undefined, member(2)), "Their Boost here keeps counting until the group's weekly reset.");
  assert.equal(leaveBoostLine(undefined, member(0)), undefined);
  assert.equal(leaveBoostLine(undefined, member(1, false, "pending")), undefined);
});

test("the state line is Boosted · n or Not boosted", () => {
  assert.equal(boostStateText(true, 2), "Boosted · 2");
  assert.equal(boostStateText(true), "Boosted");
  assert.equal(boostStateText(false, 0), "Not boosted");
});

test("the Boost intro is due once per account, in a Group, when no create flow is open", () => {
  assert.equal(boostIntroKey("user_1"), "impo:boost-intro:user_1");
  assert.equal(showsBoostIntro(group, "user_1", false, false), true);
  assert.equal(showsBoostIntro(group, "user_1", true, false), false);
  assert.equal(showsBoostIntro(undefined, "user_1", false, false), false);
  assert.equal(showsBoostIntro(group, "user_1", false, true), false);
  assert.equal(showsBoostIntro(group, "", false, false), false);
});

test("a Boost on another Group can move here, and its row says where it goes and when", () => {
  const placed = (id: string, ownerId: string, name: string) =>
    ({ id, ownerId, name, picture: null, since: "2026-12-14T09:00:00.000Z", endsAt: null as string | null });
  const mine: MyBoosts = { total: 2, free: 0, placed: [
    { ...placed("b1", "other", "Lins"), endsAt: "2026-12-28T00:00:00.000Z", next: { id: "b9", ownerId: group.toUpperCase(), name: "Trip" } },
    placed("b2", group, "Trip"),
  ] };
  assert.deepEqual(movableBoosts(mine, group).map(({ id }) => id), ["b1"]);
  assert.equal(comingBoost(mine, group)?.next?.id, "b9");
  assert.equal(comingBoost(mine, "other"), undefined);
  assert.match(boostTime(mine.placed[0], "en-US", "UTC"), /^Moves to Trip Monday 12:00/);
});
