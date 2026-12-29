export const interfaceLanguages = [
  { tag: "en-US", name: "English" },
  { tag: "zh-CN", name: "简体中文" },
  { tag: "zh-TW", name: "繁體中文" },
  { tag: "ja-JP", name: "日本語" },
  { tag: "ko-KR", name: "한국어" },
  { tag: "es-ES", name: "Español" },
  { tag: "fr-FR", name: "Français" },
  { tag: "de-DE", name: "Deutsch" },
  { tag: "pt-BR", name: "Português" },
] as const;

export type InterfaceLanguage = (typeof interfaceLanguages)[number]["tag"];
export const chineseInterface = (language: InterfaceLanguage) => language === "zh-CN" || language === "zh-TW";

const unfinishedCatalogs: readonly string[] = ["fr-FR", "de-DE", "pt-BR"];
export const appLanguageChoices = interfaceLanguages.filter(({ tag }) => !unfinishedCatalogs.includes(tag));
export type LanguageChoice = "system" | InterfaceLanguage;

export function languageChoice(value: unknown): LanguageChoice {
  return interfaceLanguages.find(({ tag }) => tag === value)?.tag ?? "system";
}

function supportedLanguage(tag: string): InterfaceLanguage | undefined {
  const parts = tag.replaceAll("_", "-").toLowerCase().split("-");
  if (parts[0] === "zh") {
    const traditional = parts.includes("hant") ||
      (!parts.includes("hans") && parts.some((part) => ["tw", "hk", "mo"].includes(part)));
    return traditional ? "zh-TW" : "zh-CN";
  }
  return interfaceLanguages.find((language) => language.tag.split("-")[0] === parts[0])?.tag;
}

export function matchInterfaceLanguage(preferred: readonly string[]): InterfaceLanguage {
  for (const deviceLanguage of preferred) {
    const language = supportedLanguage(deviceLanguage);
    if (language) return language;
  }
  return "en-US";
}

export const resolveInterfaceLanguage = (choice: LanguageChoice, preferred: readonly string[]) =>
  choice === "system" ? matchInterfaceLanguage(preferred) : choice;

export interface InterfaceLanguageState {
  choice: LanguageChoice;
  language: InterfaceLanguage;
}
