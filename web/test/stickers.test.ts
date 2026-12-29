import test from "node:test";
import assert from "node:assert/strict";
import {
  catalogIndex,
  gridColumns,
  isMadeSticker,
  linkedSticker,
  lottieJSON,
  parseCatalog,
  recentAfter,
  RECENT_LIMIT,
  sha256Hex,
  shelfAtOffset,
  shownRecent,
  stickerShelves,
  stickerURL,
  type Sticker,
} from "../src/sticker-rules.ts";
import { replyCardPieces } from "../src/reply-cards.ts";
import { replyLinksAsLabels } from "../src/reply-parts.ts";
import { ImpoClient } from "../src/api/client.ts";
import { downloadMadeSticker } from "../src/sticker-store.ts";

const payload = '{"v":"5.7.4","fr":60,"w":512,"h":512,"layers":[]}';
const plain = Buffer.from("H4sIAAAAAAAC/6tWKlOyUjLVM9czUdJRSitSsjIz0FEqV7IyNTTSUcqA0jmJlalFxUpW0bG1AP+IRlYxAAAA", "base64");
const named = Buffer.from("H4sICAAAAAAC/3guanNvbgCrVipTslIy1TPXM1HSUUorUrIyM9BRKleyMjU00lHKgNI5iZWpRcVKVtGxtQD/iEZWMQAAAA==", "base64");
const made = "made/0123456789abcdef01234567";
const sticker = (id: string): Sticker => ({ id, emoji: "x", name: id, format: "tgs", file: `${id}.tgs`, sha256: "", bytes: 0 });

test("tgs files unzip to their Lottie JSON and a kept file must match its hash", async () => {
  assert.equal(await lottieJSON(new Uint8Array(plain)), payload);
  assert.equal(await lottieJSON(new Uint8Array(named)), payload);
  await assert.rejects(lottieJSON(new TextEncoder().encode(payload)));
  await assert.rejects(lottieJSON(new Uint8Array(plain.subarray(0, plain.length - 12))));
  assert.equal(await sha256Hex(new Uint8Array(plain)), "583d22106eb12f66592df12756ec261c09fe24169e02d6267114a57bf04e9b37");
});

test("the catalog parses, indexes and points only at https files", () => {
  const catalog = parseCatalog(JSON.parse(`{"version":1,"base":"https://impo.ai/stickers/v1/","credit":"Animated emoji: Noto","packs":[{"id":"noto-smileys","title":"Smileys","stickers":[{"id":"noto/1f600","emoji":"😀","name":"smile","format":"tgs","file":"noto/1f600.tgs","sha256":"aa","bytes":3},{"id":"noto/1f601","emoji":"😁","name":"grin","format":"tgs","file":"http://evil.test/x.tgs","sha256":"bb","bytes":4},{"id":7}]}]}`))!;
  const index = catalogIndex(catalog);
  assert.equal(index.size, 2);
  assert.equal(stickerURL(catalog, index.get("noto/1f600")!), "https://impo.ai/stickers/v1/noto/1f600.tgs");
  assert.equal(stickerURL(catalog, index.get("noto/1f601")!), undefined);
  assert.equal(parseCatalog({ packs: [] }), undefined);
});

test("Recent keeps the newest first, once, at most twenty", () => {
  let recent: string[] = [];
  for (let number = 1; number <= 25; number++) recent = recentAfter(recent, `s${number}`);
  assert.equal(recent.length, RECENT_LIMIT);
  assert.equal(recent[0], "s25");
  recent = recentAfter(recent, "s10");
  assert.deepEqual(recent.slice(0, 2), ["s10", "s25"]);
  assert.deepEqual(shownRecent(recent, new Map([["s10", sticker("s10")]])).map((value) => value.id), ["s10"]);
});

test("shelves are Recent when it has one, Made always, then the packs; the scroll picks the tab", () => {
  const catalog = { version: 1, base: "https://impo.ai/stickers/v1/", credit: "c", packs: [
    { id: "impo", title: "Impo", stickers: [sticker("impo/a")] },
    { id: "noto-food", title: "Food", stickers: [sticker("noto/1"), sticker("noto/2")] },
  ] };
  assert.deepEqual(stickerShelves(catalog, ["gone"], []).map((shelf) => shelf.id), ["made", "impo", "noto-food"]);
  const shelves = stickerShelves(catalog, ["noto/2", made], [sticker(made)]);
  assert.deepEqual(shelves.map((shelf) => shelf.id), ["recent", "made", "impo", "noto-food"]);
  assert.deepEqual(shelves[0].stickers.map((value) => value.id), ["noto/2", made]);
  const starts = [{ id: "recent", top: 0 }, { id: "made", top: 120 }, { id: "impo", top: 250 }, { id: "noto-food", top: 380 }];
  assert.equal(shelfAtOffset(starts, 0), "recent");
  assert.equal(shelfAtOffset(starts, 118), "recent");
  assert.equal(shelfAtOffset(starts, 250), "impo");
  assert.equal(shelfAtOffset(starts, 2000), "noto-food");
  assert.equal(gridColumns(375), 5);
  assert.equal(gridColumns(600), 8);
});

