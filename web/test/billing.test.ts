import assert from "node:assert/strict";
import test from "node:test";
import {
  billingAction,
  otherManageActions,
  planOtherStores,
  stripeDestination,
} from "../src/billing";

test("each subscriber manages the original provider and unavailable billing never offers Checkout", () => {
  const available = { available: true, canManage: true };
  assert.equal(billingAction({ tier: "free" }, available), "checkout");
  assert.equal(
    billingAction({ tier: "free" }, { ...available, hasSubscription: true }),
    "portal",
  );
  assert.equal(
    billingAction({ tier: "pro", store: "stripe" }, available),
    "portal",
  );
  assert.equal(
    billingAction({ tier: "pro", store: "apple" }, available),
    "apple",
  );
  assert.equal(
    billingAction({ tier: "pro", store: "google" }, available),
    "google",
  );
  assert.equal(
    billingAction({ tier: "pro", store: "stripe" }, undefined),
    "unavailable",
  );
  assert.equal(billingAction({ tier: "free" }, undefined), "unavailable");
});
test("a plan that charges twice offers the manage action of each other store once", () => {
  const available = { available: true, canManage: true };
  const once = { tier: "pro", store: "apple" } as const;
  assert.equal(planOtherStores(once), undefined);
  assert.deepEqual(otherManageActions(once, available), []);
  assert.deepEqual(planOtherStores({ ...once, duplicate: true }), []);
  assert.deepEqual(otherManageActions({ ...once, duplicate: true }, available), []);

  const three = {
    ...once,
    duplicate: true,
    duplicateStores: ["stripe", "google", "stripe"],
  } as const;
  assert.deepEqual(planOtherStores({ ...three, duplicateStores: [...three.duplicateStores] }), ["google", "stripe"]);
  assert.deepEqual(
    otherManageActions({ ...three, duplicateStores: [...three.duplicateStores] }, available),
    ["google", "portal"],
  );
  assert.deepEqual(
    otherManageActions({ ...three, duplicateStores: [...three.duplicateStores] }, undefined),
    ["google"],
    "the portal needs web billing",
  );
  assert.deepEqual(
    otherManageActions({ tier: "pro", store: "google", duplicate: true, duplicateStores: ["google", "apple"] }, available),
    ["apple"],
    "the plan's own store already has its button",
  );
  assert.deepEqual(
    otherManageActions({ tier: "pro", store: "stripe", duplicate: true, duplicateStores: ["stripe"] }, available),
    [],
  );
  assert.equal(
    planOtherStores({ tier: "free", duplicate: true, duplicateStores: ["apple"] }),
    undefined,
    "a Free plan charges nothing",
  );
});
test("Web and Desktop accept only HTTPS Stripe checkout and portal destinations", () => {
  for (const host of ["checkout.stripe.com", "billing.stripe.com"])
    assert.equal(
      stripeDestination(`https://${host}/session`),
      `https://${host}/session`,
    );
  for (const value of [
    "javascript:alert(1)",
    "http://checkout.stripe.com/",
    "https://checkout.stripe.com.evil.example/",
    "https://user@checkout.stripe.com/",
    "https://billing.stripe.com:1234/",
  ])
    assert.throws(() => stripeDestination(value));
});
