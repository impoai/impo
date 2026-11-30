import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { impoTheme } from "../src/theme.ts";
import { composerTheme } from "../src/composer-theme.ts";
import { impoTheme as builtImpo } from "../src/generated/impo.js";
import { impoComposerTheme as builtComposer } from "../src/generated/impo-composer.js";

// The app loads the generated theme (src/generated), not theme.ts. A token added to theme.ts without
// `npm run theme` is undefined at runtime, so `var(--token)` draws nothing.
const keys = (tokens: Record<string, unknown> | undefined) =>
  Object.keys(tokens ?? {}).sort();

for (const [name, source, built, css] of [
  ["impo", impoTheme, builtImpo, "../src/generated/impo.css"],
  ["composer", composerTheme, builtComposer, "../src/generated/composer.css"],
] as const) {
  test(`the generated ${name} theme has every token of its source (run npm run theme)`, () => {
    assert.deepEqual(keys(built.tokens), keys(source.tokens));
    assert.deepEqual(keys(built.localTokens), keys(source.localTokens));
    const text = readFileSync(new URL(css, import.meta.url), "utf8");
    for (const token of keys(source.localTokens))
      assert.ok(text.includes(`${token}:`), `${token} missing from ${css}`);
  });
}
