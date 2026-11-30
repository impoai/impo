import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import remarkMath from "remark-math";
import rehypeKatex from "rehype-katex";
import { normalizeMath } from "../src/markdown.ts";

// contracts/response-math.md: the plugins content.tsx renders replies with.
// Without KaTeX, remark-math leaves each recognized formula as a math code element.
const render = (text: string, katex: boolean) =>
  renderToStaticMarkup(
    createElement(ReactMarkdown, {
      remarkPlugins: [remarkGfm, remarkMath],
      rehypePlugins: katex
        ? [[rehypeKatex, { strict: false, trust: false }]]
        : [],
      children: normalizeMath(text),
    }),
  );

const decode = (html: string) =>
  html
    .replace(/<[^>]+>/g, "")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&#x27;/g, "'")
    .replace(/&amp;/g, "&");
const squash = (tex: string) => tex.replace(/\s+/g, " ").trim();
const math =
  /<code class="language-math math-(inline|display)">([\s\S]*?)<\/code>/g;

const golden = JSON.parse(
  readFileSync(
    new URL("../../contracts/fixtures/response-math.json", import.meta.url),
    "utf8",
  ),
);
for (const scenario of golden.cases) {
  test(`shared contract: ${scenario.name}`, () => {
    const html = render(scenario.source, false);
    const formulas = [...html.matchAll(math)].map((match) => ({
      display: match[1] === "display",
      tex: squash(decode(match[2])),
    }));
    assert.deepEqual(
      formulas,
      scenario.formulas.map((formula: { display: boolean; tex: string }) => ({
        display: formula.display,
        tex: squash(formula.tex),
      })),
    );
    const visible = decode(html.replace(math, ""));
    for (const text of scenario.text)
      assert.ok(visible.includes(text), visible);
    assert.doesNotMatch(render(scenario.source, true), /katex-error/);
  });
}
