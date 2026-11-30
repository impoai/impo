import test from "node:test";
import assert from "node:assert/strict";
import {
  countries,
  defaultCountry,
  displayPhone,
  e164,
  flag,
  matchesCountry,
  searchCountries,
  typePhone,
} from "../src/phone-number";

test("flags come from the region code", () => {
  assert.equal(flag("US"), "🇺🇸");
  assert.equal(flag("gb"), "🇬🇧");
});

test("typing formats the national number for the chosen country", () => {
  assert.deepEqual(typePhone("US", "4155550"), {
    country: "US",
    text: "(415) 555-0",
  });
  assert.deepEqual(typePhone("GB", "07400123456"), {
    country: "GB",
    text: "07400 123456",
  });
});

test("a pasted international number switches the country", () => {
  assert.deepEqual(typePhone("US", "+44 7400 123456"), {
    country: "GB",
    text: "07400 123456",
  });
});

test("only valid mobile numbers produce E.164", () => {
  assert.equal(e164("US", "(201) 555-0123"), "+12015550123");
  assert.equal(e164("US", "(201) 555-01"), null);
  assert.equal(e164("GB", "07400 123456"), "+447400123456");
});

test("the default country is the device region, else the United States", () => {
  assert.equal(defaultCountry(["en-CA"]), "CA");
  // A Chinese browser opens the phone field on its own country.
  assert.equal(defaultCountry(["zh-CN"]), "CN");
  assert.equal(defaultCountry(["zh"]), "CN");
  assert.equal(defaultCountry(["zh-TW"]), "TW");
  assert.equal(defaultCountry(["fr"]), "FR");
  assert.equal(defaultCountry(["xx"]), "US");
});

test("search matches name, region code and calling code", () => {
  const all = countries("en");
  const canada = all.find((entry) => entry.code === "CA")!;
  assert.ok(matchesCountry(canada, "cana"));
  assert.ok(matchesCountry(canada, "ca"));
  assert.ok(matchesCountry(canada, "+1"));
  assert.ok(!matchesCountry(canada, "germany"));
});

test("the code screen shows the number with its flag", () => {
  assert.equal(displayPhone("+14155550100"), "🇺🇸 +1 415 555 0100");
});

test("names that start with the query rank first", () => {
  const found = searchCountries(countries("en"), "ger").map(
    (entry) => entry.code,
  );
  assert.equal(found[0], "DE");
  assert.ok(found.includes("DZ"));
});
