import assert from "node:assert/strict";
import test from "node:test";
import {
  isRewindLinkAddress,
  parseRewindLink,
  rewindCueTime,
  rewindLinkPath,
} from "../src/rewind-link";
import { markdownURL, replyLinksAsLabels } from "../src/reply-parts";

const note = "0f8fad5b-d9cb-469f-a165-70867728950e";

test("a Rewind link names a note and a moment", () => {
  assert.deepEqual(parseRewindLink(`ai.impo://rewind/${note}?at=2026-11-10T10:02:03Z`), {
    noteId: note,
    at: "2026-11-10T10:02:03.000Z",
  });
  assert.deepEqual(
    parseRewindLink(`  AI.IMPO://rewind/${note.toUpperCase()}/?at=2026-11-10T18%3A02%3A03%2B08%3A00#x `),
    { noteId: note, at: "2026-11-10T10:02:03.000Z" },
  );
  assert.deepEqual(
    parseRewindLink(`ai.impo://rewind/${note}?source=chat&at=2026-11-10T10:02:03.250Z`),
    { noteId: note, at: "2026-11-10T10:02:03.250Z" },
  );
});

test("a Rewind link without a valid note or moment is not a link", () => {
  for (const address of [
    `ai.impo://rewind/${note}`,
    `ai.impo://rewind/${note}?at=`,
    `ai.impo://rewind/${note}?at=2026-11-10`,
    `ai.impo://rewind/${note}?at=2026-11-10T10:02:03`,
    `ai.impo://rewind/${note}?at=yesterday`,
    `ai.impo://rewind/not-a-note?at=2026-11-10T10:02:03Z`,
    `ai.impo://rewind/${note}/more?at=2026-11-10T10:02:03Z`,
    "ai.impo://rewind/?at=2026-11-10T10:02:03Z",
    `ai.impo://rewinds/${note}?at=2026-11-10T10:02:03Z`,
    `https://impo.ai/rewind/${note}?at=2026-11-10T10:02:03Z`,
    "",
    undefined,
    42,
  ])
    assert.equal(parseRewindLink(address), undefined, String(address));
});

test("a Rewind link opens the note's transcript at that moment", () => {
  const link = parseRewindLink(`ai.impo://rewind/${note}?at=2026-11-10T18:02:03+08:00`)!;
  const path = rewindLinkPath(link);
  assert.equal(path, `/rewind?note=${note}&at=2026-11-10T10%3A02%3A03.000Z`);
  const query = new URLSearchParams(path.slice(path.indexOf("?")));
  assert.equal(query.get("note"), note);
  assert.equal(rewindCueTime(query.get("at")), Date.parse("2026-11-10T10:02:03Z"));
});

test("the moment in the address bar survives a plus sign read as a space", () => {
  const query = new URLSearchParams("at=2026-11-10T18:02:03+08:00");
  assert.equal(query.get("at"), "2026-11-10T18:02:03 08:00");
  assert.equal(rewindCueTime(query.get("at")), Date.parse("2026-11-10T10:02:03Z"));
  assert.equal(rewindCueTime("2026-11-10T10:02:03Z"), Date.parse("2026-11-10T10:02:03Z"));
  assert.equal(rewindCueTime("2026-11-10"), undefined);
  assert.equal(rewindCueTime(""), undefined);
  assert.equal(rewindCueTime(null), undefined);
  assert.equal(rewindCueTime(undefined), undefined);
});

test("Markdown keeps Rewind links so the message list can render them", () => {
  const address = `ai.impo://rewind/${note}?at=2026-11-10T10:02:03Z`;
  assert.equal(isRewindLinkAddress(address), true);
  assert.equal(isRewindLinkAddress("ai.impo://reply"), false);
  assert.equal(isRewindLinkAddress(undefined), false);
  assert.equal(markdownURL(` ${address} `), address);
  assert.equal(markdownURL("ai.impo://unknown/thing"), "");
});

test("copy and share text keeps a Rewind link's label and drops the address", () => {
  assert.equal(
    replyLinksAsLabels(
      `You agreed on Friday ([10:02 AM](ai.impo://rewind/${note}?at=2026-11-10T10:02:03Z)). See [the docs](https://example.com).`,
    ),
    "You agreed on Friday (10:02 AM). See [the docs](https://example.com).",
  );
  const code = `\`[x](ai.impo://rewind/${note}?at=2026-11-10T10:02:03Z)\``;
  assert.equal(replyLinksAsLabels(code), code);
});
