import type { ProviderMessagesByLocale } from "@astryxdesign/core/i18n";
import { createIntl, createIntlCache } from "react-intl";
import type { ReactNode } from "react";
import { english, loadCatalog, type MessageId } from "./catalog";
import {
  languageChoice,
  resolveInterfaceLanguage,
  type InterfaceLanguage,
  type InterfaceLanguageState,
  type LanguageChoice,
} from "./languages";

const storageKey = "impo:language";
const cache = createIntlCache();
const listeners = new Set<() => void>();
const browserLanguages = () => {
  const device = globalThis.navigator;
  return device?.languages?.length ? device.languages : device?.language ? [device.language] : [];
};
function savedChoice(): LanguageChoice {
  try {
    return languageChoice(globalThis.localStorage?.getItem(storageKey));
  } catch {
    return "system";
  }
}

function browserState(choice = savedChoice()): InterfaceLanguageState {
  return { choice, language: resolveInterfaceLanguage(choice, browserLanguages()) };
}

let current: InterfaceLanguageState = browserState();
let intl = createIntl({ locale: "en-US", messages: english }, cache);
let change = 0;
type AdditionalMessages = (language: InterfaceLanguage) => Promise<Record<string, string>>;
let loadAdditionalMessages: AdditionalMessages | undefined;
type ControlMessages = {
  astryx?: ProviderMessagesByLocale;
  clerk?: typeof import("@clerk/localizations/zh-CN").zhCN;
};
async function loadControlMessages(language: InterfaceLanguageState["language"]): Promise<ControlMessages> {
  switch (language) {
    case "zh-CN":
      return {
        astryx: { [language]: (await import("@astryxdesign/core/locales/zh-CN.generated.js")).default },
        clerk: (await import("@clerk/localizations/zh-CN")).zhCN,
      };
    case "zh-TW":
      return {
        astryx: { [language]: (await import("@astryxdesign/core/locales/zh-TW.generated.js")).default },
        clerk: (await import("@clerk/localizations/zh-TW")).zhTW,
      };
    case "ja-JP":
      return {
        astryx: { [language]: (await import("@astryxdesign/core/locales/ja-JP.generated.js")).default },
        clerk: (await import("@clerk/localizations/ja-JP")).jaJP,
      };
    case "ko-KR":
      return {
        astryx: { [language]: (await import("@astryxdesign/core/locales/ko-KR.generated.js")).default },
        clerk: (await import("@clerk/localizations/ko-KR")).koKR,
      };
    case "es-ES":
      return {
        astryx: { [language]: (await import("@astryxdesign/core/locales/es-ES.generated.js")).default },
        clerk: (await import("@clerk/localizations/es-MX")).esMX,
      };
    default:
      return {};
  }
}

let controls: ControlMessages = {};
export const controlMessages = () => controls;

interface DesktopLanguageBridge {
  readLanguage(): Promise<InterfaceLanguageState>;
  setLanguage(choice: LanguageChoice): Promise<InterfaceLanguageState>;
  onLanguage(listener: (state: InterfaceLanguageState) => void): () => void;
}

declare global {
  interface Window {
    impoDesktopLanguage?: DesktopLanguageBridge;
  }
}

export const languageState = () => current;
export const interfaceLanguage = () => current.language;
export const acceptLanguage = () => ({ "Accept-Language": interfaceLanguage() });
export const subscribeLanguage = (listener: () => void) => {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
};

export type MessageValues = Record<string, string | number | boolean | Date | null | undefined>;
export const formatMessage = (id: string, defaultMessage: string, values?: MessageValues) =>
  intl.formatMessage({ id, defaultMessage }, values);

export const t = (id: MessageId, values?: MessageValues) =>
  formatMessage(id, english[id], values);

export const rich = (id: MessageId, values: Record<string, (chunks: ReactNode[]) => ReactNode>) =>
  intl.formatMessage({ id, defaultMessage: english[id] }, values);

export const interfaceDate = (value: Date | number, options?: Intl.DateTimeFormatOptions) =>
  intl.formatDate(value, options);

export const interfaceTime = (value: Date | number, options?: Intl.DateTimeFormatOptions) =>
  intl.formatTime(value, options);

export const interfaceNumber = (number: number, options?: Intl.NumberFormatOptions) =>
  intl.formatNumber(number, options);

async function applyLanguage(state: InterfaceLanguageState) {
  const generation = ++change;
  const [messages, localizedControls, additional] = await Promise.all([
    loadCatalog(state.language).catch(() => english),
    loadControlMessages(state.language).catch(() => ({})),
    loadAdditionalMessages?.(state.language).catch(() => ({})),
  ]);
  if (generation !== change) return;
  current = state;
  controls = localizedControls;
  intl = createIntl({ locale: state.language, defaultLocale: "en-US", messages: { ...messages, ...additional } }, cache);
  document.documentElement.lang = state.language;
  document.title = t("app.windowTitle");
  document.querySelector('meta[name="description"]')?.setAttribute("content", t("app.description"));
  for (const listener of listeners) listener();
}

export async function initializeLanguage(additionalMessages?: AdditionalMessages) {
  loadAdditionalMessages = additionalMessages;
  const bridge = window.impoDesktopLanguage;
  if (bridge) {
    bridge.onLanguage((state) => { void applyLanguage(state); });
    const generation = change;
    const state = await bridge.readLanguage();
    if (generation === change) await applyLanguage(state);
  } else {
    window.addEventListener("languagechange", () => { void applyLanguage(browserState(current.choice)); });
    window.addEventListener("storage", (event) => {
      if (event.key === storageKey || event.key === null) void applyLanguage(browserState());
    });
    await applyLanguage(browserState());
  }
}

export async function selectLanguage(choice: LanguageChoice) {
  if (window.impoDesktopLanguage) {
    await applyLanguage(await window.impoDesktopLanguage.setLanguage(choice));
    return;
  }
  try {
    localStorage.setItem(storageKey, choice);
  } catch {}
  await applyLanguage(browserState(choice));
}
