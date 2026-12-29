import test from "node:test";
import assert from "node:assert/strict";
import { expectedError, redactEvent } from "../src/error-reporting-filter.ts";
import { ApiError, ImpoClient } from "../src/api/client.ts";

test("an HTML gateway error uses generic user text and keeps the status for diagnostics", async () => {
  const api = new ImpoClient("account", async () => "fixture-token", async () =>
    new Response("<h1>502 Bad Gateway</h1>", { status: 502 }));
  await assert.rejects(api.get("/profile"), (error: unknown) => {
    assert.ok(error instanceof ApiError);
    assert.equal(error.message, "Impo couldn't complete the request. Try again.");
    assert.equal(error.status, 502);
    assert.equal(error.retryable, true);
    assert.deepEqual(redactEvent({ type: undefined }, error).tags, { "http.status_code": 502 });
    return true;
  });
});

test("aborts, expired sign-ins and network drops are not reported", () => {
  for (const desktop of [false, true]) {
    assert.equal(expectedError(new DOMException("The user aborted a request.", "AbortError"), desktop), true);
    assert.equal(expectedError(new DOMException("signal timed out", "TimeoutError"), desktop), true);
    assert.equal(expectedError(new ApiError("Please sign in again.", 401, "unauthorized", false), desktop), true);
    assert.equal(expectedError(new ApiError("Impo is unreachable."), desktop), true);
    for (const message of ["Failed to fetch", "NetworkError when attempting to fetch resource.", "Load failed"])
      assert.equal(expectedError(new TypeError(message), desktop), true);
  }
});

test("server failures, other TypeErrors and non-errors are still reported", () => {
  assert.equal(expectedError(new ApiError("Server error", 500, "internal", true), false), false);
  assert.equal(expectedError(new ApiError("Forbidden", 403, "forbidden", false), false), false);
  assert.equal(expectedError(new TypeError("Cannot read properties of undefined (reading 'id')"), false), false);
  // Only the browser's exact network message counts, not one that merely mentions it.
  assert.equal(expectedError(new TypeError("Failed to fetch profile"), false), false);
  assert.equal(expectedError(new Error("Failed to fetch"), false), false);
  assert.equal(expectedError("Failed to fetch", false), false);
  assert.equal(expectedError(undefined, false), false);
});

test("a stale chunk is expected after a Web deployment but a bug in Desktop's bundle", () => {
  for (const message of [
    "Failed to fetch dynamically imported module: https://impo.ai/app/assets/Admin-1a2b3c.js",
    "error loading dynamically imported module: https://impo.ai/app/assets/Admin-1a2b3c.js",
    "Importing a module script failed.",
    "Unable to preload CSS for /app/assets/Admin-1a2b3c.css",
  ]) {
    assert.equal(expectedError(new TypeError(message), false), true);
    assert.equal(expectedError(new TypeError(message), true), false);
  }
});

test("reports keep error types and stack frames but no message text or personal data", () => {
  const frames = [{ filename: "https://impo.ai/app/assets/index-1.js", function: "send", lineno: 1, colno: 42 }];
  const mechanism = { type: "auto.function.react.error_handler", handled: false };
  const event = redactEvent({
    type: undefined,
    message: "Draft: my private note",
    logentry: { message: "Draft: %s", params: ["my private note"] },
    exception: {
      values: [
        { type: "SyntaxError", value: `Unexpected token 'm', "my transcript" is not valid JSON`, mechanism, stacktrace: { frames } },
        { type: "Error", value: "cause with a contact name" },
        { type: "Error" },
      ],
    },
    user: { id: "acct-1", email: "person@example.com", username: "Person", ip_address: "203.0.113.9" },
  });
  assert.deepEqual(event.exception?.values, [
    { type: "SyntaxError", value: "[redacted]", mechanism, stacktrace: { frames } },
    { type: "Error", value: "[redacted]" },
    { type: "Error" },
  ]);
  assert.equal("message" in event, false);
  assert.equal("logentry" in event, false);
  assert.deepEqual(event.user, { id: "acct-1" });
  assert.equal(JSON.stringify(event).match(/private|transcript|contact|person|203\.0/i), null);
  assert.equal(redactEvent({ type: undefined, user: { email: "person@example.com" } }).user, undefined);
});
