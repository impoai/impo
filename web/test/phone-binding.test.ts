import assert from "node:assert/strict";
import { test } from "node:test";
import { clerkMessage } from "../src/PhoneBinding";

const refused = (code: string) => ({ errors: [{ code, longMessage: "Clerk's own words" }] });

test("a country without text codes has its own sentence", () => {
  assert.equal(clerkMessage(refused("unsupported_country_code")), "Text codes aren't available in this country.");
});

test("a code without a sentence keeps Clerk's words", () => {
  assert.equal(clerkMessage(refused("something_new")), "Clerk's own words");
});
