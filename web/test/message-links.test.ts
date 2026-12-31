import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { messageLinks, replyAddresses, safeMessageHref } from "../src/message-links.ts";
import { messageFold } from "../src/message-fold.ts";
import { splitQuotedDraft } from "../src/quoted-draft.ts";

const fixture = JSON.parse(readFileSync(new URL("../../contracts/fixtures/message-text.json", import.meta.url), "utf8"));

test("every shared message link case", () => {
  assert.ok(fixture.links.length > 0);
  for (const item of fixture.links) {
    const found = messageLinks(item.text);
    assert.deepEqual(found.map(({ text, kind, href }) => ({ text, kind, href })), item.links, item.name);
    for (const link of found) assert.equal(item.text.slice(link.start, link.end), link.text, item.name);
  }
});

test("every shared reply address case", () => {
  assert.ok(fixture.replyAddresses.length > 0);
  for (const item of fixture.replyAddresses) assert.deepEqual(replyAddresses(item.text).map((link) => link.text), item.links, item.name);
});

test("every shared quote case", () => {
  for (const item of fixture.quotes) {
    const split = splitQuotedDraft(item.text);
    assert.equal(split.quote, item.quote, item.name);
    assert.equal(split.body, item.body, item.name);
  }
});

test("only web, mail and phone addresses are allowed", () => {
  assert.equal(safeMessageHref("https://a.com"), "https://a.com");
  assert.equal(safeMessageHref("tel:+8613800138000"), "tel:+8613800138000");
  assert.equal(safeMessageHref("javascript:alert(1)"), undefined);
  assert.equal(safeMessageHref("data:text/html,x"), undefined);
});

test("long text without links stays fast", () => {
  const started = performance.now();
  messageLinks("a.".repeat(20000) + "1-".repeat(20000));
  assert.ok(performance.now() - started < 1000);
});

test("every shared long message case", () => {
  const folds = JSON.parse(readFileSync(new URL("../../contracts/fixtures/message-fold.json", import.meta.url), "utf8"));
  for (const item of folds.cases) assert.equal(messageFold(item.text), item.preview, item.name);
});
