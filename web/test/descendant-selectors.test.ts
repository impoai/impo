import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import test from "node:test";
import { directDescendants, nestedDescendantCount } from "../descendant-selectors";

test("a descendant rule names its target last and keeps its specificity", () => {
  assert.equal(directDescendants(".a.a:where(.b:has(:focus-visible) *):not(#\\#){top:0}"),
    ":where(.b:has(:focus-visible)) .a.a:not(#\\#){top:0}");
  assert.equal(directDescendants(".a.a:where(.b:active:not(:has(a:active,button:active)) *):not(#\\#)::after{top:0}"),
    ":where(.b:active:not(:has(a:active,button:active))) .a.a:not(#\\#)::after{top:0}");
  assert.equal(directDescendants(".a:where(.b *, .c *){top:0}"), ".a:where(.b *, .c *){top:0}");
});

test("no component library rule can restyle every element of the page", () => {
  const css = readFileSync(fileURLToPath(import.meta.resolve("@astryxdesign/core/astryx.css")), "utf8");
  assert.ok(nestedDescendantCount(css) > 0);
  const direct = directDescendants(css);
  assert.equal(nestedDescendantCount(direct), 0);
  assert.equal(direct.match(/\{/g)?.length, css.match(/\{/g)?.length);
});
