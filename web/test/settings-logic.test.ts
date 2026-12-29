import assert from "node:assert/strict";
import { test } from "node:test";
import {
  settingsPanel,
  settingsParent,
  planTierLabel,
  deletionSubscriptionTexts,
  planBillingProvider,
  planDuplicateNotice,
  planSummary,
  spacePanels,
  spaceHeading,
  languageSummary,
  notificationSummary,
  usageResets,
  usageFooter,
  usageSpent,
  speechInputChoices,
  speechInputFooter,
  speechInputSummary,
} from "../src/settings-logic";
import { QueryClient } from "@tanstack/react-query";
import { savePersonalProfile, saveProfile } from "../src/session";
import { ImpoClient, personalClient } from "../src/api/client";

test("Settings keeps old links while respecting device availability", () => {
  assert.equal(settingsPanel("#about-you", false), "memory");
  assert.equal(settingsPanel("#general", false), "appearance");
  assert.equal(settingsPanel("#help", false), "about");
  assert.equal(settingsPanel("#computer", false), "");
  assert.equal(settingsPanel("#computer", true), "computer");
  assert.equal(settingsPanel("#storage", false), "storage");
  assert.equal(settingsPanel("#storage", true), "storage");
  assert.equal(settingsPanel("#debug", false), "debug");
  assert.equal(settingsPanel("#unknown", true), "");
  assert.equal(settingsPanel("#voice", false), "voice");
  assert.equal(settingsPanel("#agent-picture", false), "");
  assert.equal(settingsPanel("#instructions", false), "instructions");
  assert.equal(settingsPanel("#boost", false), "boost");
  assert.deepEqual(spacePanels, [
    "agent",
    "instructions",
    "model",
    "boost",
    "usage",
    "language",
    "today",
    "memory",
    "logins",
    "shares",
  ]);
});

test("Plan has its own route and accepts legacy Stripe returns to Account", () => {
  assert.equal(settingsPanel("#plan", false), "plan");
  assert.equal(settingsPanel("#plan-usage", true), "plan-usage");
  assert.equal(settingsPanel("#account", true), "account");
  for (const status of ["success", "canceled", "returned"]) {
    assert.equal(settingsPanel("#account", false, `?billing=${status}`), "plan");
    assert.equal(settingsPanel("#privacy", false, `?billing=${status}`), "privacy");
  }
  assert.equal(settingsPanel("#account", false, "?billing=unknown"), "account");
});

test("nested settings go back to Plan, About, Agent or Group settings", () => {
  assert.equal(settingsParent("plan-usage", true), "plan");
  assert.equal(settingsParent("boost", true), "family");
  assert.equal(settingsParent("debug", false), "about");
  assert.equal(settingsParent("language", false), "agent");
  assert.equal(settingsParent("language", true), "agent");
  assert.equal(settingsParent("instructions", false), "agent");
  assert.equal(settingsParent("usage", true), "");
});

test("the plan row stays blank until the plan is known and the detail names its billing provider", () => {
  assert.equal(planTierLabel(undefined), undefined);
  assert.equal(planTierLabel({ tier: "free" }), "Free");
  assert.equal(planTierLabel({ tier: "pro", store: "apple" }), "Pro");
  assert.equal(planBillingProvider({ tier: "pro", store: "apple" }), "Billed through the App Store.");
  assert.equal(planBillingProvider({ tier: "pro", store: "google" }), "Billed through Google Play.");
  assert.equal(planBillingProvider({ tier: "pro", store: "stripe" }), "Billed on the Impo website.");
  assert.equal(planBillingProvider({ tier: "free" }), undefined);
  assert.equal(planBillingProvider({ tier: "pro" }), undefined);
  assert.match(planSummary({ tier: "free" }) ?? "", /Power mode/);
  assert.equal(planSummary({ tier: "pro", expiresAt: "invalid" }), undefined);
});

