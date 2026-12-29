import { t } from "./i18n/runtime";
import { debugFetch } from "./network-debug";
import { downloadRevision, keptDownload, rememberDownload, stickerDownloadScope } from "./api/download-cache";
import { ApiError, type ImpoClient } from "./api/client";
import { forgetStickerSnapshots } from "./sticker-snapshots";
import {
  CATALOG_ADDRESS,
  MADE_FILE_LIMIT,
  catalogIndex,
  isMadeSticker,
  lottieJSON,
  parseCatalog,
  recentAfter,
  sha256Hex,
  stickerURL,
  type MadeSticker,
  type SavedStickerList,
  type Sticker,
  type StickerCatalog,
} from "./sticker-rules";

const REFRESH_MS = 600_000;
const MISSING_MS = 300_000;
const CATALOG_KEY = "impo:stickers:catalog";

type Listener = () => void;

export type StickerPrompt = "full" | "manage";

export interface StickerSnapshot {
  catalog?: StickerCatalog;
  failed: boolean;
  saved: Sticker[];
  limit: number;
  prompt?: StickerPrompt;
  notice?: string;
}

class StickerStore {
  private snapshot: StickerSnapshot = { failed: false, saved: [], limit: 300 };
  private listeners = new Set<Listener>();
  private index = new Map<string, Sticker>();
  private savedEmoji = new Map<string, string>();
  private savedKey?: string;
  private noticeTimer?: number;
  private refreshedAt?: number;
  private forcedAt?: number;
  private catalogLoad?: Promise<void>;
  private loads = new Map<string, Promise<object | undefined>>();
  private animations = new Map<string, object>();
  private missing = new Map<string, number>();
  private api?: ImpoClient;

  subscribe = (listener: Listener) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  get = () => this.snapshot;

  clearDownloads() {
    forgetStickerSnapshots();
    this.animations.clear();
    this.missing.clear();
  }

  private set(next: Partial<StickerSnapshot>) {
    this.snapshot = { ...this.snapshot, ...next };
    for (const listener of this.listeners) listener();
  }

  connect(api: ImpoClient) {
    this.api = api;
  }

  async loadCatalog(force = false): Promise<void> {
    if (this.catalogLoad) return this.catalogLoad;
    const now = Date.now();
    if (this.snapshot.catalog) {
      if (force) {
        if (this.forcedAt && now - this.forcedAt < REFRESH_MS) return;
        this.forcedAt = now;
      } else if (this.refreshedAt && now - this.refreshedAt < REFRESH_MS) return;
    }
    this.catalogLoad = this.fillCatalog(force).finally(() => { this.catalogLoad = undefined; });
    return this.catalogLoad;
  }

  private async fillCatalog(force: boolean) {
    if (!this.snapshot.catalog) {
      const kept = readKeptCatalog();
      if (kept) {
        this.use(kept.catalog);
        if (!force && Date.now() - kept.saved < REFRESH_MS) { this.refreshedAt = kept.saved; return; }
      }
    }
    try {
      const response = await debugFetch(CATALOG_ADDRESS, { cache: "no-cache", credentials: "omit" }, fetch, "/stickers/catalog");
      if (response.status !== 200) throw new Error(`catalog ${response.status}`);
      const text = await response.text();
      const catalog = parseCatalog(JSON.parse(text));
      if (!catalog) throw new Error("catalog unreadable");
      this.use(catalog);
      this.refreshedAt = Date.now();
      try { localStorage.setItem(CATALOG_KEY, JSON.stringify({ saved: this.refreshedAt, text })); } catch {}
    } catch {
      if (!this.snapshot.catalog) this.set({ failed: true });
    }
  }

  private use(catalog: StickerCatalog) {
    this.index = catalogIndex(catalog);
    this.set({ catalog, failed: false });
  }

  private showKept() {
    const key = this.api?.scope ?? "local";
    if (this.savedKey === key) return;
    this.savedKey = key;
    let kept: SavedStickerList | undefined;
    try { kept = JSON.parse(localStorage.getItem(savedKey(key)) ?? "null") ?? undefined; } catch {}
    this.useSaved(kept && Array.isArray(kept.stickers) ? kept : { stickers: [], limit: this.snapshot.limit });
  }

