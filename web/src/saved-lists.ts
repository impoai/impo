import type { QueryClient } from "@tanstack/react-query";

const maxSize = 600_000;

export function savedListKey(account: string, owner?: string) {
  const base = `impo:lists:${encodeURIComponent(account)}`;
  return owner ? `${base}~${owner.toLowerCase()}` : `${base}:`;
}

export function isSavedList(key: readonly unknown[]) {
  const [first, second] = key;
  if (key.length === 1) return first === "/scheduled-tasks" || first === "/gadgets" || first === "/memories/summary";
  if (key.length === 2) return (first === "/tasks" && second === "pages") || (first === "feed" && second === "")
    || first === "/subscription/stripe";
  return key.length === 3 && first === "memories" && second === "preview";
}

type Entry = { key: readonly unknown[]; data: unknown; at: number };

function firstPage(data: unknown) {
  if (!data || typeof data !== "object" || !("pages" in data) || !("pageParams" in data)) return data;
  const { pages, pageParams } = data as { pages: unknown[]; pageParams: unknown[] };
  return Array.isArray(pages) && Array.isArray(pageParams)
    ? { pages: pages.slice(0, 1), pageParams: pageParams.slice(0, 1) } : data;
}

export function savedEntries(cache: QueryClient): Entry[] {
  return cache.getQueryCache().getAll()
    .filter((query) => isSavedList(query.queryKey) && query.state.data !== undefined && query.state.status === "success")
    .map((query) => ({ key: query.queryKey, data: firstPage(query.state.data), at: query.state.dataUpdatedAt }));
}

export function encodeSavedLists(entries: Entry[]) {
  const sized = entries.map((entry) => ({ entry, text: JSON.stringify(entry) }));
  sized.sort((a, b) => a.text.length - b.text.length);
  const kept: Entry[] = [];
  let size = 0;
  for (const { entry, text } of sized) {
    if (size + text.length > maxSize) break;
    kept.push(entry);
    size += text.length;
  }
  return JSON.stringify({ v: 1, entries: kept });
}

export function decodeSavedLists(text: string | null): Entry[] {
  if (!text) return [];
  try {
    const value = JSON.parse(text) as { v?: number; entries?: Entry[] };
    if (value.v !== 1 || !Array.isArray(value.entries)) return [];
    return value.entries.filter((entry) => Array.isArray(entry?.key) && isSavedList(entry.key)
      && entry.data !== undefined && typeof entry.at === "number");
  } catch {
    return [];
  }
}

function storage(): Storage | undefined {
  try {
    return globalThis.localStorage;
  } catch {
    return undefined;
  }
}

export function restoreSavedLists(cache: QueryClient, key: string, store = storage()) {
  let text: string | null = null;
  try {
    text = store?.getItem(key) ?? null;
  } catch {}
  for (const entry of decodeSavedLists(text)) {
    if (cache.getQueryData(entry.key) !== undefined) continue;
    cache.setQueryData(entry.key, entry.data, { updatedAt: entry.at });
    void cache.invalidateQueries({ queryKey: entry.key, exact: true, refetchType: "none" });
  }
}

export function keepSavedLists(cache: QueryClient, key: string, store = storage()) {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const write = () => {
    timer = undefined;
    try {
      store?.setItem(key, encodeSavedLists(savedEntries(cache)));
    } catch {}
  };
  const unsubscribe = cache.getQueryCache().subscribe((event) => {
    if (event.type !== "updated" || event.action.type !== "success" || !isSavedList(event.query.queryKey)) return;
    if (timer === undefined) timer = setTimeout(write, 1000);
  });
  return () => {
    unsubscribe();
    if (timer !== undefined) clearTimeout(timer);
  };
}

export function forgetSavedLists(key: string, store = storage()) {
  try {
    store?.removeItem(key);
  } catch {}
}
