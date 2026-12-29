import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { ApiError } from "../src/api/client.ts";
import type { SpentUsage, Usage } from "../src/api/types.ts";
import type { MyBoosts } from "../src/boosts.ts";
import {
  boostAnswer,
  boostEffect,
  boostEffectText,
  boostIsMain,
  lightMode,
  receiptCallsForRead,
  usageAfterReceipt,
  usageNoteDue,
  usageNoteKey,
  usageNoteLinks,
  usageNoteShows,
  usageNoteText,
  usageWhy,
  usageWhyText,
  type BoostEffect,
} from "../src/group-usage.ts";

type Case<T> = { name: string } & T;
const fixture = JSON.parse(readFileSync(new URL("../../contracts/fixtures/group-usage.json", import.meta.url), "utf8")) as {
  actions: Case<{ spent: SpentUsage; personal: boolean; group: boolean }>[];
  header: Case<{ usage: Usage | null; now: string; light: boolean }>[];
  receipt: Case<{ usage: Usage | null; spent: SpentUsage | null; shownFor: string | null; now: string; read: boolean; note: boolean }>[];
  note: Case<{ resetsAt: string; usage: Usage | null; readAfter: boolean; now: string; shows: boolean }>[];
  link: Case<{ mine: MyBoosts | null; resetsAt: string; now: string; link: boolean }>[];
  effect: Case<{ usage: Usage; now: string; why: string | null; effect: BoostEffect | null; main?: boolean }>[];
  answer: Case<{ status: number; code: string; ownBefore: number; ownAfter: number | null; result: string }>[];
};

for (const { name, spent, personal, group } of fixture.actions)
  test(`receipt action: ${name}`, () => {
    const seen = { now: Date.parse("2026-12-16T09:00:00.000Z"), usage: undefined, shownFor: null };
    const receipt = { submissionId: "own", spentUsage: spent };
    const accept = (inGroup: boolean, shownFor: string | null = null) =>
      usageAfterReceipt({ text: "hello" }, receipt, { ...seen, inGroup, shownFor });
    assert.equal(!!accept(false)?.note, personal);
    assert.equal(!!accept(true)?.note, group);
    assert.equal(accept(false)?.read, false);
    assert.equal(accept(false, spent.resetsAt)?.note, undefined);
  });

for (const { name, usage, now, light } of fixture.header)
  test(`header: ${name}`, () => assert.equal(lightMode(usage ?? undefined, Date.parse(now)), light));

for (const { name, usage, spent, shownFor, now, read, note } of fixture.receipt)
  test(`receipt: ${name}`, () => {
    assert.equal(receiptCallsForRead(usage ?? undefined, spent ?? undefined, Date.parse(now)), read);
    assert.equal(usageNoteDue(spent ?? undefined, shownFor, Date.parse(now)), note);
  });

test("a request to a gadget changes nothing, also when an older server sends spentUsage for it", () => {
  const resetsAt = "2026-12-21T08:00:00.000Z", now = Date.parse("2026-12-16T09:00:00.000Z");
  const receipt = { submissionId: "s-1", spentUsage: { lighterModel: true, resetsAt } };
  const seen = { usage: undefined, shownFor: null, now, inGroup: true };
  const gadgetTarget = { pairingId: "p-1", scope: "family" };
  for (const body of [{ text: "lights on", gadgetTarget }, { text: "lights on", gadgetTarget, addressedTo: "agent" }]) {
    assert.equal(usageAfterReceipt(body, receipt, seen), undefined);
    assert.equal(usageAfterReceipt(body, { submissionId: "s-1" }, { ...seen, usage: { percent: 100, resetsAt, boosts: 1 } as Usage }), undefined);
  }
});

test("a question to Impo arms the note by every way to ask", () => {
  const resetsAt = "2026-12-21T08:00:00.000Z", now = Date.parse("2026-12-16T09:00:00.000Z");
  const spentUsage: SpentUsage = { lighterModel: true, resetsAt }, seen = { usage: undefined, shownFor: null, now, inGroup: true };
  for (const body of [{ text: "plan the ride", addressedTo: "agent" }, { text: "@impo plan the ride" }, { text: "/skill ride" }, { mimeType: "audio/webm" }])
    assert.deepEqual(usageAfterReceipt(body, { submissionId: "s-2", spentUsage }, seen),
      { note: { ...spentUsage, submissionId: "s-2", askedAt: now }, read: true });
  assert.deepEqual(usageAfterReceipt({ text: "@impo more" }, { submissionId: "s-3" }, seen), { note: undefined, read: false },
    "the next question takes the note away");
});

