import type { Part, Receipt, GroupMessageReceipt } from "./types";
import { clearConversationCaches } from "./conversation-cache";
export interface PendingCommand {
  path: string;
  body: Record<string, unknown>;
  createdAt: string;
  parts?: Part[];
  receipt?: Receipt | GroupMessageReceipt;
  /** A card action does not consume the unrelated composer draft or attachments. */
  preserveComposer?: boolean;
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
    (row.parts === undefined || Array.isArray(row.parts) && row.parts.every((part) => {
      if (!part || part.type !== "data-instant-file" || !part.data || typeof part.data !== "object") return false;
      const file = part.data as Record<string, unknown>;
      return file.schemaVersion === 1 && typeof file.fileId === "string" && typeof file.name === "string" &&
        typeof file.mediaType === "string" && Number.isSafeInteger(file.sizeBytes) && Number(file.sizeBytes) >= 0;
    }));
}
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
  read(): PendingCommand | null {
    const raw = this.storage.getItem(this.key);
    if (!raw) return null;
    const value = JSON.parse(raw);
    if (!isPendingCommand(value))
      throw new Error("The saved message could not be recovered.");
    return value;
  }
  save(command: PendingCommand) {
    if (this.read())
      throw new Error(
        "Retry or dismiss the previous message before sending another.",
      );
    this.storage.setItem(this.key, JSON.stringify(command));
  }
  clear() {
    this.storage.removeItem(this.key);
  }
  /** An older receipt must not remove a newer command saved under the same conversation key. */
  acknowledge(command: PendingCommand) {
    const pending = this.read();
    if (
      pending?.path === command.path &&
      pending.body.clientMessageId === command.body.clientMessageId
    ) {
      this.clear();
      return true;
    }
    return false;
  }
}
export function clearAccountStorage(account: string, storage: Storage) {
  // Stored conversations belong to the account that is leaving this device.
  void clearConversationCaches();
  // Personal keys end the account with `:`, a Family's with `~<ownerId>` (ImpoClient.scope).
  const prefixes = ["outbox", "draft", "delivery"].flatMap((kind) => [
    `impo:${kind}:${encodeURIComponent(account)}:`,
    `impo:${kind}:${encodeURIComponent(account)}~`,
  ]);
  for (const key of Object.keys(storage))
    if (prefixes.some((prefix) => key.startsWith(prefix)))
      storage.removeItem(key);
  // The kept spaces and their looks (spaces.ts): another account on this device never sees them.
  storage.removeItem(`impo:spaces:${encodeURIComponent(account)}`);
}