test("a plan that charges twice says where the other subscription is", () => {
  assert.equal(planDuplicateNotice(undefined), undefined);
  assert.equal(planDuplicateNotice({ tier: "pro", store: "apple" }), undefined);
  assert.equal(planDuplicateNotice({ tier: "pro", store: "apple", duplicate: true }), "You are paying for Impo Pro more than once. This account has more than one active subscription. Keep one and cancel the other where you bought it.");
  assert.equal(
    planDuplicateNotice({ tier: "pro", store: "apple", duplicate: true, duplicateStores: ["google"] }),
    "You are paying for Impo Pro more than once. Another subscription is active on Google Play. Keep one and cancel the other where you bought it.",
  );
  assert.equal(
    planDuplicateNotice({ tier: "pro", store: "google", duplicate: true, duplicateStores: ["stripe", "apple"] }),
    "You are paying for Impo Pro more than once. Another subscription is active on the App Store and impo.ai. Keep one and cancel the other where you bought it.",
  );
  assert.equal(planDuplicateNotice({ tier: "free", duplicate: true, duplicateStores: ["apple"] }), undefined);
});

test("deleting an account says what happens to each subscription that charges", () => {
  const website = "Deleting your Impo account also cancels your website subscription. You will not be charged again.";
  const general = "If you have an active subscription, cancel it with your billing provider before deleting your Impo account.";
  const apple = "Deleting your Impo account leaves your App Store subscription active. To stop renewal, cancel it in your Apple Account settings.";
  const google = "Deleting your Impo account leaves your Google Play subscription active. To stop renewal, cancel it in Google Play on your Android device.";
  assert.deepEqual(deletionSubscriptionTexts(undefined, false), [general]);
  assert.deepEqual(deletionSubscriptionTexts(undefined, true), []);
  assert.deepEqual(deletionSubscriptionTexts({ tier: "free" }, true), []);
  assert.deepEqual(deletionSubscriptionTexts({ tier: "pro" }, true), [general]);
  assert.deepEqual(deletionSubscriptionTexts({ tier: "pro", store: "stripe" }, true), [website]);
  assert.deepEqual(deletionSubscriptionTexts({ tier: "pro", store: "apple" }, true), [apple]);
  assert.deepEqual(
    deletionSubscriptionTexts(
      { tier: "pro", store: "stripe", duplicate: true, duplicateStores: ["google", "stripe"] },
      true,
    ),
    [website, google],
    "the other store is not cancelled with the account",
  );
  assert.deepEqual(
    deletionSubscriptionTexts({ tier: "pro", duplicate: true, duplicateStores: ["apple"] }, true),
    [apple],
  );
});

test("Usage shows only the percent, the reset time and a footer without numbers", () => {
  assert.equal(settingsPanel("#usage", false), "usage");
  assert.equal(
    usageResets("2026-11-30T00:00:00.000Z", "en-US", "UTC"),
    "Resets Monday 12:00 AM",
  );
  assert.equal(
    usageResets("2026-11-29T16:00:00.000Z", "en-US", "Asia/Shanghai"),
    "Resets Monday 12:00 AM",
  );
  assert.equal(usageSpent(99), undefined);
  assert.equal(
    usageSpent(100),
    "This week's usage is used up. Impo uses a lighter model until it resets.",
  );
  assert.equal(usageFooter(false), "Only your own chats count here. Each group has its own usage.");
  assert.equal(usageFooter(true), "Everyone in this group shares this usage. Boosts add more.");
  assert.doesNotMatch(usageFooter(false), /\d/);
});

test("Settings summaries distinguish unknown data and use only shown notification categories", () => {
  assert.equal(notificationSummary(undefined, true), "Loading…");
  assert.equal(notificationSummary({}, true), "Unavailable");
  assert.equal(
    notificationSummary({ chat: true, family: false }, false),
    "All on",
  );
  assert.equal(
    notificationSummary({ chat: true, family: false }, true),
    "Some off",
  );
  assert.equal(
    notificationSummary({ chat: false, brief: false }, true),
    "All off",
  );
  assert.equal(languageSummary(["en-US", "ja-JP"]), "English, 日本語");
  assert.equal(spaceHeading("The Smiths"), "Group space · The Smiths");
});

