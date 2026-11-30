import assert from "node:assert/strict";
import { test } from "node:test";
import {
  settingsPanel,
  spacePanels,
  spaceFooter,
  spaceHeading,
  countSummary,
  languageSummary,
  notificationSummary,
  usageSummary,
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

test("Settings keeps old links while respecting device and Debug availability", () => {
  assert.equal(settingsPanel("#about-you", false, false), "memory");
  assert.equal(settingsPanel("#general", false, false), "appearance");
  assert.equal(settingsPanel("#help", false, false), "about");
  assert.equal(settingsPanel("#computer", false, false), "");
  assert.equal(settingsPanel("#computer", true, false), "computer");
  assert.equal(settingsPanel("#debug", true, false), "");
  assert.equal(settingsPanel("#debug", true, true), "debug");
  assert.equal(settingsPanel("#unknown", true, true), "");
  assert.equal(settingsPanel("#voice", false, false), "voice");
  assert.deepEqual(spacePanels, [
    "agent",
    "model",
    "usage",
    "language",
    "today",
    "memory",
    "logins",
    "shares",
  ]);
});

test("Usage shows only the percent, the reset time and a footer without numbers", () => {
  assert.equal(usageSummary(undefined, false), "Loading…");
  assert.equal(usageSummary(undefined, true), "Unavailable");
  assert.equal(usageSummary(0, false), "0% used");
  assert.equal(usageSummary(37, true), "37% used");
  assert.equal(settingsPanel("#usage", false, false), "usage");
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
  assert.equal(
    usageFooter(false),
    "Your Personal space and every group you own share the same subscription and weekly usage allowance. Impo Pro includes more every week.",
  );
  assert.equal(
    usageFooter(true),
    "Your Personal space and every group you own share the same subscription and weekly usage allowance.",
  );
  assert.doesNotMatch(usageFooter(false), /\d/);
});

test("Settings summaries distinguish unknown data from zero and use only shown notification categories", () => {
  assert.equal(countSummary(undefined, true), "Loading…");
  assert.equal(countSummary(0, true), "No memories");
  assert.equal(countSummary(1, true), "1 memory");
  assert.equal(countSummary(12, true), "12 memories");
  assert.equal(countSummary(0), "None");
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
  assert.equal(
    spaceFooter("The Smiths", 4),
    "Everyone in The Smiths (4 people) sees and changes these.",
  );
  assert.equal(
    spaceFooter("The Smiths"),
    "Everyone in The Smiths sees and changes these.",
  );
  assert.equal(
    spaceFooter(),
    "Only you see and change these. Switch spaces in the sidebar.",
  );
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
  assert.deepEqual(owners, [null, "family-id"]);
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
  assert.equal(speechInputFooter, "Doubao is best for Chinese. Gemini is best for other languages.");
});
