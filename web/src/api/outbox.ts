import { boostReturn } from "../boost-return";
import { clearMessageSyncDatabase } from "./message-sync-db";
import { t } from "../i18n/runtime";
import type { Part, Receipt, GroupMessageReceipt } from "./types";
import { clearConversationCaches } from "./conversation-cache";
import { clearDownloads } from "./download-cache";
import { clearDriveWriting } from "./drive-writing-store";
import { driveFilePartType, readDriveFileReference } from "../drive-chat";
import { parseVideo, videoRules, type AttachmentVideo } from "../video-rules";
import { readVoiceClip, voicePartType } from "../voice-message";
import { forgetDictations, voiceRecordings } from "../voice-recordings";
import { forgetHeardVoices } from "../voice-heard";

export type PendingUpload = { id: string; previewId: string; name: string; mediaType: string; size: number; video?: AttachmentVideo };
export interface PendingCommand {
  path: string;
  body: Record<string, unknown>;
  createdAt: string;
  parts?: Part[];
  receipt?: Receipt | GroupMessageReceipt;
  /** A card action does not consume the unrelated composer draft or attachments. */
  preserveComposer?: boolean;
  stickerEmoji?: string;
  awaitingAuthorization?: boolean;
  pendingUploads?: PendingUpload[];
  voice?: { id: string };
  replacesFileRefusal?: string;
}
export interface StorageLike {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
  removeItem(key: string): void;
}
const browserOutgoingStorage: StorageLike = {
  getItem: (key) => window.localStorage.getItem(key),
  setItem: (key, value) => window.localStorage.setItem(key, value),
  removeItem: (key) => window.localStorage.removeItem(key),
};
export function outgoingStorage(): StorageLike { return browserOutgoingStorage; }
export function isPendingCommand(value: unknown): value is PendingCommand {
  if (!value || typeof value !== "object" || Array.isArray(value)) return false;
  const row = value as Partial<PendingCommand>;
  return typeof row.path === "string" && !!row.path && !!row.body && typeof row.body === "object" && !Array.isArray(row.body) &&
    typeof row.body.clientMessageId === "string" && !!row.body.clientMessageId.trim() && row.body.clientMessageId.length <= 256 && !row.body.clientMessageId.includes("\0") &&
    (row.body.text === undefined || typeof row.body.text === "string") &&
    (row.createdAt === undefined || typeof row.createdAt === "string") &&
    (row.stickerEmoji === undefined || typeof row.stickerEmoji === "string") &&
    (row.awaitingAuthorization === undefined || typeof row.awaitingAuthorization === "boolean") &&
    (row.pendingUploads === undefined || Array.isArray(row.pendingUploads) && row.pendingUploads.length <= 8 &&
      row.pendingUploads.every((upload) => upload && typeof upload.id === "string" && typeof upload.previewId === "string" &&
        typeof upload.name === "string" && typeof upload.mediaType === "string" &&
        Number.isSafeInteger(upload.size) && upload.size > 0 &&
        (upload.video === undefined ? upload.size <= videoRules.maxOtherBytes : !!parseVideo(upload.video) && upload.size <= videoRules.maxVideoBytes) &&
        Array.isArray(row.body?.attachmentIds) && row.body.attachmentIds.includes(upload.id))) &&
    (row.voice === undefined || !!row.voice && typeof row.voice.id === "string" && !!row.voice.id) &&
    (row.replacesFileRefusal === undefined || typeof row.replacesFileRefusal === "string") &&
    (row.parts === undefined || Array.isArray(row.parts) && row.parts.every((part) => {
      if (part?.type === driveFilePartType) return !!readDriveFileReference(part.data);
      if (part?.type === voicePartType) return !!readVoiceClip(part);
      if (!part || part.type !== "data-instant-file" || !part.data || typeof part.data !== "object") return false;
      const file = part.data as Record<string, unknown>;
      return file.schemaVersion === 1 && typeof file.fileId === "string" && typeof file.name === "string" &&
        typeof file.mediaType === "string" && Number.isSafeInteger(file.sizeBytes) && Number(file.sizeBytes) >= 0;
    }));
}
export const commandBytes = (command: PendingCommand): { id: string }[] =>
  [...(command.pendingUploads ?? []), ...(command.voice ? [command.voice] : [])];
