import assert from "node:assert/strict";
import test from "node:test";
import { renderToStaticMarkup } from "react-dom/server";
import { JSDOM } from "jsdom";
import ReactMarkdown from "react-markdown";
import type { Message } from "../src/api/types";
import { forwardableResult, gameCard, gameLinkNeedsUpdate, gameMessage, rehypeLinkNotice } from "../src/in-app-links";
import { markdownURL, remarkReplyParts } from "../src/reply-parts";
import { t } from "../src/i18n/runtime";

const render = (text: string) => JSDOM.fragment(renderToStaticMarkup(
  <ReactMarkdown remarkPlugins={[remarkReplyParts]} rehypePlugins={[rehypeLinkNotice]} urlTransform={markdownURL}>{text}</ReactMarkdown>));

test("unknown Impo actions keep labels and one notice without an address", () => {
  const fragment = render("[Play](ai.impo://arcade/new) and [Read][id]\n\n[id]: AI.IMPO://family/books/1\n\n[Yes](ai.impo://reply)");
  assert.equal(fragment.querySelector("p")?.textContent, "Play and Read");
  assert.equal(fragment.querySelectorAll("small").length, 1);
  assert.equal(fragment.querySelector("small")?.textContent, t("content.linkNeedsUpdate"));
  assert.deepEqual([...fragment.querySelectorAll("a[href]:not([href=''])")].map(a => a.getAttribute("href")), ["ai.impo://reply"]);
  assert.ok(render("[Yes](ai.impo://reply/v2)").querySelector("small"));
  for (const source of ["`[Test](ai.impo://next)`", "~~~\n[Try](ai.impo://next)\n~~~", "![Image](ai.impo://next)",
    "[Web](https://example.org/ai.impo://new)", "[Test](javascript:alert(1))", "[Test](ai.impo://user@new)",
    "[File](ai.impo://files/id?v=2)", "[Photo](ai.impo://photos/other/1)", "[Ok](AI.IMPO://reply)",
    "[Trail](ai.impo://family/trail/person)", "[Photo](ai.impo://family/photos/1)"])
    assert.equal(render(source).querySelector("small"), null, source);
});

test("a verified game result forwards by ID, while invitations stay in the current room", () => {
  const id = "11111111-2222-4333-8444-555555555555";
  const score = { version: 1, game: "coast", kind: "score", title: "Coast", score: 7 };
  const message = (...data: unknown[]): Message => ({
    id, role: "user", author: { name: "A", kind: "member", self: false },
    sequence: 1, text: "Game night", status: "completed", createdAt: "",
    parts: data.map(item => ({ type: "data-impo-mini-game", data: item })),
  });
  const invite = { version: 1, game: "five", kind: "invite", round: id };
  const replay = { version: 1, game: "five", kind: "replay", scores: [0, 1] };
  const result = { ...replay, kind: "result", round: id };
  assert.deepEqual(gameMessage(message(score)), { game: "coast", kind: "score" });
  assert.deepEqual(gameCard(message(score)), { game: "coast", kind: "score", title: "Coast" });
  assert.equal(gameCard(message({ ...score, title: "Coast\u202eabc" })), undefined);
  assert.equal(gameCard(message({ ...score, title: " " })), undefined);
  assert.equal(gameCard(message({ ...score, version: 2 })), "update");
  assert.deepEqual(gameMessage(message(invite)), { game: "five", kind: "invite" });
  assert.deepEqual(gameMessage(message(replay)), { game: "five", kind: "replay" });
  for (const item of [score, replay, result]) assert.ok(forwardableResult(message(item)));
  for (const item of [invite, { ...replay, round: id }, { ...result, scores: [1, 1] }, { ...score, game: "u-123" }])
    assert.equal(forwardableResult(message(item)), false);
  for (const item of [{ ...score, version: 2 }, { ...score, kind: "challenge" }])
    assert.ok(gameLinkNeedsUpdate(message(item)));
  for (const item of [{ ...score, kind: "result" }, { ...score, version: 1.5 },
    { ...score, score: -1 }, { ...score, game: "../bad" }, { ...score, url: "https://example.org" }])
    assert.equal(gameLinkNeedsUpdate(message(item)), false);
  assert.equal(gameLinkNeedsUpdate(message(score, score)), false);
  assert.equal(gameLinkNeedsUpdate({ ...message(score), body: "unavailable" }), false);
  assert.equal(gameLinkNeedsUpdate({ ...message(score), addressedTo: "agent" }), false);
  assert.equal(gameLinkNeedsUpdate({ ...message(score), author: undefined }), false);
});
