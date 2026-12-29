import assert from "node:assert/strict";
import test from "node:test";
import { ImpoClient } from "../src/api/client.ts";
import { googleMapsSearch, replyCardPieces } from "../src/reply-cards.ts";
import { replyLinksAsLabels } from "../src/reply-parts.ts";
import { isMapLaunch, mapCaption, mapLanguage, mapOrigin, mapProtocol, validMapSender } from "../src/reply-map-viewer.ts";

const places = ["Pike Place Market, Seattle", "Café A+B & Co, Seattle"];
const links = places.map((place) => `- [${place}](ai.impo://map)`).join("\n");

test("reply maps group standalone public places, skip code and keep link labels on share", () => {
  assert.deepEqual(replyCardPieces(`Two stops.\n\n${links}\n\nWalk.`), [
    { kind: "text", text: "Two stops." }, { kind: "map", places }, { kind: "text", text: "Walk." },
  ]);
  for (const text of [`~~~\n${links}\n~~~`, "See [Seattle](ai.impo://map)", "[X|Y](ai.impo://map)", "[37,-122](ai.impo://map)"]) {
    assert.deepEqual(replyCardPieces(text), [{ kind: "text", text }]);
  }
  assert.equal(replyLinksAsLabels(links), places.map((s) => `- ${s}`).join("\n"));
  assert.equal(googleMapsSearch(places[1]), "https://www.google.com/maps/search/?api=1&query=Caf%C3%A9%20A%2BB%20%26%20Co%2C%20Seattle");
});

test("reply maps use the active owner, a private POST and an image response on Web and Desktop", async () => {
  const requests: { url: string; init?: RequestInit }[] = [];
  const api = new ImpoClient("account", async () => "test", async (url, init) => {
    requests.push({ url: String(url), init });
    return new Response("PNG", { headers: { "Content-Type": "image/png" } });
  }, "/api/v1", "family");
  const image = await api.replyMap("answer", places, new AbortController().signal, "dark");
  assert.equal(image.type, "image/png");
  assert.equal(requests.length, 1);
  const { url, init } = requests[0];
  assert.equal(url, "/api/v1/messages/answer/map");
  assert.equal(init?.method, "POST");
  assert.equal(init?.cache, "no-store");
  assert.equal(new Headers(init?.headers).get("Impo-Owner"), "family");
  assert.equal(new Headers(init?.headers).get("Impo-Map-Appearance"), "dark");
  assert.deepEqual(JSON.parse(String(init?.body)), { places });
});

test("interactive place maps only accept valid launches from the intended frame or native viewer", () => {
  assert.equal(validMapSender("https://impo.ai", true), true);
  assert.equal(validMapSender("https://impo.ai.evil.example", true), false);
  assert.equal(validMapSender("https://impo.ai", false), false);
  assert.equal(validMapSender(mapOrigin, false), true);
  assert.equal(validMapSender("null", false), false);
  const launch = { type: mapProtocol, places, index: -1, appearance: "dark", language: "en-US" };
  assert.ok(isMapLaunch(launch));
  assert.ok(isMapLaunch({ ...launch, index: 1, appearance: "light" }));
  for (const diff of [
    { type: "other" }, { index: 2 }, { index: -2 }, { index: 0.1 }, { language: null }, { appearance: "" },
    { places: [] }, { places: Array(1) }, { places: Array(7).fill("Cafe") }, { places: [null] },
    ...["", "12", "x".repeat(161), "Cafe 37.7,-122.4", "Cafe 192.0.2.1", "Cafe (123)456-7890",
      "a@b.test", "a\u202eb", "ai.impo://family/trail/", "x|y"].map(place => ({ places: [places[0], place] })),
  ]) assert.equal(isMapLaunch({ ...launch, ...diff }), false);
  assert.equal(mapCaption(places, "Map"), "Seattle");
  assert.equal(mapCaption(["One", "Two"], "Map"), "Map");
  assert.equal(mapCaption(["Museum"], "Map"), "Museum");
  assert.equal(mapLanguage("zh_Hant_HK"), "zh-TW");
  assert.equal(mapLanguage("zh-Hans"), "zh-CN");
  assert.equal(mapLanguage("ko-KR"), "ko");
  assert.equal(mapLanguage("unknown"), "en");
});
