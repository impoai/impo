import { record, type ActiveSubmission, type Conversation, type Message } from "./types";
import type { FamilyRole } from "../family";
import { voicePartType } from "../voice-message";

export const messageSyncHeaders = { "Impo-Message-Sync": "1", "Impo-System-Messages": "1" };
export const syncPageSize = 50;

export interface SyncMessage extends Message {
  body?: "unavailable";
  retryable?: boolean;
  spoken?: boolean;
}

export interface SyncSpace {
  ownerId: string;
  kind: "personal" | "family";
  name: string | null;
  role: FamilyRole | null;
  membershipId: string | null;
  conversationId: string | null;
  lastReadSequence: number;
  unreadCount: number;
  newestUnreadSequence?: number;
}

export interface SyncGap {
  afterSequence: number;
  beforeSequence: number;
}

export interface SyncDeletion {
  id: string;
  sequence: number;
}

export interface SyncChange {
  ownerId: string;
  conversationId: string;
  messages: SyncMessage[];
  activeSubmissions: ActiveSubmission[];
  deleted: SyncDeletion[];
  gap?: SyncGap;
}

export interface SyncPage {
  version: number;
  nextCursor: string | null;
  spaces: SyncSpace[];
  changes: SyncChange[];
}

export type SyncHistory = Omit<Conversation, "messages"> & { messages: SyncMessage[] };

export interface StoredSpace extends SyncSpace {
  active: ActiveSubmission[];
  gaps: SyncGap[];
  filled?: SyncGap[];
  ready: boolean;
  imported: boolean;
  legacyCleanup?: boolean;
}

export const sameGrant = (a: SyncSpace | undefined, b: SyncSpace) =>
  a?.ownerId === b.ownerId &&
  a.membershipId === b.membershipId &&
  a.conversationId === b.conversationId;

export const sameGap = (a: SyncGap, b: SyncGap) =>
  a.afterSequence === b.afterSequence && a.beforeSequence === b.beforeSequence;

export function mergeGap(gaps: SyncGap[], incoming: SyncGap): SyncGap[] {
  if (incoming.afterSequence + 1 >= incoming.beforeSequence) return gaps;
  const merged: SyncGap[] = [];
  for (const gap of gaps) {
    if (gap.beforeSequence <= incoming.afterSequence || incoming.beforeSequence <= gap.afterSequence) {
      merged.push(gap);
    } else {
      incoming = {
        afterSequence: Math.min(gap.afterSequence, incoming.afterSequence),
        beforeSequence: Math.max(gap.beforeSequence, incoming.beforeSequence),
      };
    }
  }
  return [...merged, incoming].sort((a, b) => a.beforeSequence - b.beforeSequence);
}

export function uncoveredGaps(gap: SyncGap, filled: readonly SyncGap[]): SyncGap[] {
  let missing = [gap];
  for (const known of filled) {
    missing = missing.flatMap((range) => {
      if (known.beforeSequence <= range.afterSequence || range.beforeSequence <= known.afterSequence) return [range];
      return [
        { afterSequence: range.afterSequence, beforeSequence: known.afterSequence + 1 },
        { afterSequence: known.beforeSequence - 1, beforeSequence: range.beforeSequence },
      ].filter((piece) => piece.beforeSequence > piece.afterSequence + 1);
    });
  }
  return missing;
}

export function mergeSyncBody(message: SyncMessage, cached?: SyncMessage): SyncMessage {
  if (message.body !== "unavailable" || !cached) return message;
  return {
    ...message,
    text: cached.text,
    parts: cached.parts,
    sticker: cached.sticker,
    spoken: message.spoken ?? cached.spoken,
  };
}

export function isSyncPosition(value: unknown): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= 0;
}

export function isSyncPage(page: SyncPage, since: number, upper: number | null): boolean {
  return isSyncPosition(page?.version) && page.version >= since &&
    (upper === null || page.version === upper) &&
    (page.nextCursor === null || typeof page.nextCursor === "string" && page.nextCursor.length > 0) &&
    Array.isArray(page.spaces) && Array.isArray(page.changes) &&
    page.spaces.every((space) => typeof space.ownerId === "string" &&
      (space.kind === "personal" || space.kind === "family") &&
      (space.conversationId === null || typeof space.conversationId === "string") &&
      (space.membershipId === null || typeof space.membershipId === "string") &&
      isSyncPosition(space.lastReadSequence) && isSyncPosition(space.unreadCount)) &&
    page.changes.every((change) => typeof change.ownerId === "string" &&
      typeof change.conversationId === "string" && Array.isArray(change.messages) &&
      Array.isArray(change.activeSubmissions) && Array.isArray(change.deleted) &&
      change.messages.every(validMessage) &&
      change.deleted.every(({ id, sequence }) => typeof id === "string" && isSyncPosition(sequence) && sequence > 0) &&
      (!change.gap || isSyncPosition(change.gap.afterSequence) && isSyncPosition(change.gap.beforeSequence)));
}

export function validMessage(row: SyncMessage): boolean {
  return typeof row.id === "string" && isSyncPosition(row.sequence) && row.sequence > 0 &&
    typeof row.text === "string" && (row.body !== "unavailable" || typeof row.retryable === "boolean");
}

export function syncFileIds(message?: SyncMessage): Set<string> {
  const ids = new Set<string>();
  for (const part of message?.parts ?? []) {
    const data = record(part.data);
    if (part.type === voicePartType && typeof data?.fileId === "string") ids.add(data.fileId);
    if (part.type !== "data-instant-file") continue;
    const preview = record(data?.preview);
    if (typeof data?.fileId === "string") ids.add(data.fileId);
    if (typeof preview?.fileId === "string") ids.add(preview.fileId);
  }
  return ids;
}