/** Persist before POST; an uncertain receipt must reuse the exact command. */
export class Outbox {
  readonly key: string;
  constructor(
    readonly account: string,
    readonly conversation: string,
    private storage: StorageLike,
  ) {
    this.key = `impo:outbox:${encodeURIComponent(account)}:${encodeURIComponent(conversation)}`;
  }
  list(): PendingCommand[] {
    const raw = this.storage.getItem(this.key);
    if (!raw) return [];
    const value: unknown = JSON.parse(raw);
    if (isPendingCommand(value)) {
      try { this.storage.setItem(this.key, JSON.stringify([value])); } catch {}
      return [value];
    }
    if (!Array.isArray(value) || !value.every(isPendingCommand))
      throw new Error(t("outbox.savedMessageCouldNotBe"));
    return value;
  }
  read(): PendingCommand | null {
    return this.list()[0] ?? null;
  }
  private write(commands: PendingCommand[]) {
    if (commands.length) this.storage.setItem(this.key, JSON.stringify(commands));
    else this.storage.removeItem(this.key);
  }
  save(command: PendingCommand) {
    const saved = this.list();
    if (saved.some((value) => value.body.clientMessageId === command.body.clientMessageId))
      throw new Error(t("outgoingCommands.thisMessageCannotBeSent"));
    this.write([...saved, command]);
  }
  clear() {
    this.storage.removeItem(this.key);
  }
  replace(previous: PendingCommand, next: PendingCommand) {
    const saved = this.list().filter((value) => value.body.clientMessageId !== previous.body.clientMessageId);
    if (saved.some((value) => value.body.clientMessageId === next.body.clientMessageId))
      throw new Error(t("outgoingCommands.thisMessageCannotBeSent"));
    this.write([...saved, next]);
  }
  /** An older receipt must not remove a newer command saved under the same conversation key. */
  acknowledge(command: PendingCommand) {
    const saved = this.list();
    const kept = saved.filter((value) => value.path !== command.path || value.body.clientMessageId !== command.body.clientMessageId);
    if (kept.length === saved.length) return false;
    this.write(kept);
    return true;
  }
}
export function unsentMessages(account: string, storage: Pick<Storage, "length" | "key" | "getItem">): number {
  const waiting = new Set<string>(), accepted = new Set<string>();
  for (let index = 0; index < storage.length; index++) {
    const key = storage.key(index) ?? "";
    const kind = ["outbox", "delivery"].find((kind) =>
      [":", "~"].some((end) => key.startsWith(`impo:${kind}:${encodeURIComponent(account)}${end}`)));
    if (!kind) continue;
    try {
      const value: unknown = JSON.parse(storage.getItem(key) ?? "[]");
      for (const row of Array.isArray(value) ? value : [value]) {
        const id = kind === "outbox" ? row?.body?.clientMessageId : row?.delivery?.clientId;
        if (typeof id === "string") (row.delivery?.phase === "accepted" ? accepted : waiting).add(`${key.slice(`impo:${kind}:`.length)}\n${id}`);
      }
    } catch {}
  }
  return [...waiting].filter((id) => !accepted.has(id)).length;
}
export async function clearAccountStorage(account: string, storage: Storage) {
  boostReturn.forget();
  voiceRecordings.clear(account);
  forgetHeardVoices(account);
  // Stored conversations belong to the account that is leaving this device.
  const cleanup = Promise.allSettled([
    clearConversationCaches(),
    clearMessageSyncDatabase({ account, base: "/api/v1" }),
    clearDownloads(account, false),
    clearDriveWriting(account),
    forgetDictations(account),
  ]);
  storage.removeItem(`impo:chat-tombstones:${encodeURIComponent(account)}`);
  // Personal keys end the account with `:`, a Family's with `~<ownerId>` (ImpoClient.scope).
  const prefixes = ["outbox", "draft", "delivery", "group-location", "agent-avatar", "drive", "notification-preferences", "lists", "invite-code", "voice-heard"].flatMap((kind) => [
    `impo:${kind}:${encodeURIComponent(account)}:`,
    `impo:${kind}:${encodeURIComponent(account)}~`,
  ]);
  for (const key of Object.keys(storage))
    if (prefixes.some((prefix) => key.startsWith(prefix)))
      storage.removeItem(key);
  // The kept spaces and their looks (spaces.ts): another account on this device never sees them.
  storage.removeItem(`impo:spaces:${encodeURIComponent(account)}`);
  await cleanup;
}
