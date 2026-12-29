import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import { showDeletionOnSignOut, takeDeletionNotice } from "../src/account-deletion-notice";

const receipt = { requestId: "first", receiptToken: "fixture", status: "deleted" };

function store(t: TestContext, name: "localStorage" | "sessionStorage") {
  const previous = Object.getOwnPropertyDescriptor(globalThis, name);
  const data = new Map<string, string>();
  const storage = {
    setItem: (key: string, value: string) => data.set(key, value),
    getItem: (key: string) => data.get(key) ?? null,
    removeItem: (key: string) => data.delete(key),
  };
  Object.defineProperty(globalThis, name, { configurable: true, value: storage });
  t.after(() => {
    if (previous) Object.defineProperty(globalThis, name, previous);
    else Reflect.deleteProperty(globalThis, name);
  });
  return storage;
}

test("an existing browser or desktop receipt cannot reappear for a different sign-in", (t) => {
  const local = store(t, "localStorage");
  store(t, "sessionStorage");
  local.setItem("impo:deletion-receipt", JSON.stringify(receipt));
  local.setItem("impo:deletion:alice", "pending");
  assert.equal(takeDeletionNotice(), null);
  assert.equal(local.getItem("impo:deletion-receipt"), null);
  assert.equal(local.getItem("impo:deletion:alice"), "pending");
});

test("the sign-out page gets one receipt and a later login has none", (t) => {
  const local = store(t, "localStorage");
  store(t, "sessionStorage");
  showDeletionOnSignOut(receipt);
  assert.equal(local.getItem("impo:deletion-receipt"), null);
  assert.deepEqual(takeDeletionNotice(), receipt);
  assert.equal(takeDeletionNotice(), null);
  const next = { ...receipt, status: "deleting", requestId: "second" };
  showDeletionOnSignOut(next);
  assert.deepEqual(takeDeletionNotice(), next);
  assert.equal(takeDeletionNotice(), null);
});

test("malformed session data cannot block a new login", (t) => {
  store(t, "localStorage");
  const session = store(t, "sessionStorage");
  session.setItem("impo:deletion-notice", "{");
  assert.equal(takeDeletionNotice(), null);
  assert.equal(session.getItem("impo:deletion-notice"), null);
  showDeletionOnSignOut(receipt);
  assert.deepEqual(takeDeletionNotice(), receipt);
});
