import assert from "node:assert/strict";
import test from "node:test";
import { renderToStaticMarkup } from "react-dom/server";
import { JSDOM } from "jsdom";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import { remarkReplyAddresses } from "../src/reply-addresses";

const render = (text: string) => JSDOM.fragment(renderToStaticMarkup(
  <ReactMarkdown remarkPlugins={[remarkGfm, remarkReplyAddresses]}>{text}</ReactMarkdown>));
const links = (text: string) => [...render(text).querySelectorAll("a")].map((link) => link.getAttribute("href"));

test("full-width punctuation ends a bare address and the words stay", () => {
  const text = "来源：https://example.com/a。另见（https://example.com/b），https://example.com/c，https://example.com/d这里";
  assert.deepEqual(links(text), ["https://example.com/a", "https://example.com/b", "https://example.com/c", "https://example.com/d"]);
  assert.equal(render(text).textContent, text);
});

test("other links stay as they are", () => {
  assert.deepEqual(links("https://example.com/a|b and https://example.com/(c)."), ["https://example.com/a%7Cb", "https://example.com/(c)"]);
  assert.deepEqual(links("https://zh.wikipedia.org/wiki/中文"), [encodeURI("https://zh.wikipedia.org/wiki/中文")]);
  assert.deepEqual(links("[https://example.com/a。](https://example.com/a。)"), [encodeURI("https://example.com/a。")]);
  assert.deepEqual(links("`https://example.com/a。`"), []);
});
