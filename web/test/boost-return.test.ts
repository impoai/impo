import assert from "node:assert/strict";
import test from "node:test";
import { boostReturnGroup, boostReturnLasts, keepBoostReturn, takeBoostReturn } from "../src/boost-return.ts";
import type { OwnerContext } from "../src/family.ts";

class TabStorage {
  readonly values = new Map<string, string>();
  getItem(key: string) { return this.values.get(key) ?? null; }
  setItem(key: string, value: string) { this.values.set(key, value); }
  removeItem(key: string) { this.values.delete(key); }
}
const at = Date.parse("2026-12-16T09:00:00.000Z");
const kept = { account: "alice", group: "AB-1", at };
const contexts: OwnerContext[] = [
  { ownerId: "me", kind: "personal", name: "Ana", role: null },
  { ownerId: "ab-1", kind: "family", name: "Trip", role: "member" },
];
const left = () => {
  const store = new TabStorage();
  keepBoostReturn(kept, store);
  return store;
};

test("a paid Checkout from a Boost page goes back to that Group once", () => {
  const store = left();
  assert.deepEqual(takeBoostReturn("?billing=success", store), kept);
  assert.equal(takeBoostReturn("?billing=success", store), undefined, "a reload or a second return finds nothing");
  assert.equal(boostReturnGroup(kept, { account: "alice", contexts, now: at + 60_000 }), "ab-1");
});

test("the tab keeps the account, the Group and the time, and nothing of the payment", () => {
  const store = new TabStorage();
  keepBoostReturn({ ...kept, url: "https://checkout.stripe.com/c/pay" } as typeof kept, store);
  assert.deepEqual([...store.values.values()].map((value) => JSON.parse(value)), [kept]);
});

test("a canceled Checkout, the Portal and any other page load drop it", () => {
  for (const search of ["?billing=canceled", "?billing=returned", "", "?billing=SUCCESS"]) {
    const store = left();
    assert.equal(takeBoostReturn(search, store), undefined, search);
    assert.equal(store.values.size, 0, search);
  }
});

test("the address alone opens no Group", () => {
  assert.equal(takeBoostReturn("?billing=success", new TabStorage()), undefined);
  assert.equal(takeBoostReturn("?billing=success&group=ab-1", new TabStorage()), undefined);
  assert.equal(boostReturnGroup(undefined, { account: "alice", contexts, now: at }), undefined);
});

test("another account, a Group the person left, an old intent and a clock set back stay on the plan page", () => {
  const now = at + 60_000;
  assert.equal(boostReturnGroup(kept, { account: "bob", contexts, now }), undefined);
  assert.equal(boostReturnGroup(kept, { account: "alice", contexts: contexts.slice(0, 1), now }), undefined);
  assert.equal(boostReturnGroup({ ...kept, group: "me" }, { account: "alice", contexts, now }), undefined);
  assert.equal(boostReturnGroup(kept, { account: "alice", contexts, now: at + boostReturnLasts + 1 }), undefined);
  assert.equal(boostReturnGroup(kept, { account: "alice", contexts, now: at - 1 }), undefined);
});

test("a tab without storage, or with a damaged value, falls back to the plan page", () => {
  const refuse = () => { throw new DOMException("blocked", "SecurityError"); };
  const blocked = { getItem: refuse, setItem: refuse, removeItem: refuse };
  assert.doesNotThrow(() => keepBoostReturn(kept, blocked));
  assert.equal(takeBoostReturn("?billing=success", blocked), undefined);
  for (const value of ["{", "null", "[]", '{"account":"alice","group":1,"at":1}', '{"account":"","group":"ab-1","at":1}']) {
    const store = left();
    for (const key of store.values.keys()) store.values.set(key, value);
    assert.equal(takeBoostReturn("?billing=success", store), undefined, value);
    assert.equal(store.values.size, 0, value);
  }
});
