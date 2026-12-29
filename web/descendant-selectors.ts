import type { Plugin } from "vite";

const nestedDescendant = /((?:\.[\w-]+)+):where\(([^{},]*(?:\([^{}]*\)[^{},]*)*) \*\)((?::not\(#\\#\))*(?:::[\w-]+)?)(?=\s*[{,])/g;

function hasTopLevelComma(selector: string) {
  let depth = 0;
  for (const char of selector) {
    if (char === "(") depth++;
    else if (char === ")") depth--;
    else if (char === "," && depth === 0) return true;
  }
  return false;
}

export const directDescendants = (css: string) =>
  css.replace(nestedDescendant, (rule, target: string, ancestor: string, rest: string) =>
    hasTopLevelComma(ancestor) ? rule : `:where(${ancestor}) ${target}${rest}`);

export const nestedDescendantCount = (css: string) =>
  [...css.matchAll(/:where\([^{}]* \*\)/g)].length;

export function descendantSelectors(): Plugin {
  return {
    name: "impo-descendant-selectors",
    enforce: "pre",
    transform(code, id) {
      if (!/@astryxdesign\/core\/.*astryx\.css(?:\?|$)/.test(id)) return;
      const css = directDescendants(code);
      if (nestedDescendantCount(css)) this.error("astryx.css has a descendant selector that restyles the whole page. Update web/descendant-selectors.ts.");
      return { code: css, map: null };
    },
  };
}
