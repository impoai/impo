import test from "node:test";
import assert from "node:assert/strict";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import ReactMarkdown from "react-markdown";
import { readFileSync } from "node:fs";
import remarkGfm from "remark-gfm";
import remarkMath from "remark-math";
import {
  markdownURL,
  offersMainChatLinks,
  oneShotMessageId,
  remarkReplyParts,
  replyLinksAsLabels,
} from "../src/reply-parts.ts";

// Without custom components the marks render as data attributes.
const render = (text: string) =>
  renderToStaticMarkup(
    createElement(ReactMarkdown, {
      remarkPlugins: [remarkGfm, remarkMath, remarkReplyParts],
      urlTransform: markdownURL,
      children: text,
    }),
  );
const decode = (value: string) =>
  value
    .replace(/&quot;/g, '"')
    .replace(/&#x27;/g, "'")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&amp;/g, "&");
const chips = (html: string) => {
  const match = /data-reply-chips="([^"]*)"/.exec(html);
  return match ? JSON.parse(decode(match[1])) : undefined;
};
const copyTexts = (html: string) =>
  [...html.matchAll(/data-copy-text="([^"]*)"/g)].map((m) => decode(m[1]));

test("a trailing list made only of reply links becomes chips in list order", () => {
  const html = render(
    "Which tone?\n\n- [Make it more formal](ai.impo://reply)\n- [Make it **shorter**](ai.impo://reply)\n",
  );
  assert.deepEqual(chips(html), ["Make it more formal", "Make it shorter"]);
  assert.deepEqual(
    chips(render("1. [Yes](ai.impo://reply)\n2. [No](AI.IMPO://reply)")),
    ["Yes", "No"],
  );
});

test("lists that are not trailing or not only reply links stay lists", () => {
  for (const text of [
    "- [Yes](ai.impo://reply)\n- [No](ai.impo://reply)\n\nThen tell me more.",
    "- [Yes](ai.impo://reply)\n- No",
    "- [Yes](ai.impo://reply) please\n- [No](ai.impo://reply)",
    "- [Yes](https://example.com)\n- [No](ai.impo://reply)",
    "- [Yes](ai.impo://reply/extra)\n- [No](ai.impo://reply)",
    "> - [Yes](ai.impo://reply)",
  ])
    assert.equal(chips(render(text)), undefined, text);
});

test("the sanitizer keeps reply links and still drops other unsafe URLs", () => {
  const html = render(
    "Say [hello](ai.impo://reply), open [x](ai.impo://other) or [y](javascript:alert(1)).",
  );
  assert.match(html, /href="ai\.impo:\/\/reply" data-reply-label="hello"/);
  assert.doesNotMatch(html, /ai\.impo:\/\/other|javascript:/);
});

test("each outer blockquote carries its readable text", () => {
  const html = render(
    [
      "Here is a draft:",
      "",
      "> Hi **Sam**,",
      ">",
      "> See [the plan](https://example.com) and `notes.md`.  ",
      "> Thanks",
      ">",
      "> > nested",
      "",
      "- item",
      "",
      "  > in a list",
    ].join("\n"),
  );
  assert.deepEqual(copyTexts(html), [
    "Hi Sam,\n\nSee the plan and notes.md.\nThanks\n\nnested",
    "in a list",
  ]);
  assert.equal((html.match(/data-copy-text/g) || []).length, 2);
});

test("blockquote text keeps list structure and math source", () => {
  assert.deepEqual(copyTexts(render("> 1. One\n> 2. Two\n>\n> $x^2$")), [
    "1. One\n2. Two\n\nx^2",
  ]);
});

test("Main Chat keeps reply links while one-shot actions require the newest reply", () => {
  const messages = [
    { id: "a", role: "assistant", status: "completed", text: "Old" },
    { id: "u", role: "user", status: "completed", text: "Hi" },
    { id: "b", role: "assistant", status: "completed", text: "New" },
  ];
  assert.deepEqual(messages.filter(offersMainChatLinks).map(m => m.id), ["a", "b"]);
  assert.equal(offersMainChatLinks({ ...messages[0], body: "unavailable" }), false);
  assert.equal(offersMainChatLinks({ ...messages[0], status: "streaming" }), false);
  assert.equal(oneShotMessageId(messages, false), "b");
  assert.equal(oneShotMessageId(messages, true), undefined);
  assert.equal(
    oneShotMessageId(
      [...messages, { id: "c", role: "assistant", status: "streaming" }],
      false,
    ),
    undefined,
  );
  assert.equal(
    oneShotMessageId(
      [...messages, { id: "u2", role: "user", status: "completed" }],
      false,
    ),
    "b",
  );
  assert.equal(oneShotMessageId([], false), undefined);
});

test("copy and share text keeps reply link labels and drops the URL", () => {
  assert.equal(
    replyLinksAsLabels(
      "Pick one or [ask me](ai.impo://reply).\n\n- [Make it **formal**](ai.impo://reply)\n- [Docs](https://example.com)",
    ),
    "Pick one or ask me.\n\n- Make it **formal**\n- [Docs](https://example.com)",
  );
  const code = "`[x](ai.impo://reply)`\n```\n[y](ai.impo://reply)\n```\n";
  assert.equal(replyLinksAsLabels(code), code);
});

const fixtureWidget = () =>
  readFileSync(
    new URL("../../contracts/fixtures/generated-ui-v4.json", import.meta.url),
    "utf8",
  );
const widgetBlock = (json: string) => "```impo-widget\n" + json + "\n```";

test("a readable impo-widget block stays in place for the renderer; an unreadable one is removed", () => {
  const json = JSON.stringify(JSON.parse(fixtureWidget()));
  const summary = JSON.parse(json).summary;
  const text = [
    "Before the widget.",
    widgetBlock(json),
    "Between.",
    widgetBlock('{"kind":"widget","summary":"Broken"}'),
    "[Old link](ai.impo://widget/abc) after.",
  ].join("\n\n");
  const html = render(text);
  const at = html.indexOf('class="language-impo-widget"');
  assert.ok(
    at > html.indexOf("Before the widget.") && at < html.indexOf("Between."),
  );
  assert.ok(decode(html).includes(summary));
  assert.equal(html.match(/language-impo-widget/g)?.length, 1);
  assert.doesNotMatch(html, /Broken/);
  // An old widget link is an unknown ai.impo link: no URL survives the sanitizer.
  assert.match(html, /Old link<\/a> after\./);
  assert.doesNotMatch(html, /ai\.impo:\/\/widget/);
});

test("copy and share turn each widget into its summary on its own line", () => {
  const json = JSON.stringify({
    kind: "widget",
    summary: "Spending by category",
    document: "{}",
  });
  assert.equal(
    replyLinksAsLabels(
      `Before\n\n${widgetBlock(json)}\n\nAfter\n\n${widgetBlock("{nope")}\n\nEnd`,
    ),
    "Before\n\nSpending by category\n\nAfter\n\n\nEnd",
  );
  const code = "```js\n[x](ai.impo://reply)\n```";
  assert.equal(replyLinksAsLabels(code), code);
});
