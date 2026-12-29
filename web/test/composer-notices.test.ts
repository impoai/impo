import assert from "node:assert/strict";
import test from "node:test";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { JSDOM } from "jsdom";
import { ComposerNotices } from "../src/ComposerNotices";
import { styles } from "../src/styles";

test("the connection status and the timed Summon hint float over the list; notices that need a decision stay in the composer", () => {
  const notices = [
    "Incoming draft",
    "Saved message recovery",
    "Send error",
    "Gadget notice",
    "Microphone warning",
    "Voice recovery",
    "Group agent intro",
  ];
  const children = notices.map((notice) => createElement("p", { key: notice }, notice));
  for (const summonHint of [true, false]) {
    for (const status of [createElement("p", { className: "connection-status" }, "Reconnecting"), undefined]) {
      const markup = renderToStaticMarkup(createElement(ComposerNotices, { summonHint, status, children }));
      const fragment = JSDOM.fragment(markup);
      const inline = fragment.querySelector(".composer-inline-notices");
      assert.ok(inline);
      assert.deepEqual(Array.from(inline.children, (notice) => notice.textContent), notices);
      assert.equal(inline.querySelector(".group-ask-hint, .connection-status"), null);
      const overlays = fragment.querySelector(".composer-overlays");
      assert.equal(!!overlays, summonHint || !!status);
      assert.equal(overlays?.querySelectorAll(".group-ask-hint").length ?? 0, Number(summonHint));
      assert.equal(overlays?.querySelectorAll(".connection-status").length ?? 0, Number(!!status));
      assert.equal(inline.nextElementSibling?.className, overlays ? "composer-overlays" : undefined);
    }
  }
});

test("only the overlays are positioned above the composer outside its layout", () => {
  assert.match(styles, /\.composer-region\s*\{[^}]*position:\s*relative\b/);
  const rule = /\.composer-overlays\s*\{([^}]*)\}/.exec(styles)?.[1] ?? "";
  assert.match(rule, /position:\s*absolute\b/);
  assert.match(rule, /inset-block-end:\s*calc\(100%\s*\+/);
  const inlineRule = /\.composer-inline-notices\s*\{([^}]*)\}/.exec(styles)?.[1] ?? "";
  assert.match(inlineRule, /overflow-y:\s*auto\b/);
  assert.doesNotMatch(inlineRule, /position:\s*(absolute|fixed)\b/);
});
