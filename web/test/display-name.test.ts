import assert from "node:assert/strict";
import test from "node:test";
import { needsDisplayName, signInDisplayName, validDisplayName } from "../src/display-name";

test("the name step requires a profile answer and a name that is empty after trimming", () => {
  assert.equal(needsDisplayName(undefined), false);
  assert.equal(needsDisplayName({}), true);
  assert.equal(needsDisplayName({ displayName: " \t " }), true);
  assert.equal(needsDisplayName({ displayName: " Mei " }), false);
});

test("the provider can suggest either or both names", () => {
  assert.equal(signInDisplayName(" Mei ", " Lin "), "Mei Lin");
  assert.equal(signInDisplayName(undefined, " Lin "), "Lin");
  assert.equal(signInDisplayName(null, " "), "");
});

test("the saved name is trimmed and fits the profile API limit", () => {
  assert.equal(validDisplayName("  Mei 林 "), "Mei 林");
  assert.equal(validDisplayName(" "), undefined);
  assert.equal(validDisplayName("Mei\0Lin"), undefined);
  assert.equal(validDisplayName("🌱".repeat(50)), "🌱".repeat(50));
  assert.equal(validDisplayName("🌱".repeat(51)), undefined);
});
