import test from "node:test";
import assert from "node:assert/strict";
import {
  forwardItems,
  itemKey,
  itemStates,
  mergeItem,
  withItem,
  withStar,
} from "../src/feed-items.ts";
import type { Brief, FeedCard } from "../src/api/types.ts";

const item = (id: string, completed: boolean, revision: number): FeedCard => ({
  id,
  intent: "reply",
  completed,
  revision,
  style: "",
  eyebrow: "",
  title: id,
  body: "",
  bullets: [],
  sourceIds: [],
  links: [],
});
const brief = (id: string, ...items: FeedCard[]): Brief => ({
  id,
  kind: "morning",
  localDate: "2026-10-26",
  scheduledAt: "2026-10-26T08:00:00Z",
  label: "Morning",
  status: "completed",
  createdAt: "2026-10-26T08:00:00Z",
  sources: [],
  content: { cards: items },
});
const state = (briefs: Brief[], briefId: string, itemId: string) =>
  itemStates(briefs).get(itemKey(briefId, itemId));

test("the higher revision wins; an equal one takes the arrival; a pending toggle shows its value", () => {
  const known = { completed: true, revision: 3 };
  assert.equal(mergeItem(known, { completed: false, revision: 2 }), known);
  const same = { completed: false, revision: 3 };
  assert.equal(mergeItem(known, same), same);
  assert.deepEqual(mergeItem(known, { completed: false, revision: 4 }, true), {
    completed: true,
    revision: 4,
  });
  assert.deepEqual(mergeItem(undefined, same), same);
});

test("a read that started before a check-mark write keeps the written state", () => {
  const known = [brief("b1", item("i1", true, 2), item("i2", false, 0))];
  const stale = [brief("b1", item("i1", false, 1), item("i2", false, 0))];
  const merged = forwardItems(known, stale);
  assert.deepEqual(state(merged, "b1", "i1"), { completed: true, revision: 2 });
  // Another device's later change is taken.
  const later = [brief("b1", item("i1", false, 3), item("i2", true, 1))];
  assert.deepEqual(state(forwardItems(known, later), "b1", "i1"), {
    completed: false,
    revision: 3,
  });
  // Nothing changed: the fresh briefs keep their identity.
  assert.equal(forwardItems(known, known)[0], known[0]);
  // A toggle still being sent keeps its value over a read.
  const wanted = new Map([[itemKey("b1", "i2"), true]]);
  assert.deepEqual(state(forwardItems(known, stale, wanted), "b1", "i2"), {
    completed: true,
    revision: 0,
  });
});

test("a toggle and its answer set only that item", () => {
  const briefs = [brief("b1", item("i1", false, 1), item("i2", false, 0))];
  const toggled = withItem(briefs, "b1", "i1", { completed: true });
  assert.deepEqual(state(toggled, "b1", "i1"), {
    completed: true,
    revision: 1,
  });
  assert.equal(
    toggled[0].content!.cards[1],
    briefs[0].content!.cards[1],
  );
  const answered = withItem(toggled, "b1", "i1", {
    completed: true,
    revision: 2,
  });
  assert.deepEqual(state(answered, "b1", "i1"), {
    completed: true,
    revision: 2,
  });
  // The answer to the first of two quick toggles keeps the second one's value on screen.
  const second = withItem(
    answered,
    "b1",
    "i1",
    { completed: false, revision: 2 },
    false,
  );
  assert.deepEqual(
    state(
      withItem(second, "b1", "i1", { completed: true, revision: 3 }, false),
      "b1",
      "i1",
    ),
    { completed: false, revision: 3 },
  );
  // An item listed under two dates keeps its higher revision.
  assert.deepEqual(state([...briefs, ...answered], "b1", "i1"), {
    completed: true,
    revision: 2,
  });
});

test("a star shows on the card in every post that shows it and leaves other posts untouched", () => {
  const a = brief("a", item("card", false, 0)),
    b = brief("b", item("card", false, 0)),
    other = brief("c", item("card", false, 0));
  other.content!.cards[0]!.id = "other";
  const [starredA, starredB, untouched] = withStar([a, b, other], "card", true);
  assert.equal(starredA!.content!.cards[0]!.starred, true);
  assert.equal(starredB!.content!.cards[0]!.starred, true);
  assert.equal(untouched, other);
  assert.equal(
    withStar([starredA!], "card", false)[0]!.content!.cards[0]!.starred,
    false,
  );
});
