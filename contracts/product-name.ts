/**
 * The product name in the browser's first language: 应诺 in Simplified Chinese, 應諾 in
 * Traditional Chinese, Impo in every other language: the name under the app icon on iOS, Android
 * and Mac. Web and Desktop show it wherever the name stands alone (tab, window, wordmark, sidebar,
 * version line, About panel); English sentences keep "Impo".
 */
export function productName(
  languages: readonly string[] = typeof navigator === "undefined" ? [] : navigator.languages,
): string {
  const first = languages[0];
  if (!first) return "Impo";
  let locale: Intl.Locale;
  try {
    locale = new Intl.Locale(first).maximize();
  } catch {
    return "Impo";
  }
  if (locale.language !== "zh") return "Impo";
  return locale.script === "Hant" ? "應諾" : "应诺";
}

/** The Latin wordmark is set tight; a Chinese name is marked so it keeps its natural spacing. */
export function productNameLanguage(name: string): "zh" | undefined {
  return /^[\x00-\x7f]*$/.test(name) ? undefined : "zh";
}