  private useSaved(list: SavedStickerList) {
    for (const sticker of list.stickers) this.savedEmoji.set(sticker.id, sticker.emoji);
    this.set({
      limit: Number(list.limit) || 300,
      saved: list.stickers.map((item) => this.index.get(item.id) ??
        { id: item.id, emoji: item.emoji, name: item.title, format: "tgs", file: item.id, sha256: item.sha256 ?? "", bytes: item.bytes ?? 0 }),
    });
  }

  async loadSaved() {
    const api = this.api;
    if (!api) { this.savedKey = undefined; this.set({ saved: [] }); return; }
    this.showKept();
    const key = this.savedKey;
    try {
      const list = await api.get<SavedStickerList>("/stickers/saved");
      if (this.savedKey !== key || !Array.isArray(list.stickers)) return;
      this.useSaved(list);
      try { localStorage.setItem(savedKey(key!), JSON.stringify(list)); } catch {}
    } catch {}
  }

  isSaved(id: string) {
    return this.snapshot.saved.some((sticker) => sticker.id === id);
  }

  async add(id: string) {
    const api = this.api;
    if (!api) return;
    try {
      await api.mutate(`/stickers/saved/${id}`, {}, "PUT");
      this.tell(t("stickers.added"));
      await this.loadSaved();
    } catch (error) {
      if (error instanceof ApiError && error.code === "sticker_list_full") this.set({ prompt: "full" });
      else this.tell(t("stickers.couldNotAdd"));
    }
  }

  async remove(ids: string[]): Promise<boolean> {
    const api = this.api;
    if (!api) return false;
    const results = await Promise.all(ids.map((id) =>
      api.mutate(`/stickers/saved/${id}`, undefined, "DELETE").then(() => id, () => undefined)));
    const removed = new Set(results.filter((id): id is string => !!id));
    this.set({ saved: this.snapshot.saved.filter((sticker) => !removed.has(sticker.id)) });
    if (removed.size < ids.length) this.tell(t("stickers.couldNotRemove"));
    await this.loadSaved();
    return removed.size > 0;
  }

  manage() {
    this.set({ prompt: "manage" });
  }

  dismiss() {
    this.set({ prompt: undefined });
  }

  private tell(notice: string) {
    window.clearTimeout(this.noticeTimer);
    this.set({ notice });
    this.noticeTimer = window.setTimeout(() => this.set({ notice: undefined }), 2500);
  }

  sticker(id: string): Sticker | undefined {
    return this.index.get(id) ?? this.snapshot.saved.find((sticker) => sticker.id === id);
  }

  emoji(id: string): string | undefined {
    return this.sticker(id)?.emoji ?? this.savedEmoji.get(id);
  }

  private cacheKey(id: string, api?: ImpoClient) {
    return isMadeSticker(id) ? `${api?.scope ?? "local"}|${id}` : id;
  }

  cached(id: string, api = this.api): object | undefined {
    return this.animations.get(this.cacheKey(id, api));
  }

  async animation(id: string, api = this.api): Promise<object | undefined> {
    this.showKept();
    const kept = this.cached(id, api);
    if (kept) return kept;
    if (isMadeSticker(id)) return this.madeAnimation(id, api);
    const loading = this.loads.get(id);
    if (loading) return loading;
    if (!this.index.has(id)) await this.loadCatalog();
    if (!this.index.has(id)) await this.loadCatalog(true);
    const sticker = this.index.get(id);
    const catalog = this.snapshot.catalog;
    const url = sticker && sticker.format === "tgs" && catalog ? stickerURL(catalog, sticker) : undefined;
    if (!sticker || !url) return undefined;
    return this.load(id, () => catalogFile(sticker, url));
  }

  private async madeAnimation(id: string, api?: ImpoClient) {
    if (!api || api.controller.signal.aborted) return undefined;
    const key = `${api.scope}|${id}`;
    const loading = this.loads.get(key);
    if (loading) return loading;
    const failed = this.missing.get(key);
    if (failed && Date.now() - failed < MISSING_MS) return undefined;
    const animation = await this.load(key, () => madeFile(api, id), this.cacheKey(id, api));
    if (!animation && !api.controller.signal.aborted) this.missing.set(key, Date.now());
    return animation;
  }

