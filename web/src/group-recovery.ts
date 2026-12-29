import { uploadSavedChatFiles } from "./attachments";
import { chatDeliveryClient, chatOutgoingCommands } from "./api/chat-delivery";
import { ownerScope, type ImpoClient } from "./api/client";
import { discardGroupOutgoingUploads } from "./api/download-cache";
import { canRetryDelivery } from "./api/outgoing-delivery";
import { outgoingStorage } from "./api/outbox";
import type { GroupMessageReceipt, Receipt } from "./api/types";
import { readChatDraft } from "./chat-draft";
import { familyContexts, sameOwner, type OwnerContext } from "./family";
import { isGroupId } from "./spaces";
import { voiceMessagePath } from "./voice-message";
import { commandBody } from "./voice-transport";

type KeptStorage = Pick<Storage, "length" | "key" | "getItem" | "setItem" | "removeItem">;
const kinds = ["outbox", "delivery", "draft"] as const;
const groupPrefix = (kind: typeof kinds[number], scope: string) => `impo:${kind}:${encodeURIComponent(scope)}:`;
const storageKeys = (storage: KeptStorage) =>
  Array.from({ length: storage.length }, (_, index) => storage.key(index)).filter((key): key is string => key !== null);

function groupRecords(storage: KeptStorage, scope: string) {
  const keys = storageKeys(storage);
  return kinds.flatMap((kind) => {
    const prefix = groupPrefix(kind, scope);
    return keys.flatMap((key) => {
      if (!key.startsWith(prefix)) return [];
      const raw = storage.getItem(key);
      if (!raw) return [];
      try {
        const suffix = key.slice(prefix.length);
        return [{ kind, key, raw, conversation: kind === "draft" ? suffix : decodeURIComponent(suffix) }];
      } catch { return []; }
    });
  });
}

export function unlistedChatGroups(storage: KeptStorage, account: string, listed: readonly string[]) {
  const allowed = new Set(listed.map((owner) => owner.toLowerCase()));
  const prefixes = kinds.map((kind) => `impo:${kind}:${encodeURIComponent(account)}~`);
  const candidates = new Set<string>();
  for (const key of storageKeys(storage)) {
    const prefix = prefixes.find((value) => key.startsWith(value));
    if (!prefix) continue;
    const owner = key.slice(prefix.length).split(":", 1)[0];
    if (isGroupId(owner) && !allowed.has(owner)) candidates.add(owner);
  }
  return [...candidates].filter((owner) => {
    const work = groupChatWork(storage, account, owner);
    return work.queued.length || work.drafts;
  });
}

function deliveryRows(raw: string): unknown[] {
  try {
    const rows: unknown = JSON.parse(raw);
    if (Array.isArray(rows)) return rows;
  } catch {}
  return [];
}

function hasReceipt(row: unknown) {
  return !!(row as { command?: { receipt?: unknown } } | null)?.command?.receipt;
}

export function groupChatWork(storage: KeptStorage, account: string, owner: string) {
  const queued = new Set<string>();
  let drafts = 0;
  if (isGroupId(owner)) for (const row of groupRecords(storage, ownerScope(account, owner))) {
    if (row.kind === "draft") {
      const draft = readChatDraft(row.raw);
      if (draft.text.trim() || draft.file || draft.gadget) drafts++;
      continue;
    }
    if (row.kind === "outbox" || deliveryRows(row.raw).some((delivery) => !hasReceipt(delivery)))
      queued.add(row.conversation);
  }
  return { queued: [...queued], drafts };
}

export function discardGroupChatDrafts(storage: KeptStorage, account: string, owner: string) {
  if (!isGroupId(owner)) return;
  for (const row of groupRecords(storage, ownerScope(account, owner))) {
    if (row.kind === "delivery") {
      const admitted = deliveryRows(row.raw).filter(hasReceipt);
      if (admitted.length) {
        storage.setItem(row.key, JSON.stringify(admitted));
        continue;
      }
    }
    storage.removeItem(row.key);
  }
}

export async function discardGroupChatWork(account: string, owner: string) {
  if (!isGroupId(owner)) return;
  await discardGroupOutgoingUploads(ownerScope(account, owner));
  discardGroupChatDrafts(localStorage, account, owner);
}

export function restoredGroup(contexts: OwnerContext[], owner: string) {
  return isGroupId(owner) ? familyContexts(contexts).find((group) => sameOwner(group.ownerId, owner)) : undefined;
}

export async function retryGroupChat(account: ImpoClient, group: OwnerContext, storage: KeptStorage = localStorage) {
  const owner = group.ownerId.toLowerCase();
  if (group.kind !== "family" || !isGroupId(owner)) return;
  const api = chatDeliveryClient(account, owner);
  const deliveryStorage = storage === globalThis.localStorage ? outgoingStorage() : storage;
  for (const key of groupChatWork(storage, account.account, owner).queued) {
    api.controller.signal.throwIfAborted();
    const commands = chatOutgoingCommands(account, owner, key, deliveryStorage);
    const unreadable = commands.getRecovery();
    if (unreadable) throw new Error(unreadable);
    commands.restoreOwnerAccess();
    for (const row of commands.get()) {
      if (!(row.delivery.phase === "preparing" || canRetryDelivery(row.delivery))) continue;
      const { path } = row.command;
      const task = /^\/tasks\/([^/?#]+)\/messages$/.exec(path);
      if (!["/family/main-chat/messages", voiceMessagePath, "/family/main-chat/agent", "/conversation/messages", "/tasks"].includes(path) &&
          task?.[1] !== key) continue;
      const receipt = await commands.dispatch(row.delivery.clientId, async (command) => {
        if (command.pendingUploads?.length) await uploadSavedChatFiles(api, command.pendingUploads);
        return api.mutate<Receipt | GroupMessageReceipt>(command.path, await commandBody(commands, command, api.controller.signal));
      });
      if ("taskId" in receipt && receipt.taskId && receipt.taskId !== key) {
        const accepted = commands.get().find((value) => value.command.body.clientMessageId === row.command.body.clientMessageId);
        if (accepted) chatOutgoingCommands(account, owner, receipt.taskId, deliveryStorage).adopt(accepted);
      }
    }
  }
}
