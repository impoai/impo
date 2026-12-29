import { createIntl, createIntlCache } from '@formatjs/intl';
import english from '../../web/src/i18n/en.json';
import {
  languageChoice, resolveInterfaceLanguage, type InterfaceLanguage, type InterfaceLanguageState,
} from '../../web/src/i18n/languages';

type MessageId = keyof typeof english;

async function loadCatalog(language: InterfaceLanguage): Promise<Record<MessageId, string>> {
  switch (language) {
    case 'zh-CN':
      return (await import('../../web/src/i18n/zh-CN.json')).default;
    case 'zh-TW':
      return (await import('../../web/src/i18n/zh-TW.json')).default;
    case 'ja-JP':
      return (await import('../../web/src/i18n/ja.json')).default;
    case 'ko-KR':
      return (await import('../../web/src/i18n/ko.json')).default;
    case 'es-ES':
      return (await import('../../web/src/i18n/es.json')).default;
    default:
      return english;
  }
}

const cache = createIntlCache();
let current: InterfaceLanguageState = { choice: 'system', language: 'en-US' };
let intl = createIntl({ locale: 'en-US', messages: english }, cache);
let change = 0;

export const desktopLanguage = () => current;
export const desktopLanguageHeader = () => ({ 'Accept-Language': current.language });

export async function applyDesktopLanguage(value: unknown, preferred: readonly string[]) {
  const generation = ++change;
  const choice = languageChoice(value);
  const language = resolveInterfaceLanguage(choice, preferred);
  const messages = await loadCatalog(language).catch(() => english);
  if (generation === change) {
    current = { choice, language };
    intl = createIntl({ locale: language, defaultLocale: 'en-US', messages }, cache);
  }
  return current;
}

export const t = (id: MessageId, values?: Record<string, string | number | boolean | Date | null | undefined>) =>
  intl.formatMessage({ id, defaultMessage: english[id] }, values);
