import test from "node:test";
import assert from "node:assert/strict";
import {
  readRewindStart,
  rewindLengthAllowed,
  rewindLengthCaption,
  rewindLengthLabel,
  rewindStartDefaults,
  rewindStartKey,
  writeRewindStart,
} from "../src/rewind-start.ts";

test("the Start Rewind page opens with the last choices, else 1 hour and Keep audio", () => {
  assert.deepEqual(rewindStartDefaults({ pro: false }), { hours: 1, audio: "keep" });
  assert.deepEqual(rewindStartDefaults({ pro: true, audio: null }), { hours: 1, audio: "keep" });
  assert.deepEqual(rewindStartDefaults({ pro: true, lastHours: 3, audio: "delete" }), {
    hours: 3,
    audio: "delete",
  });
  assert.deepEqual(rewindStartDefaults({ pro: true, lastHours: 8, audio: "keep" }), {
    hours: 8,
    audio: "keep",
  });
  assert.equal(rewindStartDefaults({ pro: true, lastHours: 4 }).hours, 1);
});

test("a free plan never opens above 1 hour and marks the longer lengths Pro", () => {
  assert.equal(rewindStartDefaults({ pro: false, lastHours: 8 }).hours, 1);
  assert.equal(rewindStartDefaults({ pro: false, lastHours: 2, audio: "delete" }).audio, "delete");
  assert.equal(rewindLengthAllowed(1, false), true);
  assert.equal(rewindLengthAllowed(2, false), false);
  assert.equal(rewindLengthAllowed(8, true), true);
  assert.equal(rewindLengthLabel(1, false), "1 hour");
  assert.equal(rewindLengthLabel(3, false), "3 hours · Pro");
  assert.equal(rewindLengthLabel(3, true), "3 hours");
  assert.match(rewindLengthCaption(false), /Impo Pro allows up to 8 hours\.$/);
  assert.doesNotMatch(rewindLengthCaption(true), /Pro/);
});

test("the last length, audio choice and consent are kept per account on this device", () => {
  const values = new Map<string, string>();
  const storage = {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => void values.set(key, value),
  };
  assert.deepEqual(readRewindStart(storage, "user_a"), { consent: false });
  writeRewindStart(storage, "user_a", { hours: 2, consent: true });
  assert.deepEqual(readRewindStart(storage, "user_a"), { hours: 2, consent: true });
  assert.deepEqual(readRewindStart(storage, "user_b"), { consent: false });
  writeRewindStart(storage, "user_b", { hours: 1, audio: "delete", consent: true });
  assert.deepEqual(readRewindStart(storage, "user_b"), { hours: 1, audio: "delete", consent: true });
  values.set(rewindStartKey("user_b"), "not json");
  assert.deepEqual(readRewindStart(storage, "user_b"), { consent: false });
  values.set(rewindStartKey("user_b"), JSON.stringify({ hours: "8", audio: "bad", consent: "yes" }));
  assert.deepEqual(readRewindStart(storage, "user_b"), { hours: undefined, consent: false });
  assert.deepEqual(readRewindStart(undefined, "user_a"), { consent: false });
  const refusing = {
    setItem: () => {
      throw new Error("blocked");
    },
  };
  assert.doesNotThrow(() => writeRewindStart(refusing, "user_a", { hours: 1, consent: true }));
});
