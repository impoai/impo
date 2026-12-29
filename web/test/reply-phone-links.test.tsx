import assert from "node:assert/strict";
import test from "node:test";
import { renderToStaticMarkup } from "react-dom/server";
import { JSDOM } from "jsdom";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import remarkMath from "remark-math";
import { remarkReplyPhoneLinks } from "../src/reply-phone-links";

const render = (text: string, plugins = [remarkGfm, remarkMath, remarkReplyPhoneLinks]) => JSDOM.fragment(renderToStaticMarkup(
  <ReactMarkdown remarkPlugins={plugins} urlTransform={(url) => /^(tel|https):/.test(url) ? url : ""}>{text}</ReactMarkdown>));

test("finished Markdown links dialable numbers without rewriting their displayed words", () => {
  const fragment = render([
    "## Phone (021) 6512-0008",
    "",
    "> Phone +1 (415) 555-1234",
    "",
    "* Phone **13900001111**",
    "",
    "| Support |",
    "| --- |",
    "| 4008208820 |",
    "",
    "Keep `13800138000`, $13900001111$, [4008208820](https://example.com), and order 20261210001 as they are.",
  ].join("\n"));
  const phones = [...fragment.querySelectorAll('[data-message-phone="true"]')];
  assert.deepEqual(phones.map((link) => [link.textContent, link.getAttribute("href")]), [
    ["(021) 6512-0008", "tel:02165120008"],
    ["+1 (415) 555-1234", "tel:+14155551234"],
    ["13900001111", "tel:13900001111"],
    ["4008208820", "tel:4008208820"],
  ]);
  assert.ok(fragment.querySelector('a[href="https://example.com"]'));
  assert.equal(fragment.querySelector("code")?.textContent, "13800138000");
  assert.equal(fragment.querySelector(".math [data-message-phone]"), null);
});

test("streaming replies retain formatted text without telephone links", () => {
  const fragment = render("Phone **13900001111**", [remarkGfm, remarkMath]);
  assert.equal(fragment.querySelector("strong")?.textContent, "13900001111");
  assert.equal(fragment.querySelector("[data-message-phone]"), null);
});
