import assert from "node:assert/strict";
import { test } from "node:test";
import { socialMessage } from "../src/social-sign-in";

const clerk = (failure: unknown) => `clerk:${(failure as Error).message}`;

test("a cancelled Desktop flow says so", () => {
  assert.equal(socialMessage(new Error("Clerk: OAuth flow was cancelled."), clerk), "Sign-in was cancelled. Try again when you're ready.");
});

test("a provider refusal reads as a cancellation", () => {
  assert.equal(socialMessage({ code: "oauth_access_denied", message: "denied" }, clerk), "Sign-in was cancelled. Try again when you're ready.");
});

test("the Desktop callback timeout asks to try again", () => {
  assert.equal(socialMessage(new Error("Clerk: OAuth callback timed out."), clerk), "Sign-in took too long. Try again.");
});

test("other failures keep Clerk's message", () => {
  assert.equal(socialMessage(new Error("Network down"), clerk), "clerk:Network down");
});
