import assert from "node:assert/strict";
import test from "node:test";
import { billingAction, stripeDestination } from "../src/billing";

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
