import assert from "node:assert/strict";
import test from "node:test";
import { ImpoClient } from "../src/api/client";
import {
  FORWARD_MAX_COMPOSER_FILES,
  FORWARD_MAX_MESSAGES,
  FORWARD_QUOTE_LIMIT,
  FORWARD_TEXT_LIMIT,
  canDeleteSelected,
  copyAttachments,
  forwardAttachmentId,
  forwardComposerFiles,
  forwardOutgoing,
  forwardQuote,
  isSelectable,
  keepSelection,
  noForwardSelection,
  orderedForward,
  startSelection,
  toggleSelection,
  type ForwardItem,
  type ForwardSelection,
} from "../src/forward-rules";

const text = (id: string, words: string, { by = "Li", files = [] as string[], placed = true } = {}): ForwardItem => ({
  id, kind: { kind: "message" }, text: words, author: by, attachmentIds: files, fileNames: files.map((file) => `${file}.jpg`), placed,
});
const sticker = (id: string, name: string, emoji: string, author = "Li"): ForwardItem => ({
  id, kind: { kind: "sticker", sticker: name }, text: emoji, author, attachmentIds: [], fileNames: [], placed: true,
});
const record = (id: string, words: string): ForwardItem => ({
  id, kind: { kind: "record" }, text: words, author: "", attachmentIds: [], fileNames: [], placed: true,
});
const line = (author: string, words: string) => `${author}: ${words}`;
const graphemes = (value: string) => Array.from(new Intl.Segmenter().segment(value)).length;

test("forwarding a result amid other messages keeps only the original message ID with a stable batch position", () => {
  const id = crypto.randomUUID();
  const result: ForwardItem = { ...text(id, "A score"), kind: { kind: "gameResult" } };
  assert.ok(isSelectable(result));
  assert.ok(!isSelectable({ ...result, id: "local" }));
  const sent = forwardOutgoing([text("a", "Before"), result, text("b", "After")], "Batch");
  assert.deepEqual(sent[1], { clientMessageId: "forward-batch-1", gameMessageId: id, text: "", attachmentIds: [] });
  assert.equal(sent[2].text, "After");
  assert.equal(forwardQuote([result], line), "A score");
});

test("only placed messages and stickers can be selected", () => {
  assert.equal(isSelectable(text("a", "Hello")), true);
  assert.equal(isSelectable(sticker("s", "impo-wave", "👋")), true);
  assert.equal(isSelectable(text("p", "", { files: ["photo"] })), true);
  assert.equal(isSelectable(text("e", "  \n")), false);
  assert.equal(isSelectable(text("q", "Still sending", { placed: false })), false);
  assert.equal(isSelectable(record("r", "Li joined")), false);
});

test("selection starts with the pressed message and stops at thirty", () => {
  let selection: ForwardSelection = noForwardSelection;
  const toggle = (item: ForwardItem) => {
    const next = toggleSelection(selection, item);
    selection = next.selection;
    return next.change;
  };
  assert.equal(toggle(text("a", "A")), "refused");
  selection = startSelection(text("a", "A"));
  assert.equal(selection.active, true);
  assert.deepEqual(selection.ids, ["a"]);
  assert.equal(toggle(text("a", "A")), "removed");
  assert.equal(toggle(record("r", "Call")), "refused");
  for (let index = 0; index < FORWARD_MAX_MESSAGES; index++) assert.equal(toggle(text(`m${index}`, `${index}`)), "added");
  assert.equal(toggle(text("over", "31st")), "full");
  assert.equal(selection.ids.length, 30);
  assert.equal(toggle(text("m3", "3")), "removed");
  assert.equal(toggle(text("over", "31st")), "added");
  selection = keepSelection(selection, new Set(["m0", "over"]));
  assert.deepEqual(selection.ids, ["m0", "over"]);
  assert.equal(keepSelection(selection, new Set(["m0", "over", "x"])), selection);

  const unplaced = startSelection(text("x", "sending", { placed: false }));
  assert.equal(unplaced.active, true);
  assert.deepEqual(unplaced.ids, []);
});

test("delete needs every selected message to be deletable", () => {
  const mine = new Set(["a", "b"]);
  assert.equal(canDeleteSelected(["a", "b"], (id) => mine.has(id)), true);
  assert.equal(canDeleteSelected(["a", "c"], (id) => mine.has(id)), false);
  assert.equal(canDeleteSelected([], (id) => mine.has(id)), false);
});

test("forward keeps the conversation order, not the tap order", () => {
  const conversation = [text("1", "first"), record("2", "Call"), text("3", "third"), text("4", "fourth", { placed: false }), text("5", "fifth")];
  assert.deepEqual(orderedForward(["5", "1", "2", "4", "3", "gone"], conversation).map((item) => item.id), ["1", "3", "5"]);
});

