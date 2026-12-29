import assert from "node:assert/strict";
import test from "node:test";
import type { Message } from "../src/api/types";
import { toymixAnswer } from "../src/toymix-answer";
import { latestGames, sharedGames, toymixCaption, toymixLink } from "../src/toymix-shares";

const message: Message = {
  id: "3f7bc6f4-2af8-456a-94f5-83af84fd3fc4", sequence: 42, createdAt: "2026-12-18T12:30:00Z",
  role: "user", status: "completed", author: { kind: "member", name: "Jo", self: false },
  text: "https://games.toymix.app/cat-bay?ref=x and https://toymix.app/play/brinefold/ or (https://impo.ai/fiddle/g/orbit#old).",
};

test("Toymix recognizes only trusted routes and keeps the address as sent", () => {
  assert.deepEqual(sharedGames(message).map((share) => share.game), ["cat-bay", "brinefold", "orbit"]);
  assert.equal(toymixLink("https://GAMES.TOYMIX.APP:443/cat-bay/")?.game, "cat-bay");
  assert.equal(toymixLink("https://toymix.app/agents/xiangqi?lang=zh")?.game, "xiangqi");
  assert.equal(toymixLink("https://toymix.app/play/u-0123456789abcdef0123")?.game, "u-0123456789abcdef0123");
  const scored = "https://games.toymix.app/tofu-dash?s=297";
  assert.deepEqual(toymixLink(scored), { game: "tofu-dash", url: scored, scored: true });
  assert.equal(toymixLink("https://games.toymix.app/tofu-dash?s=&src=3")?.scored, false);
  for (const url of ["http://games.toymix.app/cat", "https://u@games.toymix.app/cat", "https://games.toymix.app:444/cat",
    "https://games.toymix.app.evil.example/cat", "https://games.toymix.app/path/../cat", "https://toymix.app/cat",
    "https://impo.ai/fiddle/g/Bad", "https://games.toymix.app/a%2Fb", "https://games.toymix.app/",
    "https://impo.ai/fiddle/g/ok/more", "https://games.toymix.app/sitemap.xml",
    "https://games.toymix.app/u-other", "https://toymix.app/drafts/u-0123456789abcdef0123"]) assert.equal(toymixLink(url), undefined, url);
});

test("Toymix keeps share captions but leaves inline text, quotes and other links actionable", () => {
  const url = "https://games.toymix.app/orbit?ref=chat";
  assert.equal(toymixCaption(url, "orbit"), "");
  assert.equal(toymixCaption("Orbit\r\nKeep flying!\r\n" + url, "orbit"), "Orbit\nKeep flying!");
  assert.equal(toymixCaption(url + "\nKeep flying!", "orbit"), "Keep flying!");
  for (const text of ["Play " + url, "> quote\n" + url, url + "\nhttps://example.com", url + "\n" + url,
    "x".repeat(241) + "\n" + url, "A\nB\nC\n" + url]) assert.equal(toymixCaption(text, "orbit"), undefined);
});

test("Toymix uses the last playable share, preserving original launch ids across pages", () => {
  const card = (sequence: number, data: Record<string, unknown>) => sharedGames({ ...message, sequence,
    parts: [{ type: "data-impo-mini-game", data: { version: 1, ...data } }] });
  const invite = card(41, { kind: "invite", game: "five", round: message.id });
  const score = card(43, { kind: "score", game: "orbit", title: "Orbit", score: 13 });
  const replay = card(44, { kind: "replay", game: "sketch", scores: [1, 1] });
  assert.deepEqual(latestGames([...replay, ...score, ...sharedGames(message), ...invite])
    .map(({ game, kind }) => [game, kind]),
    [["sketch", "replay"], ["orbit", "score"], ["brinefold", undefined], ["cat-bay", undefined], ["five", "invite"]]);
  assert.equal(score[0].title, "Orbit");
  assert.equal(invite[0].id, message.id);
  assert.deepEqual(card(45, { kind: "result", game: "five", round: message.id, scores: [1, 0] }), []);
  assert.deepEqual(card(46, { kind: "invite", game: "five", round: "invalid" }), []);
  assert.deepEqual(card(47, { version: 2, kind: "invite", game: "five", round: message.id }), []);
});

test("Toymix excludes unavailable, pending, non-member and attachment rows", () => {
  for (const other of [{ sequence: 0 }, { status: "running" }, { role: "assistant" }, { body: "unavailable" },
    { author: { name: "Device", kind: "gadget", self: false } }, { sticker: "ok" }, { parts: [{ type: "data-impo-call" }] },
    { parts: [{ type: "data-impo-drive-file" }] }] satisfies Partial<Message>[]) assert.deepEqual(sharedGames({ ...message, ...other }), []);
});

test("a Toymix answer becomes a card only for the requested game and its own page", () => {
  const icon = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=";
  const answer = (id: string, open: Record<string, unknown> = {}, card: Record<string, unknown> = {}) => ({
    version: 1, id, status: "available", card: { revision: 7, creator: "system", title: "Orbit", hint: "Tap.", icon, ...card },
    open: { app: "impo", url: "https://toymix.app/play/" + id, ...open }, cache: { fresh: 300, keep: 604_800 },
  });
  const work = "u-0123456789abcdef0123";
  assert.deepEqual(toymixAnswer(answer("orbit"), "orbit").card,
    { game: "orbit", title: "Orbit", cover: "data:image/png;base64," + icon, here: true, url: "https://toymix.app/play/orbit" });
  assert.equal(toymixAnswer(answer("orbit", { app: "later" }), "orbit").card?.here, false);
  assert.equal(toymixAnswer(answer(work), work).card?.here, false);
  for (const value of ["https://example.org/cover.png", "iVBORw0KGgo" + "A".repeat(88_000)])
    assert.equal(toymixAnswer(answer("orbit", {}, { icon: value }), "orbit").card?.cover, undefined);
  assert.deepEqual(toymixAnswer({ version: 1, id: "orbit", status: "unavailable", cache: { fresh: 60, keep: 0 } }, "orbit"), { fresh: 60, keep: 0 });
  for (const value of [answer("snake"), answer("orbit", { url: "https://toymix.app/play/snake" }), answer("orbit", { url: "https://example.org/play/orbit" }),
    answer("orbit", {}, { title: " " }), {}, null]) assert.throws(() => toymixAnswer(value, "orbit"));
});
