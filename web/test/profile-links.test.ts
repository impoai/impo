import test from "node:test";
import assert from "node:assert/strict";
import { filledLinks, needsLinksPrompt } from "../src/profile-links";

test("filledLinks keeps trimmed, non-empty links only", () => {
  assert.deepEqual(
    filledLinks({
      github: " octocat ",
      x: "",
      linkedin: "   ",
      website: "a.com",
    }),
    { github: "octocat", website: "a.com" },
  );
});

test("the links prompt asks once, only after onboarding and without links", () => {
  const base = { onboarded: true, mode: "Balanced" as const };
  assert.equal(
    needsLinksPrompt({ ...base, linksPrompted: false, links: {} }),
    true,
  );
  assert.equal(
    needsLinksPrompt({ ...base, linksPrompted: true, links: {} }),
    false,
  );
  assert.equal(
    needsLinksPrompt({ ...base, linksPrompted: false, links: { github: "a" } }),
    false,
  );
  // An older server sends no flag: unknown never asks.
  assert.equal(needsLinksPrompt({ ...base }), false);
  assert.equal(
    needsLinksPrompt({ ...base, onboarded: false, linksPrompted: false }),
    false,
  );
});
