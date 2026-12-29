import type { ImpoClient } from "./api/client";
import type { DeliveredFile } from "./api/types";

export const FORWARD_MAX_MESSAGES = 30;
export const FORWARD_MAX_COMPOSER_FILES = 8;
export const FORWARD_QUOTE_LIMIT = 1500;
export const FORWARD_TEXT_LIMIT = 32_768;
export const GROUP_MESSAGE_BYTE_LIMIT = 60_000;

export type ForwardKind = { kind: "gameResult" } | { kind: "message" } | { kind: "sticker"; sticker: string } | { kind: "record" };

export interface ForwardItem {
  id: string;
  kind: ForwardKind;
  text: string;
  author: string;
  attachmentIds: string[];
  fileNames: string[];
  placed: boolean;
}

export interface ForwardEntry {
  item: ForwardItem;
  sequence: number;
  files: DeliveredFile[];
  deletable: boolean;
}

export interface ForwardOutgoing {
  clientMessageId: string;
  gameMessageId?: string;
  text: string;
  sticker?: string;
  attachmentIds: string[];
}

export interface CopiedAttachment {
  sourceId: string;
  attachment: {
    id: string;
    name: string;
    mediaType: string;
    sizeBytes: number;
    status: string;
    preview?: { fileId: string; width: number; height: number } | null;
    video?: unknown;
  };
}

export type ForwardChange = "added" | "removed" | "full" | "refused";

export interface ForwardSelection {
  active: boolean;
  ids: readonly string[];
}

export const noForwardSelection: ForwardSelection = { active: false, ids: [] };

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function isSelectable(item: ForwardItem): boolean {
  if (!item.placed) return false;
  if (item.kind.kind === "record") return false;
  if (item.kind.kind === "gameResult") return uuid.test(item.id);
  if (item.kind.kind === "sticker") return true;
  return !!item.text.trim() || item.attachmentIds.length > 0;
}

export function forwardAttachmentId(fileId: string): string | undefined {
  if (!fileId.startsWith("upload_")) return undefined;
  const id = fileId.slice("upload_".length);
  return uuid.test(id) ? id.toLowerCase() : undefined;
}

export function startSelection(item: ForwardItem): ForwardSelection {
  return { active: true, ids: isSelectable(item) ? [item.id] : [] };
}

export function toggleSelection(selection: ForwardSelection, item: ForwardItem): { selection: ForwardSelection; change: ForwardChange } {
  if (!selection.active || !isSelectable(item)) return { selection, change: "refused" };
  if (selection.ids.includes(item.id))
    return { selection: { active: true, ids: selection.ids.filter((id) => id !== item.id) }, change: "removed" };
  if (selection.ids.length >= FORWARD_MAX_MESSAGES) return { selection, change: "full" };
  return { selection: { active: true, ids: [...selection.ids, item.id] }, change: "added" };
}

export function keepSelection(selection: ForwardSelection, visible: ReadonlySet<string>): ForwardSelection {
  const ids = selection.ids.filter((id) => visible.has(id));
  return ids.length === selection.ids.length ? selection : { ...selection, ids };
}

export function orderedForward(ids: readonly string[], items: readonly ForwardItem[]): ForwardItem[] {
  const chosen = new Set(ids);
  return items.filter((item) => chosen.has(item.id) && isSelectable(item));
}

export function canDeleteSelected(ids: readonly string[], deletable: (id: string) => boolean): boolean {
  return ids.length > 0 && ids.every(deletable);
}

export const forwardClientMessageId = (batch: string, index: number) => `forward-${batch.toLowerCase()}-${index}`;

function characters(text: string): string[] {
  return typeof Intl.Segmenter === "function"
    ? Array.from(new Intl.Segmenter().segment(text), (part) => part.segment)
    : Array.from(text);
}

const utf8Length = (text: string) => new TextEncoder().encode(text).length;

export function clippedGroupMessage(text: string): string {
  if (text.length <= FORWARD_TEXT_LIMIT && (text.length <= GROUP_MESSAGE_BYTE_LIMIT / 3 || utf8Length(text) <= GROUP_MESSAGE_BYTE_LIMIT)) return text;
  const kept: string[] = [];
  let length = 0, bytes = 0;
  for (const character of characters(text)) {
    length += character.length;
    bytes += utf8Length(character);
    if (length > FORWARD_TEXT_LIMIT || bytes > GROUP_MESSAGE_BYTE_LIMIT) break;
    kept.push(character);
  }
  return kept.join("");
}

const oneLine = (text: string) => text.split(/\s+/u).filter(Boolean).join(" ");

export function forwardOutgoing(items: readonly ForwardItem[], batch: string): ForwardOutgoing[] {
  return items.flatMap((item, index): ForwardOutgoing[] => {
    const clientMessageId = forwardClientMessageId(batch, index);
    if (item.kind.kind === "record") return [];
    if (item.kind.kind === "gameResult") return [{ clientMessageId, gameMessageId: item.id, text: "", attachmentIds: [] }];
    if (item.kind.kind === "sticker") return [{ clientMessageId, text: "", sticker: item.kind.sticker, attachmentIds: [] }];
    const text = clippedGroupMessage(item.text.trim());
    if (!text && !item.attachmentIds.length) return [];
    return [{ clientMessageId, text, attachmentIds: item.attachmentIds.slice(0, FORWARD_MAX_COMPOSER_FILES) }];
  });
}

export function forwardQuote(items: readonly ForwardItem[], line: (author: string, text: string) => string, limit = FORWARD_QUOTE_LIMIT): string {
  const quoted = items.length === 1
    ? items[0].text.trim()
    : items.flatMap((item) => {
      const words = oneLine(item.text);
      const shown = words || item.fileNames.join(", ");
      return shown ? [line(item.author, shown)] : [];
    }).join("\n");
  const parts = characters(quoted);
  if (parts.length <= limit) return quoted;
  return parts.slice(0, Math.max(0, limit - 1)).join("") + "…";
}

export function forwardComposerFiles(items: readonly ForwardItem[], existing = 0): { ids: string[]; dropped: number } {
  const all = [...new Set(items.flatMap((item) => item.attachmentIds))];
  const room = Math.max(0, FORWARD_MAX_COMPOSER_FILES - existing);
  return { ids: all.slice(0, room), dropped: Math.max(0, all.length - room) };
}

export async function copyAttachments(api: ImpoClient, ids: readonly string[], from: string | undefined, signal?: AbortSignal): Promise<CopiedAttachment[]> {
  const body = from ? { from, attachmentIds: ids } : { attachmentIds: ids };
  const { copies } = await api.mutate<{ copies: CopiedAttachment[] }>("/attachments/copies", body, "POST", signal);
  return copies;
}
