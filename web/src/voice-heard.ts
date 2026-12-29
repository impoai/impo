const kept = 3000;
const storageKey = (account: string) => `impo:voice-heard:${encodeURIComponent(account)}:messages`;
const accounts = new Map<string, Set<string>>();
const listeners = new Set<() => void>();

function heardBy(account: string): Set<string> {
  let heard = accounts.get(account);
  if (heard) return heard;
  let saved: unknown;
  try { saved = JSON.parse(globalThis.localStorage?.getItem(storageKey(account)) ?? "[]"); } catch {}
  heard = new Set(Array.isArray(saved) ? saved.filter((id): id is string => typeof id === "string") : []);
  accounts.set(account, heard);
  return heard;
}

export const heardVoice = (account: string, messageId: string) => heardBy(account).has(messageId);

export function rememberHeardVoice(account: string, messageId: string) {
  if (heardVoice(account, messageId)) return;
  accounts.delete(account);
  const heard = new Set([...heardBy(account), messageId].slice(-kept));
  accounts.set(account, heard);
  try { globalThis.localStorage?.setItem(storageKey(account), JSON.stringify([...heard])); } catch {}
  listeners.forEach((listener) => listener());
}

export function forgetHeardVoices(account: string) {
  accounts.delete(account);
  listeners.forEach((listener) => listener());
}

export function onHeardVoices(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}