for (const { name, resetsAt, usage, readAfter, now, shows } of fixture.note)
  test(`note: ${name}`, () => assert.equal(usageNoteShows({ resetsAt }, usage ?? undefined, readAfter, Date.parse(now)), shows));

for (const { name, mine, resetsAt, now, link } of fixture.link)
  test(`note link: ${name}`, () => assert.equal(usageNoteLinks(mine ?? undefined, resetsAt, Date.parse(now)), link));

for (const { name, usage, now, why, effect, main } of fixture.effect)
  test(`Boost page: ${name}`, () => {
    const found = boostEffect(usage, Date.parse(now));
    assert.deepEqual(found ?? null, effect);
    assert.equal(usageWhy(usage, Date.parse(now)) ?? null, why);
    if (main !== undefined) assert.equal(boostIsMain(found), main);
  });

for (const { name, status, code, ownBefore, ownAfter, result } of fixture.answer)
  test(`after a refused or lost Boost: ${name}`, () =>
    assert.equal(boostAnswer(new ApiError("", status, code), ownBefore, ownAfter ?? undefined), result));

test("a request that never reached the server has no answer, so the second read decides", () => {
  assert.equal(boostAnswer(new TypeError("fetch failed"), 0, 1), "placed");
  assert.equal(boostAnswer(new TypeError("fetch failed"), 0, 0), "error");
});

test("the note is kept per account and Group, whatever the case of the Group's id", () => {
  assert.equal(usageNoteKey("alice", "AB-1"), usageNoteKey("alice", "ab-1"));
  assert.notEqual(usageNoteKey("alice", "ab-1"), usageNoteKey("bob", "ab-1"));
});

test("the words name the weekly allowance and never credits, a model or a number of images", () => {
  const resetsAt = "2026-12-21T08:00:00.000Z";
  assert.equal(usageNoteText({ lighterModel: true, resetsAt }, "en-US", "UTC"),
    "This group reached its weekly limit, so a lighter model replied. The limit resets Monday 8:00 AM.");
  assert.equal(usageNoteText({ lighterModel: false, resetsAt }, "en-US", "UTC"),
    "This group reached its weekly limit, so images are paused. The limit resets Monday 8:00 AM.");
  assert.deepEqual(boostEffectText({ kind: "first", times: 4, power: "choose" }), {
    title: "The first Boost gives this group 4× its weekly allowance",
    details: ["Your personal allowance stays the same.", "The owner or an admin can then choose Power."],
  });
  assert.deepEqual(boostEffectText({ kind: "one", what: "images", left: 74, first: { times: 4, power: "chosen" } }), {
    title: "The first Boost should restore images",
    details: ["It also gives this group 4× its weekly allowance.", "Your personal allowance stays the same.",
      "This group has chosen Power, which works while the group is Boosted."],
  });
  assert.deepEqual(boostEffectText({ kind: "one", what: "both", left: 43 }), {
    title: "One more Boost should restore Power and images",
    details: ["With one more Boost, about 57% of this week's allowance would be used."],
  });
  assert.deepEqual(boostEffectText({ kind: "available", what: "both", left: 94 }), {
    title: "Power and images are available",
    details: ["With one more Boost, about 6% of this week's allowance would be used."],
  });
  assert.deepEqual(boostEffectText({ kind: "more", what: "both", needed: 2, powerOnly: true }), {
    title: "It takes about 2 more Boosts to restore Power and images",
    details: ["With one, Power works but images do not."],
  });
  const words = fixture.effect.flatMap(({ usage, now }) => {
    const effect = boostEffect(usage, Date.parse(now));
    const text = effect && boostEffectText(effect);
    return [text?.title, ...(text?.details ?? []), usageWhyText(usage, Date.parse(now))];
  });
  assert.doesNotMatch(words.join("\n"), /credit|DeepSeek|Claude|Kimi|\d+ images/i);
});