test("person requests omit the Family owner and stop with the parent session", async () => {
  const owners: (string | null)[] = [];
  const family = new ImpoClient(
    "alice",
    async () => "fixture",
    async (_input, init) => {
      owners.push(new Headers(init?.headers).get("Impo-Owner"));
      return new Response(JSON.stringify({ mode: "Balanced" }), {
        headers: { "Content-Type": "application/json" },
      });
    },
    "/api/v1",
    "family-id",
  );
  const personal = personalClient(family);
  await personal.get("/profile");
  await family.get("/profile");
  await personal.get("/usage");
  await family.get("/usage");
  assert.deepEqual(owners, [null, "family-id", null, "family-id"]);
  assert.equal(personalClient(personal), personal);
  family.close();
  assert.equal(personal.controller.signal.aborted, true);
  assert.equal(personalClient(family).controller.signal.aborted, true);
});

test("an acknowledged profile write cannot replace another space after its client closes", async () => {
  let finish!: (value: Response) => void;
  let started!: () => void;
  const ready = new Promise<void>((resolve) => {
    started = resolve;
  });
  const api = new ImpoClient(
    "alice",
    async () => "fixture",
    async () => {
      started();
      return new Promise<Response>((resolve) => {
        finish = resolve;
      });
    },
    "/api/v1",
    "old-family",
  );
  const cache = new QueryClient();
  const pending = saveProfile(api, cache, { assistantName: "Old Family" });
  await ready;
  api.close();
  cache.setQueryData(["/profile"], { assistantName: "New Family" });
  finish(
    new Response(
      JSON.stringify({
        onboarded: true,
        mode: "Balanced",
        assistantName: "Old Family",
      }),
      { headers: { "Content-Type": "application/json" } },
    ),
  );
  await pending;
  assert.deepEqual(cache.getQueryData(["/profile"]), {
    assistantName: "New Family",
  });
  cache.clear();
});

test("saving a person's profile keeps the Family profile in its own cache entry", async () => {
  const owners: (string | null)[] = [];
  const family = new ImpoClient(
    "alice",
    async () => "fixture",
    async (_input, init) => {
      owners.push(new Headers(init?.headers).get("Impo-Owner"));
      return new Response(
        JSON.stringify({
          displayName: "Alice",
          aiConsent: true,
          assistantName: "Impo",
        }),
        { headers: { "Content-Type": "application/json" } },
      );
    },
    "/api/v1",
    "family-id",
  );
  const cache = new QueryClient();
  cache.setQueryData(["/profile"], { assistantName: "Hearth" });
  await savePersonalProfile(personalClient(family), cache, {
    displayName: "Alice",
  });
  assert.deepEqual(owners, [null]);
  assert.deepEqual(cache.getQueryData(["/profile"]), {
    assistantName: "Hearth",
  });
  assert.equal(cache.getQueryState(["/profile"])?.isInvalidated, true);
  assert.deepEqual(cache.getQueryData(["personal-profile"]), {
    displayName: "Alice",
    aiConsent: true,
    assistantName: "Impo",
  });
  family.close();
  cache.clear();
});

test("Voice input offers Doubao and Gemini and names the chosen one", () => {
  assert.deepEqual(speechInputChoices.map((choice) => [choice.value, choice.label]), [
    ["doubao", "Doubao (ByteDance)"],
    ["gemini", "Gemini (Google)"],
  ]);
  assert.equal(speechInputSummary("doubao"), "Doubao (ByteDance)");
  assert.equal(speechInputSummary("gemini"), "Gemini (Google)");
  assert.equal(speechInputSummary(undefined), undefined, "an older server leaves the row out");
  assert.equal(speechInputFooter(), "Choose which service turns your speech into text. If it is unavailable, Impo can use the other one.");
});