test("only made-sticker links are read", () => {
  assert.equal(linkedSticker(`ai.impo://sticker/${made}`), made);
  assert.equal(linkedSticker("ai.impo://sticker/impo/hello"), undefined);
  assert.equal(linkedSticker("ai.impo://sticker/made/0123456789ABCDEF01234567"), undefined);
  assert.ok(isMadeSticker(made));
  assert.ok(!isMadeSticker(`${made}/x`));
});

test("made-sticker links play wherever the model puts them, except code", () => {
  const link = `[Boba cat](ai.impo://sticker/${made})`;
  const piece = { kind: "sticker", label: "Boba cat", id: made };
  assert.deepEqual(replyCardPieces(`Here it is.\n${link}`), [{ kind: "text", text: "Here it is." }, piece]);
  assert.deepEqual(replyCardPieces(`做好了：${link}，喜欢吗？`), [{ kind: "text", text: "做好了：Boba cat，喜欢吗？" }, piece]);
  assert.deepEqual(replyCardPieces(`!${link}\n\n- **${link}** 🎉`), [piece]);
  assert.equal(replyCardPieces("```\n" + link + "\n```").length, 1);
  assert.deepEqual(replyCardPieces("[Not made](ai.impo://sticker/impo/cat)"), [{ kind: "text", text: "[Not made](ai.impo://sticker/impo/cat)" }]);
  assert.equal(replyLinksAsLabels(`Here: ${link} and !${link}`), "Here: Boba cat and Boba cat");
});

test("a Markdown image reference for a made sticker stays on the authenticated sticker route", () => {
  const label = "Mint-green hat";
  assert.deepEqual(replyCardPieces(`![${label}](ai.impo://sticker/${made})`), [{ kind: "sticker", label, id: made }]);
  for (const reference of [
    "https://example.test/picture.jpg", "http://example.test/picture.jpg", "sandbox:/mnt/data/picture.png",
    `ai.impo://sticker/${made}?a=b`, `ai.impo://sticker/${made}/file`, `ai.impo://sticker/${made}%2f..%2f`,
  ]) {
    const text = `![${label}](${reference})`;
    assert.deepEqual(replyCardPieces(text), [{ kind: "text", text }]);
    assert.equal(linkedSticker(reference), undefined);
  }
});

const group = "7d1f0e2a-3b4c-4d5e-8f60-718293a4b5c6";
const stickerPath = `/api/v1/stickers/${made}`;

function madeStickerClient(metadata: unknown, etag?: string) {
  const requests: string[] = [];
  const api = new ImpoClient("alice", async () => "alice-token", async (input, init) => {
    const path = String(input);
    const headers = new Headers(init?.headers);
    assert.equal(headers.get("Authorization"), "Bearer alice-token");
    assert.equal(headers.get("Impo-Owner"), group);
    requests.push(path);
    if (path === `${stickerPath}/file`)
      return new Response(new Uint8Array(plain), { headers: etag ? { ETag: etag } : {} });
    assert.equal(path, stickerPath);
    return Response.json({ sticker: metadata });
  }, "/api/v1", group);
  return { api, requests };
}

test("a sticker download uses authenticated metadata when the Web proxy omits the ETag", async () => {
  const digest = await sha256Hex(new Uint8Array(plain));
  const { api, requests } = madeStickerClient({ id: made, bytes: plain.length, sha256: digest });
  assert.deepEqual(await downloadMadeSticker(api, made), new Uint8Array(plain));
  assert.deepEqual(requests, [`${stickerPath}/file`, stickerPath]);
});

test("a sticker download accepts a matching ETag and rejects inconsistent metadata and malformed IDs", async () => {
  const digest = await sha256Hex(new Uint8Array(plain));
  const withETag = madeStickerClient(undefined, `W/"${digest}"`);
  assert.deepEqual(await downloadMadeSticker(withETag.api, made), new Uint8Array(plain));
  assert.deepEqual(withETag.requests, [`${stickerPath}/file`]);
  for (const metadata of [
    { id: "made/999999999999999999999999", bytes: plain.length, sha256: digest },
    { id: made, bytes: plain.length + 1, sha256: digest },
    { id: made, bytes: plain.length, sha256: "0".repeat(64) },
    null,
  ]) {
    const { api } = madeStickerClient(metadata);
    assert.equal(await downloadMadeSticker(api, made), undefined);
  }
  const malformed = madeStickerClient(undefined);
  assert.equal(await downloadMadeSticker(malformed.api, `${made}/../file`), undefined);
  assert.deepEqual(malformed.requests, []);
});
