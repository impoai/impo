import test from "node:test";
import assert from "node:assert/strict";
import {
  matchLanguage,
  regionSync,
  withAlso,
  withPrimary,
  localeName,
} from "../src/language-region.ts";

test("device languages map to the account list", () => {
  for (const [device, account] of [
    ["zh-Hant", "zh-TW"],
    ["zh-Hant-CN", "zh-TW"],
    ["zh-TW", "zh-TW"],
    ["zh-HK", "zh-TW"],
    ["zh-MO", "zh-TW"],
    ["zh", "zh-CN"],
    ["zh-Hans-HK", "zh-CN"],
    ["zh-CN", "zh-CN"],
    ["zh-SG", "zh-CN"],
    ["en-GB", "en-US"],
    ["en", "en-US"],
    ["pt-PT", "pt-BR"],
    ["es-MX", "es-ES"],
    ["fr-CA", "fr-FR"],
    ["de-AT", "de-DE"],
    ["ja", "ja-JP"],
    ["ko-KR", "ko-KR"],
    ["it-IT", "en-US"],
    ["", "en-US"],
    [undefined, "en-US"],
  ] as const)
    assert.equal(matchLanguage(device), account, String(device));
});

const device = {
  language: "en-GB",
  locale: "en-GB",
  timeZone: "Europe/London",
};

test("a new account gets the device language, locale and zone in one patch", () => {
  assert.deepEqual(regionSync({ languages: [] }, device), {
    languages: ["en-US"],
    locale: "en-GB",
    timeZone: "Europe/London",
  });
  // Missing fields from an older response mean empty and Automatic.
  assert.deepEqual(regionSync({}, device), {
    languages: ["en-US"],
    locale: "en-GB",
    timeZone: "Europe/London",
  });
});

test("an account that already follows the device needs no patch", () => {
  assert.equal(
    regionSync(
      {
        languages: ["ja-JP"],
        locale: "en-GB",
        localeAuto: true,
        timeZone: "Europe/London",
        timeZoneAuto: true,
      },
      device,
    ),
    undefined,
  );
});

test("chosen values are never replaced by the device", () => {
  assert.equal(
    regionSync(
      {
        languages: ["fr-FR", "en-US"],
        locale: "fr-FR",
        localeAuto: false,
        timeZone: "Asia/Tokyo",
        timeZoneAuto: false,
      },
      device,
    ),
    undefined,
  );
  assert.deepEqual(
    regionSync(
      {
        languages: ["fr-FR"],
        locale: "fr-FR",
        localeAuto: false,
        timeZone: "Asia/Tokyo",
        timeZoneAuto: true,
      },
      device,
    ),
    { timeZone: "Europe/London" },
  );
  assert.deepEqual(
    regionSync(
      {
        languages: ["fr-FR"],
        locale: "fr-FR",
        localeAuto: true,
        timeZone: "Europe/London",
        timeZoneAuto: false,
      },
      device,
    ),
    { locale: "en-GB" },
  );
});

test("a new primary keeps the other languages and at most two more are kept", () => {
  assert.deepEqual(withPrimary(["en-US", "zh-CN", "ja-JP"], "zh-CN"), [
    "zh-CN",
    "ja-JP",
  ]);
  assert.deepEqual(withPrimary(["en-US", "ja-JP"], "fr-FR"), [
    "fr-FR",
    "ja-JP",
  ]);
  assert.deepEqual(withPrimary([], "de-DE"), ["de-DE"]);
  assert.deepEqual(withAlso(["en-US"], ["ja-JP", "en-US", "ko-KR", "de-DE"]), [
    "en-US",
    "ja-JP",
    "ko-KR",
  ]);
  assert.deepEqual(withAlso(["en-US", "ja-JP"], []), ["en-US"]);
});

test("region formats are named by language and region", () => {
  assert.equal(localeName("en-US", "en"), "English (United States)");
  assert.equal(localeName("pt-BR", "en"), "Portuguese (Brazil)");
  assert.equal(localeName("not a tag!", "en"), "not a tag!");
});

test("a Family initializes missing region values once without following this device", () => {
  assert.deepEqual(
    regionSync(
      {},
      { language: "en-US", locale: "en-US", timeZone: "America/New_York" },
      true,
    ),
    {
      languages: ["en-US"],
      locale: "en-US",
      localeAuto: false,
      timeZone: "America/New_York",
      timeZoneAuto: false,
    },
  );
  assert.equal(
    regionSync(
      {
        languages: ["ja-JP"],
        localeAuto: true,
        locale: "ja-JP",
        timeZoneAuto: true,
        timeZone: "Asia/Tokyo",
      },
      { language: "en-US", locale: "en-US", timeZone: "America/New_York" },
      true,
    ),
    undefined,
  );
});
