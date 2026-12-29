import { t } from "./i18n/runtime";
export const CATALOG_ADDRESS = "https://impo.ai/stickers/v1/catalog.json";
export const RECENT_LIMIT = 20;
export const MADE_FILE_LIMIT = 65_536;
export const LOTTIE_LIMIT = 8 * 1024 * 1024;
export const MESSAGE_SIZE = 150;
export const PANEL_HEIGHT = 300;
export const PANEL_WIDTH = 376;
export const CELL_SIZE = 72;
export const RECENT_SHELF = "recent";
export const MADE_SHELF = "made";

export interface Sticker {
  id: string;
  emoji: string;
  name: string;
  format: string;
  file: string;
  sha256: string;
  bytes: number;
}

export interface StickerPack {
  id: string;
  title: string;
  stickers: Sticker[];
}

export interface StickerCatalog {
  version: number;
  base: string;
  credit: string;
  source?: string;
  packs: StickerPack[];
}

export interface MadeSticker {
  id: string;
  emoji: string;
  title: string;
  sha256: string;
  bytes: number;
  createdAt?: string;
}

export interface SavedSticker {
  id: string;
  emoji: string;
  title: string;
  sha256?: string;
  bytes?: number;
  addedAt?: string;
}

export interface SavedStickerList {
  stickers: SavedSticker[];
  limit: number;
}

export interface StickerShelf {
  id: string;
  title: string;
  stickers: Sticker[];
}

export function parseCatalog(value: unknown): StickerCatalog | undefined {
  const catalog = value as Partial<StickerCatalog> | null;
  if (!catalog || typeof catalog.base !== "string" || typeof catalog.credit !== "string" || !Array.isArray(catalog.packs)) return undefined;
  const packs = catalog.packs.filter((pack): pack is StickerPack =>
    !!pack && typeof pack.id === "string" && typeof pack.title === "string" && Array.isArray(pack.stickers))
    .map((pack) => ({ id: pack.id, title: pack.title, stickers: pack.stickers.filter(isSticker) }));
  return { version: Number(catalog.version) || 1, base: catalog.base, credit: catalog.credit, source: catalog.source, packs };
}

function isSticker(value: unknown): value is Sticker {
  const sticker = value as Partial<Sticker> | null;
  return !!sticker && typeof sticker.id === "string" && typeof sticker.emoji === "string" && typeof sticker.file === "string" &&
    typeof sticker.sha256 === "string" && typeof sticker.format === "string";
}

export function catalogIndex(catalog: StickerCatalog): Map<string, Sticker> {
  const index = new Map<string, Sticker>();
  for (const pack of catalog.packs) for (const sticker of pack.stickers) if (!index.has(sticker.id)) index.set(sticker.id, sticker);
  return index;
}

export function stickerURL(catalog: StickerCatalog, sticker: Sticker): string | undefined {
  try {
    const url = new URL(sticker.file, catalog.base);
    return url.protocol === "https:" ? url.href : undefined;
  } catch {
    return undefined;
  }
}

export const madeAsSticker = (made: MadeSticker): Sticker =>
  ({ id: made.id, emoji: made.emoji, name: made.title, format: "tgs", file: made.id, sha256: made.sha256, bytes: made.bytes });

export const recentAfter = (list: string[], sending: string) => [sending, ...list.filter((id) => id !== sending)].slice(0, RECENT_LIMIT);

export const shownRecent = (list: string[], index: Map<string, Sticker>) =>
  list.flatMap((id) => { const sticker = index.get(id); return sticker ? [sticker] : []; });

export const isMadeSticker = (id: string) => /^made\/[0-9a-f]{24}$/.test(id);

export function linkedSticker(address: string): string | undefined {
  const prefix = "ai.impo://sticker/";
  if (!address.startsWith(prefix)) return undefined;
  const id = address.slice(prefix.length);
  return isMadeSticker(id) ? id : undefined;
}

export function stickerShelves(catalog: StickerCatalog, recent: string[], saved: Sticker[]): StickerShelf[] {
  const index = catalogIndex(catalog);
  for (const sticker of saved) if (!index.has(sticker.id)) index.set(sticker.id, sticker);
  const recentStickers = shownRecent(recent, index);
  return [
    ...(recentStickers.length ? [{ id: RECENT_SHELF, title: t("stickerRules.recent"), stickers: recentStickers }] : []),
    { id: MADE_SHELF, title: t("stickers.myStickers"), stickers: saved },
    ...catalog.packs.map((pack) => ({ id: pack.id, title: pack.title, stickers: pack.stickers })),
  ];
}

export function catalogShelves(catalog: StickerCatalog): StickerShelf[] {
  return catalog.packs.map((pack) => ({ id: pack.id, title: pack.title, stickers: pack.stickers }));
}

export function shelfAtOffset(starts: { id: string; top: number }[], scrollTop: number): string | undefined {
  let found = starts[0]?.id;
  for (const start of starts) if (start.top <= scrollTop + 1) found = start.id; else break;
  return found;
}

export const gridColumns = (width: number) => Math.max(5, Math.floor((width - 16) / CELL_SIZE));

export interface StickerLink { label: string; id: string }

const STICKER_LINK = /!?\[([^[\]\n]+)\]\(ai\.impo:\/\/sticker\/(made\/[0-9a-f]{24})\)/g;
export const STICKER_MARKER = "](ai.impo://sticker/";
const QUIET = /^[\s\p{P}\p{S}\p{M}‍]*$/u;

export function stickerLinks(line: string): { text?: string; links: StickerLink[] } | undefined {
  if (!line.includes(STICKER_MARKER)) return undefined;
  const links = [...line.matchAll(STICKER_LINK)].map((match) => ({ label: match[1], id: match[2] }));
  if (!links.length) return undefined;
  const text = line.replace(STICKER_LINK, "$1");
  let rest = text;
  for (const link of links) rest = rest.split(link.label).join("");
  return { text: QUIET.test(rest) ? undefined : text, links };
}

export async function sha256Hex(bytes: ArrayBuffer | Uint8Array): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", bytes as BufferSource);
  return [...new Uint8Array(digest)].map((byte) => byte.toString(16).padStart(2, "0")).join("");
}

export async function lottieJSON(tgs: Uint8Array): Promise<string> {
  if (tgs.length < 18 || tgs[0] !== 0x1f || tgs[1] !== 0x8b || tgs[2] !== 8) throw new Error("not gzip");
  const stream = new Blob([tgs as BlobPart]).stream().pipeThrough(new DecompressionStream("gzip"));
  const reader = stream.getReader();
  const chunks: Uint8Array[] = [];
  let size = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.length;
    if (size > LOTTIE_LIMIT) {
      await reader.cancel();
      throw new Error("too large");
    }
    chunks.push(value);
  }
  if (!size) throw new Error("damaged");
  return new TextDecoder().decode(await new Blob(chunks as BlobPart[]).arrayBuffer());
}
