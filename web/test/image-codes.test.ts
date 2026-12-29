import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { addressParts, imageCodeAction, inReadingOrder, type ImageCodeAction } from "../src/image-codes.ts";

type Case = { name: string; codes: string[]; expected: { action: "invite" | "link" | "text"; value: string } | null };
const fixture = JSON.parse(readFileSync(new URL("../../contracts/fixtures/qr-codes.json", import.meta.url), "utf8")) as { cases: Case[] };

const expected = (item: Case): ImageCodeAction | undefined => {
  if (!item.expected) return undefined;
  const { action, value } = item.expected;
  return action === "invite" ? { kind: "invite", code: value } : action === "link" ? { kind: "link", url: value } : { kind: "text", text: value };
};

test("every shared QR fixture case gives the same action as iOS", () => {
  assert.equal(fixture.cases.length, 17);
  for (const item of fixture.cases) assert.deepEqual(imageCodeAction(item.codes), expected(item), item.name);
});

test("codes read top to bottom, then left to right, with a small row tolerance", () => {
  assert.deepEqual(inReadingOrder([
    { payload: "right", top: 0.1, left: 0.6 },
    { payload: "below", top: 0.5, left: 0.0 },
    { payload: "left", top: 0.11, left: 0.1 },
  ]), ["left", "right", "below"]);
});

test("the confirm dialog bolds only the domain of the whole address", () => {
  assert.deepEqual(addressParts("https://shop.example.com/menu"), { before: "https://", host: "shop.example.com", after: "/menu" });
  assert.deepEqual(addressParts("HTTPS://Shop.Example.com/a"), { before: "HTTPS://", host: "Shop.Example.com", after: "/a" });
});