test("outgoing messages carry words, stickers and uploads with stable ids", () => {
  const items = [
    text("1", "  Dinner at 7  ", { files: ["a1"] }),
    sticker("2", "impo-heart", "❤️"),
    text("3", "", { files: Array.from({ length: 9 }, (_, index) => `f${index + 1}`) }),
  ];
  const batch = "4F6C0B4E-0000-4000-8000-000000000001";
  const outgoing = forwardOutgoing(items, batch);
  assert.deepEqual(outgoing.map((message) => message.clientMessageId),
    [0, 1, 2].map((index) => `forward-4f6c0b4e-0000-4000-8000-000000000001-${index}`));
  assert.deepEqual(outgoing, forwardOutgoing(items, batch));
  assert.equal(outgoing[0].text, "Dinner at 7");
  assert.deepEqual(outgoing[0].attachmentIds, ["a1"]);
  assert.equal(outgoing[0].sticker, undefined);
  assert.equal(outgoing[1].sticker, "impo-heart");
  assert.deepEqual(outgoing[1].attachmentIds, []);
  assert.equal(outgoing[2].text, "");
  assert.equal(outgoing[2].attachmentIds.length, FORWARD_MAX_COMPOSER_FILES);
  const long = "字".repeat(FORWARD_TEXT_LIMIT + 5);
  assert.equal(forwardOutgoing([text("l", long)], batch)[0].text.length, FORWARD_TEXT_LIMIT);
  const pairs = "😀".repeat(FORWARD_TEXT_LIMIT);
  const clipped = forwardOutgoing([text("e", pairs)], batch)[0].text;
  assert.equal(clipped.length, FORWARD_TEXT_LIMIT);
  assert.equal(clipped, "😀".repeat(FORWARD_TEXT_LIMIT / 2));
});

test("upload ids come only from uploads", () => {
  assert.equal(forwardAttachmentId("upload_4F6C0B4E-0000-4000-8000-000000000001"), "4f6c0b4e-0000-4000-8000-000000000001");
  assert.equal(forwardAttachmentId("bind_artifact_abc"), undefined);
  assert.equal(forwardAttachmentId("upload_not-a-uuid"), undefined);
});

test("one message quotes its words and several quote named lines", () => {
  assert.equal(forwardQuote([text("1", "  Dinner at 7\nat the usual place ")], line), "Dinner at 7\nat the usual place");
  const several = [
    text("1", "Dinner at 7\n\nat the usual  place", { by: "Li" }),
    text("2", "", { by: "Wen", files: ["menu"] }),
    sticker("3", "impo-ok", "👌", "Impo"),
  ];
  assert.equal(forwardQuote(several, line), "Li: Dinner at 7 at the usual place\nWen: menu.jpg\nImpo: 👌");
});

test("the quote is trimmed to the limit", () => {
  const one = forwardQuote([text("1", "a".repeat(2000))], line);
  assert.equal(graphemes(one), FORWARD_QUOTE_LIMIT);
  assert.ok(one.endsWith("…"));
  const many = forwardQuote(Array.from({ length: 30 }, (_, index) => text(`${index}`, "b".repeat(80))), line);
  assert.equal(graphemes(many), FORWARD_QUOTE_LIMIT);
  assert.equal(forwardQuote([text("1", "short")], line, 3), "sh…");
});

test("the composer takes at most eight files and counts the rest", () => {
  const items = [
    text("1", "", { files: ["a", "b", "c"] }),
    text("2", "", { files: ["d", "e", "f", "g", "h", "i"] }),
    text("3", "", { files: ["a"] }),
  ];
  assert.deepEqual(forwardComposerFiles(items), { ids: ["a", "b", "c", "d", "e", "f", "g", "h"], dropped: 1 });
  assert.deepEqual(forwardComposerFiles(items, 6), { ids: ["a", "b"], dropped: 7 });
  assert.deepEqual(forwardComposerFiles([text("1", "words")]), { ids: [], dropped: 0 });
});

test("copying attachments names the source space and reads the copies in order", async () => {
  const requests: { method: string; path: string; owner: string | null; body: Record<string, unknown> }[] = [];
  const api = new ImpoClient("alice", async () => "test", async (path, init) => {
    const body = JSON.parse(String(init?.body ?? "{}")) as Record<string, unknown>;
    requests.push({ method: init?.method ?? "GET", path: String(path), owner: new Headers(init?.headers).get("Impo-Owner"), body });
    const ids = (body.attachmentIds as string[] | undefined) ?? [];
    return Response.json({
      copies: ids.map((id, index) => ({
        sourceId: id,
        attachment: {
          id: `c${index + 1}`, userId: "group-2", name: `IMG_${index}.jpg`, mediaType: "image/jpeg", sizeBytes: 2048,
          sha256: "a".repeat(64), status: "ready", createdAt: "2026-12-12T08:00:00.000Z",
          ...(index === 0 ? { preview: { fileId: "upload_p1", width: 640, height: 480 } } : {}),
        },
      })),
    });
  });
  const copies = await copyAttachments(api.forOwner("group-2"), ["a1", "a2"], "group-1");
  const request = requests.at(-1)!;
  assert.equal(request.method, "POST");
  assert.equal(request.path, "/api/v1/attachments/copies");
  assert.equal(request.owner, "group-2");
  assert.deepEqual(request.body, { from: "group-1", attachmentIds: ["a1", "a2"] });
  assert.deepEqual(copies.map((copy) => copy.sourceId), ["a1", "a2"]);
  assert.deepEqual(copies.map((copy) => copy.attachment.id), ["c1", "c2"]);
  assert.equal(copies[0].attachment.preview?.fileId, "upload_p1");
  assert.equal(copies[1].attachment.preview, undefined);

  await copyAttachments(api, ["a1"], undefined);
  const personal = requests.at(-1)!;
  assert.equal(personal.owner, null);
  assert.deepEqual(personal.body, { attachmentIds: ["a1"] });
});
