import assert from "node:assert/strict";
import test from "node:test";
import { togglePersonalityChoice } from "../src/personality";

test("a Personality choice adds a line and removes only its sentence", () => {
  const sentence = "Be warm and encouraging.";
  assert.equal(togglePersonalityChoice("Call me boss.", sentence), `Call me boss.\n${sentence}`);
  assert.equal(togglePersonalityChoice("Call me boss.\n", sentence), `Call me boss.\n${sentence}`);
  assert.equal(togglePersonalityChoice(`${sentence}\nCall me boss.\n${sentence}`, sentence), "Call me boss.");
  assert.equal(togglePersonalityChoice(`${sentence}\n${sentence} Call me boss.`, sentence), " Call me boss.");
});
