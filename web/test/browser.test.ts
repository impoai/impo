import test from "node:test";
import assert from "node:assert/strict";
import { browserCards, liveViewURL } from "../src/api/browser.ts";

const id = "6f1c2a4e-8b1d-4c3e-9f6a-0d2b7e5a1c90";
const part = (output: unknown, toolName = "impo_browser", state = "output-available") => ({
  type: "dynamic-tool",
  toolCallId: crypto.randomUUID(),
  toolName,
  state,
  output,
});

test("browser cards come only from completed impo_browser outputs", () => {
  const card = { kind: "browser", schemaVersion: 1, browserId: id, title: "Check my booking", status: "starting" };
  assert.deepEqual(browserCards([part(card)]), [{ browserId: id, title: "Check my booking" }]);
  assert.deepEqual(browserCards([part(card, "impo_remember")]), []);
  assert.deepEqual(browserCards([part(card, "impo_browser", "input-available")]), []);
  assert.deepEqual(browserCards([part({ ...card, browserId: "not-a-uuid" })]), []);
  assert.deepEqual(browserCards([part({ ...card, kind: "client_action" })]), []);
  assert.deepEqual(browserCards(undefined), []);
});

test("browser cards are deduplicated by ID and keep the latest title", () => {
  const first = { kind: "browser", schemaVersion: 1, browserId: id, title: "Open" };
  const other = { ...first, browserId: "0b7e2d4c-1a2b-4c3d-8e9f-a0b1c2d3e4f5", title: "Other" };
  assert.deepEqual(browserCards([part(first), part(other), part({ ...first, title: "Renamed" })]), [
    { browserId: id, title: "Renamed" },
    { browserId: other.browserId, title: "Other" },
  ]);
});

test("only the provider's HTTPS Live View can be embedded", () => {
  assert.ok(liveViewURL("https://www.browserbase.com/devtools-fullscreen/inspector.html?wss=x"));
  assert.ok(liveViewURL("https://browserbase.com/x"));
  assert.equal(liveViewURL("http://www.browserbase.com/x"), undefined);
  assert.equal(liveViewURL("https://browserbase.com.evil.test/x"), undefined);
  assert.equal(liveViewURL("https://evilbrowserbase.com/x"), undefined);
  assert.equal(liveViewURL("https://user:pass@www.browserbase.com/x"), undefined);
  assert.equal(liveViewURL("javascript:alert(1)"), undefined);
  assert.equal(liveViewURL("http://127.0.0.1:3041/fixture/browser-view"), undefined);
  assert.ok(liveViewURL("http://127.0.0.1:3041/fixture/browser-view", true));
});

test("a sign-in request stays on its card through later results", () => {
  const card = { kind: "browser", schemaVersion: 1, browserId: id, title: "X" };
  assert.deepEqual(browserCards([part({ ...card, signIn: { website: "x.com" } }), part(card)]), [
    { browserId: id, title: "X", signIn: { website: "x.com" } },
  ]);
  assert.deepEqual(browserCards([part({ ...card, signIn: { website: 3 } })]), [{ browserId: id, title: "X" }]);
});