  private load(key: string, read: () => Promise<Uint8Array | undefined>, cacheKey = key): Promise<object | undefined> {
    const existing = this.loads.get(key);
    if (existing) return existing;
    const started = downloadRevision();
    const job = (async () => {
      try {
        const bytes = await read();
        if (!bytes) return undefined;
        const animation = JSON.parse(await lottieJSON(bytes)) as object;
        if (started === downloadRevision()) {
          if (this.animations.size >= 120) this.animations.delete(this.animations.keys().next().value!);
          this.animations.set(cacheKey, animation);
        }
        return animation;
      } catch {
        return undefined;
      } finally {
        this.loads.delete(key);
      }
    })();
    this.loads.set(key, job);
    return job;
  }

  recent(account: string | undefined): string[] {
    try {
      const value = JSON.parse(localStorage.getItem(recentKey(account)) ?? "[]");
      return Array.isArray(value) ? value.filter((id): id is string => typeof id === "string") : [];
    } catch {
      return [];
    }
  }

  sent(id: string, account: string | undefined) {
    try { localStorage.setItem(recentKey(account), JSON.stringify(recentAfter(this.recent(account), id))); } catch {}
  }
}

const recentKey = (account: string | undefined) => `impo:stickers:recent:${account ?? "local"}`;
const savedKey = (scope: string) => `impo:stickers:saved:${scope}`;

function readKeptCatalog(): { catalog: StickerCatalog; saved: number } | undefined {
  try {
    const kept = JSON.parse(localStorage.getItem(CATALOG_KEY) ?? "null") as { saved?: number; text?: string } | null;
    const catalog = kept?.text ? parseCatalog(JSON.parse(kept.text)) : undefined;
    return catalog ? { catalog, saved: Number(kept?.saved) || 0 } : undefined;
  } catch {
    return undefined;
  }
}

async function catalogFile(sticker: Sticker, url: string): Promise<Uint8Array | undefined> {
  const started = downloadRevision();
  const kept = await keptDownload(stickerDownloadScope, sticker.id);
  if (kept) {
    const bytes = new Uint8Array(await kept.arrayBuffer());
    if (await sha256Hex(bytes) === sticker.sha256.toLowerCase()) return bytes;
  }
  const response = await debugFetch(url, { credentials: "omit" }, fetch, "/stickers/{id}");
  if (response.status !== 200) return undefined;
  const bytes = new Uint8Array(await response.arrayBuffer());
  if (await sha256Hex(bytes) !== sticker.sha256.toLowerCase()) return undefined;
  void rememberDownload(stickerDownloadScope, sticker.id, new Blob([bytes]), started);
  return bytes;
}

async function madeFile(api: ImpoClient, id: string): Promise<Uint8Array | undefined> {
  const started = downloadRevision();
  const kept = await keptDownload(api.scope, id);
  api.controller.signal.throwIfAborted();
  if (kept) return new Uint8Array(await kept.arrayBuffer());
  const bytes = await downloadMadeSticker(api, id);
  if (!bytes) return undefined;
  void rememberDownload(api.scope, id, new Blob([Uint8Array.from(bytes)]), started);
  return bytes;
}

export async function downloadMadeSticker(api: ImpoClient, id: string): Promise<Uint8Array | undefined> {
  if (!isMadeSticker(id)) return undefined;
  const path = `/stickers/${id}`;
  const response = await api.response(`${path}/file`);
  const bytes = new Uint8Array(await response.arrayBuffer());
  if (!bytes.length || bytes.length > MADE_FILE_LIMIT) return undefined;

  const etag = /^(?:W\/)?"([0-9a-f]{64})"$/i.exec(response.headers.get("ETag") ?? "")?.[1];
  let digest = etag;
  if (!digest) {
    const { sticker } = await api.get<{ sticker?: MadeSticker }>(path);
    if (sticker?.id !== id || sticker.bytes !== bytes.length || typeof sticker.sha256 !== "string") return undefined;
    digest = sticker.sha256;
  }
  const hash = await sha256Hex(bytes);
  api.controller.signal.throwIfAborted();
  return hash === digest.toLowerCase() ? bytes : undefined;
}

export const stickerStore = new StickerStore();
