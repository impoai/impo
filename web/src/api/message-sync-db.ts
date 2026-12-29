import { terminal } from "./types";
import type { ImpoClient } from "./client";
import {
  mergeGap,
  mergeSyncBody,
  sameGap,
  sameGrant,
  syncPageSize,
  validMessage,
  uncoveredGaps,
  type StoredSpace,
  type SyncDeletion,
  type SyncGap,
  syncFileIds,
  type SyncHistory,
  type SyncMessage,
  type SyncPage,
  type SyncSpace,
} from "./message-sync-types";

interface Checkpoint {
  version: number;
  cursor: string | null;
  upper: number | null;
  complete: boolean;
  revision: number;
}

const initial: Checkpoint = { version: 0, cursor: null, upper: null, complete: false, revision: 0 };
const stores = ["checkpoint", "spaces", "messages", "deleted", "retry", "files", "purges"] as const;
type Store = typeof stores[number];

type StoredMessage = SyncMessage & { legacy?: boolean };

interface Retry {
  ownerId: string;
  id: string;
  sequence: number;
  attempts: number;
  due: number;
  membershipId: string | null;
  conversationId: string;
}

export interface SyncWindow {
  space: StoredSpace;
  messages: SyncMessage[];
  deleted: SyncDeletion[];
  hasOlder: boolean;
}

function request<T>(read: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    read.onsuccess = () => resolve(read.result);
    read.onerror = () => reject(read.error);
  });
}

export async function messageSyncDatabaseName(api: Pick<ImpoClient, "account" | "base">) {
  const server = new URL(api.base, globalThis.location?.origin ?? "http://localhost").href;
  const hash = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify([server, api.account])));
  return "impo-main-chat-" + Array.from(new Uint8Array(hash), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

export async function clearMessageSyncDatabase(api: Pick<ImpoClient, "account" | "base">) {
  if (typeof indexedDB === "undefined") return;
  const name = await messageSyncDatabaseName(api);
  const channel = typeof BroadcastChannel === "undefined" ? undefined : new BroadcastChannel(name);
  try {
    channel?.postMessage("clear");
    await request(indexedDB.deleteDatabase(name));
  } finally {
    channel?.close();
  }
}

class Tables {
  constructor(private transaction: IDBTransaction) {}
  store(name: Store) { return this.transaction.objectStore(name); }
  async get<T>(name: Store, key: IDBValidKey): Promise<T | undefined> {
    return request(this.store(name).get(key));
  }
  async all<T>(name: Store, range?: IDBKeyRange): Promise<T[]> {
    return request(this.store(name).getAll(range));
  }
  put(name: Store, value: unknown, key: IDBValidKey) { this.store(name).put(value, key); }
  delete(name: Store, key: IDBValidKey | IDBKeyRange) { this.store(name).delete(key); }
}

const ownerRange = (ownerId: string) => IDBKeyRange.bound([ownerId], [ownerId, []]);
const messageRange = (ownerId: string, lower = 0, upper = Number.MAX_SAFE_INTEGER + 1) =>
  IDBKeyRange.bound([ownerId, lower], [ownerId, upper], true, true);
const fileRange = (ownerId: string, fileId: string) =>
  IDBKeyRange.bound([ownerId, fileId], [ownerId, fileId, []]);
const freshSpace = (space: SyncSpace, migrate: boolean): StoredSpace =>
  ({ ...space, active: [], gaps: [], ready: space.conversationId === null, imported: !migrate });

interface FilePurge {
  ownerId: string;
  kind: SyncSpace["kind"];
  fileId: string;
  token: string;
}

export class MessageSyncDatabase {
  private constructor(private database: IDBDatabase) {}
  static async open(name: string) {
    if (typeof indexedDB === "undefined") throw new Error("IndexedDB unavailable");
    const opening = indexedDB.open(name, 1);
    opening.onupgradeneeded = () => {
      for (const name of stores) opening.result.createObjectStore(name);
      opening.transaction!.objectStore("messages").createIndex("id", "id");
      opening.transaction!.objectStore("retry").createIndex("due", ["ownerId", "due"]);
    };
    const database = await new Promise<IDBDatabase>((resolve, reject) => {
      let abandoned = false;
      const timeout = setTimeout(() => abandon(), 2000);
      const abandon = () => {
        abandoned = true;
        clearTimeout(timeout);
        reject(new Error("Message sync database blocked"));
      };
      opening.onblocked = abandon;
      opening.onerror = () => {
        clearTimeout(timeout);
        reject(opening.error);
      };
      opening.onsuccess = () => {
        clearTimeout(timeout);
        if (abandoned) opening.result.close();
        else resolve(opening.result);
      };
    });
    database.onversionchange = () => database.close();
    return new MessageSyncDatabase(database);
  }
  close() { this.database.close(); }

  private async access<T>(mode: IDBTransactionMode, body: (tables: Tables) => Promise<T>, signal?: AbortSignal): Promise<T> {
    signal?.throwIfAborted();
    const tx = this.database.transaction([...stores], mode);
    const cancel = () => {
      try { tx.abort(); } catch {}
    };
    signal?.addEventListener("abort", cancel, { once: true });
    const complete = new Promise<void>((resolve, reject) => {
      tx.oncomplete = () => resolve();
      tx.onabort = () => reject(tx.error ?? signal?.reason ?? new Error("Message sync transaction cancelled"));
    });
    try {
      const [value] = await Promise.all([Promise.resolve().then(() => body(new Tables(tx))), complete]);
      return value;
    } catch (error) {
      cancel();
      throw error;
    } finally {
      signal?.removeEventListener("abort", cancel);
    }
  }

  private async checkpointFrom(tables: Tables) {
    return (await tables.get<Checkpoint>("checkpoint", "current")) ?? initial;
  }

  checkpoint() { return this.access("readonly", (tables) => this.checkpointFrom(tables)); }

  inventory() {
    return this.access("readonly", async (tables) => ({
      spaces: await tables.all<StoredSpace>("spaces"), state: await this.checkpointFrom(tables),
    }));
  }

  reset(signal: AbortSignal) {
    return this.access("readwrite", async (tables) => {
      const checkpoint = await this.checkpointFrom(tables);
      for (const name of stores) {
        if (name !== "purges") tables.store(name).clear();
      }
      tables.put("checkpoint", { ...initial, revision: checkpoint.revision + 1 }, "current");
    }, signal);
  }

  bytes() {
    return this.access("readonly", async (tables) => {
      let total = 0;
      const utf8 = new TextEncoder();
      for (const name of stores) {
        const read = tables.store(name).openCursor();
        let row = await request(read);
        while (row) {
          total += utf8.encode(JSON.stringify(row.value)).byteLength;
          row.continue();
          row = await request(read);
        }
      }
      return total;
    });
  }

  recover(expected: Checkpoint, signal: AbortSignal) {
    return this.access("readwrite", async (tables) => {
      const state = await this.checkpointFrom(tables);
      if (state.revision !== expected.revision) return;
      tables.put("checkpoint", {
        ...state, cursor: null, upper: null, version: state.cursor ? state.version : 0,
        revision: state.revision + 1,
      }, "current");
    }, signal);
  }

  apply(expected: Checkpoint, page: SyncPage, signal: AbortSignal) {
    return this.access("readwrite", async (tables) => {
      if ((await this.checkpointFrom(tables)).revision !== expected.revision) return false;
      const prior = new Map((await tables.all<StoredSpace>("spaces")).map((space) => [space.ownerId, space]));
      const current = new Map(page.spaces.map((space) => [space.ownerId, space]));
      for (const space of prior.values()) {
        const update = current.get(space.ownerId);
        if (update && sameGrant(space, update)) continue;
        await this.removeSpace(tables, space.ownerId, space.kind);
      }
      const spaces = new Map(page.spaces.map((space) => [
        space.ownerId, {
          ...(sameGrant(prior.get(space.ownerId), space) ? prior.get(space.ownerId)! :
            freshSpace(space, !expected.complete && !prior.has(space.ownerId))), ...space,
        },
      ]));
      for (const change of page.changes) {
        const space = spaces.get(change.ownerId);
        if (!space || space.conversationId !== change.conversationId) continue;
        for (const deleted of change.deleted) await this.tombstone(tables, space, deleted);
        for (const message of change.messages) await this.upsert(tables, space, message);
        if (change.gap)
          for (const gap of uncoveredGaps(change.gap, space.filled ?? []))
            space.gaps = mergeGap(space.gaps, gap);
        space.active = change.activeSubmissions;
        space.ready = true;
      }
      for (const space of spaces.values()) tables.put("spaces", space, space.ownerId);
      tables.put("checkpoint", {
        version: page.nextCursor === null ? page.version : expected.version,
        cursor: page.nextCursor,
        upper: page.nextCursor === null ? null : page.version,
        complete: expected.complete || page.nextCursor === null,
        revision: expected.revision + 1,
      }, "current");
      return true;
    }, signal);
  }

  private async removeSpace(tables: Tables, ownerId: string, kind: SyncSpace["kind"]) {
    for (const fileId of new Set(await tables.all<string>("files", ownerRange(ownerId))))
      this.queuePurge(tables, ownerId, kind, fileId);
    tables.delete("spaces", ownerId);
    for (const name of ["messages", "deleted", "retry", "files"] as const)
      tables.delete(name, ownerRange(ownerId));
  }

  private queuePurge(tables: Tables, ownerId: string, kind: SyncSpace["kind"], fileId: string) {
    tables.put("purges", { ownerId, kind, fileId, token: crypto.randomUUID() } satisfies FilePurge, [ownerId, fileId]);
  }

  private trackFiles(tables: Tables, space: SyncSpace, sequence: number, old?: SyncMessage, next?: SyncMessage) {
    const previous = syncFileIds(old);
    const current = syncFileIds(next);
    for (const fileId of previous) {
      if (current.has(fileId)) continue;
      tables.delete("files", [space.ownerId, fileId, sequence]);
      this.queuePurge(tables, space.ownerId, space.kind, fileId);
    }
    for (const fileId of current)
      if (!previous.has(fileId)) tables.put("files", fileId, [space.ownerId, fileId, sequence]);
  }

  purges() {
    return this.access("readonly", async (tables) => {
      const pending = await tables.all<FilePurge>("purges");
      return Promise.all(pending.map(async (purge) => ({
        ...purge, retained: await request(tables.store("files").count(fileRange(purge.ownerId, purge.fileId))) > 0,
      })));
    });
  }

  finishPurge(purge: FilePurge, signal: AbortSignal) {
    return this.access("readwrite", async (tables) => {
      const key = [purge.ownerId, purge.fileId];
      if ((await tables.get<FilePurge>("purges", key))?.token === purge.token) tables.delete("purges", key);
    }, signal);
  }

  canReadFile(space: SyncSpace, messageId: string, fileId: string) {
    return this.access("readonly", async (tables) => {
      if (!sameGrant(await tables.get<StoredSpace>("spaces", space.ownerId), space)) return false;
      if (!await tables.get("deleted", [space.ownerId, messageId])) {
        const key = await request(tables.store("messages").index("id").getKey(messageId));
        const message = key && await tables.get<SyncMessage>("messages", key);
        if (!message || !terminal(message.status) || syncFileIds(message).has(fileId)) return true;
      }
      return await request(tables.store("files").count(fileRange(space.ownerId, fileId))) > 0;
    });
  }

  private async tombstone(tables: Tables, space: SyncSpace, deleted: SyncDeletion) {
    const { ownerId } = space;
    tables.put("deleted", { id: deleted.id, sequence: deleted.sequence }, [ownerId, deleted.id]);
    const key = [ownerId, deleted.sequence];
    const row = await tables.get<SyncMessage>("messages", key);
    if (row?.id === deleted.id) {
      this.trackFiles(tables, space, deleted.sequence, row);
      tables.delete("messages", key);
      tables.delete("retry", key);
    }
  }

  deleteMessage(space: SyncSpace, deleted: SyncDeletion, signal: AbortSignal) {
    return this.access("readwrite", async (tables) => {
      if (sameGrant(await tables.get<StoredSpace>("spaces", space.ownerId), space)) {
        await this.tombstone(tables, space, deleted);
      }
    }, signal);
  }

  private async upsert(tables: Tables, space: SyncSpace, message: SyncMessage, onlyMissing = false, legacy = false) {
    if (await tables.get("deleted", [space.ownerId, message.id])) return;
    const key = [space.ownerId, message.sequence];
    const old = await tables.get<StoredMessage>("messages", key);
    if (onlyMissing && old && (!old.legacy || legacy)) return;
    const same = old?.id === message.id ? old : undefined;
    const merged = mergeSyncBody(message, same);
    this.trackFiles(tables, space, message.sequence, old, merged);
    tables.put("messages", legacy ? { ...merged, legacy } : merged, key);
    if (message.retryable && message.body === "unavailable" && space.conversationId) {
      const retry = same && await tables.get<Retry>("retry", key);
      if (!retry) tables.put("retry", {
        ownerId: space.ownerId, conversationId: space.conversationId, membershipId: space.membershipId,
        id: message.id, sequence: message.sequence, attempts: 0, due: Date.now(),
      } satisfies Retry, key);
    } else {
      tables.delete("retry", key);
    }
  }

  omittedHistory(ownerId: string, after: number, before: number) {
    return this.access("readonly", async (tables) => {
      if (after + 1 >= before) return;
      const keys = await request(tables.store("messages").getAllKeys(messageRange(ownerId, after, before), syncPageSize + 1));
      if (keys.length <= syncPageSize) return;
      const [, sequence] = keys[syncPageSize - 1] as [string, number];
      return { afterSequence: sequence, beforeSequence: before };
    });
  }

  async readWindow(ownerId: string, from?: number, omitted?: SyncGap): Promise<SyncWindow | undefined> {
    return this.access("readonly", async (tables) => {
      const space = await tables.get<StoredSpace>("spaces", ownerId);
      if (!space) return;
      const source = tables.store("messages");
      const visible: SyncMessage[] = [];
      const range = messageRange(ownerId, from === undefined ? 0 : from - 1);
      const reading = source.openCursor(range, "prev");
      let row = await request(reading);
      while (row && (from !== undefined || visible.length < syncPageSize)) {
        const message = row.value as SyncMessage;
        if (omitted && message.sequence < omitted.beforeSequence && message.sequence > omitted.afterSequence) {
          row.continue([ownerId, omitted.afterSequence]);
        } else {
          visible.push(message);
          row.continue();
        }
        row = await request(reading);
      }
      const lower = visible.at(-1)?.sequence ?? from ?? Number.MAX_SAFE_INTEGER;
      const hasOlder = row !== null || await request(source.count(messageRange(ownerId, 0, lower))) > 0;
      const deleted = await tables.all<SyncDeletion>("deleted", ownerRange(ownerId));
      const shown = omitted ? { ...space, gaps: [
        ...space.gaps.filter((gap) => gap.afterSequence < omitted.afterSequence || gap.beforeSequence > omitted.beforeSequence),
        omitted,
      ].sort((a, b) => a.beforeSequence - b.beforeSequence) } : space;
      return { space: shown, messages: visible.reverse(), hasOlder, deleted };
    });
  }

  older(ownerId: string, before: number) {
    return this.access("readonly", async (tables) => {
      const reading = tables.store("messages").openCursor(messageRange(ownerId, 0, before), "prev");
      const older: SyncMessage[] = [];
      let row = await request(reading);
      while (row && older.length < syncPageSize) {
        older.push(row.value as SyncMessage);
        row.continue();
        row = await request(reading);
      }
      return older.reverse();
    });
  }

  collect<T>(space: StoredSpace, project: (message: SyncMessage) => T[], signal: AbortSignal) {
    return this.access("readonly", async (tables) => {
      const current = await tables.get<StoredSpace>("spaces", space.ownerId);
      if (current?.kind !== "family" || space.kind !== "family" || !sameGrant(current, space)) return;
      const rows: T[] = [];
      const source = tables.store("messages");
      let after = 0;
      while (true) {
        signal.throwIfAborted();
        const batch: StoredMessage[] = await request(source.getAll(messageRange(space.ownerId, after), 100));
        for (const message of batch) if (!message.legacy) rows.push(...project(message));
        if (batch.length < 100) break;
        after = batch[batch.length - 1].sequence;
      }
      const gap = [...current.gaps].sort((a, b) => b.beforeSequence - a.beforeSequence)[0];
      return { rows, gap };
    }, signal);
  }

  preview<T>(ownerId: string, project: (row: SyncMessage) => T | undefined, acceptedId?: string) {
    return this.access("readonly", async (tables) => {
      const accepted = acceptedId && !await tables.get("deleted", [ownerId, acceptedId]) ? acceptedId : undefined;
      const reading = tables.store("messages").openCursor(messageRange(ownerId), "prev");
      let cursor = await request(reading);
      while (cursor) {
        const projected = project(cursor.value as SyncMessage);
        if (projected !== undefined) return { last: projected, accepted };
        cursor.continue();
        cursor = await request(reading);
      }
      return { last: undefined, accepted };
    });
  }

  importLegacy(space: StoredSpace, messages: SyncMessage[], legacyCleanup: boolean, signal: AbortSignal) {
    return this.access("readwrite", async (tables) => {
      const current = await tables.get<StoredSpace>("spaces", space.ownerId);
      if (!current || !sameGrant(current, space) || current.imported) return false;
      for (const row of messages) {
        if (!validMessage(row)) continue;
        if (await tables.get("deleted", [current.ownerId, row.id])) {
          for (const fileId of syncFileIds(row)) this.queuePurge(tables, current.ownerId, current.kind, fileId);
          continue;
        }
        const key = [current.ownerId, row.sequence];
        const existing = await tables.get<SyncMessage>("messages", key);
        if (existing?.id === row.id && existing.body === "unavailable") {
          const merged = mergeSyncBody(existing, row);
          this.trackFiles(tables, current, row.sequence, existing, merged);
          tables.put("messages", merged, key);
        } else if (!existing && (!current.ready || current.gaps.some((gap) =>
          row.sequence > gap.afterSequence && row.sequence < gap.beforeSequence))) {
          await this.upsert(tables, current, row, true, true);
        }
      }
      tables.put("spaces", { ...current, imported: true, legacyCleanup }, current.ownerId);
      return true;
    }, signal);
  }

  finishLegacyCleanup(space: StoredSpace, signal: AbortSignal) {
    return this.access("readwrite", async (tables) => {
      const stored = await tables.get<StoredSpace>("spaces", space.ownerId);
      if (stored && sameGrant(stored, space))
        tables.put("spaces", { ...stored, legacyCleanup: false }, stored.ownerId);
    }, signal);
  }

  fill(space: SyncSpace, gap: SyncGap, page: SyncHistory, signal: AbortSignal, after?: number) {
    return this.access("readwrite", async (tables) => {
      const stored = await tables.get<StoredSpace>("spaces", space.ownerId);
      if (!stored || !sameGrant(stored, space) || page.conversationId !== space.conversationId ||
        !stored.gaps.some((current) => sameGap(current, gap))) return false;
      const covered = {
        afterSequence: after ?? (page.hasMore ? Math.max(gap.afterSequence, page.nextBeforeSequence - 1) : gap.afterSequence),
        beforeSequence: after !== undefined && page.hasMore
          ? Math.min(gap.beforeSequence, page.nextAfterSequence + 1) : gap.beforeSequence,
      };
      if (covered.afterSequence < gap.afterSequence || covered.afterSequence + 1 >= covered.beforeSequence) return false;
      for (const message of page.messages)
        if (validMessage(message) && message.sequence > covered.afterSequence && message.sequence < covered.beforeSequence)
          await this.upsert(tables, space, message, true);
      const gaps = stored.gaps.filter((current) => !sameGap(current, gap));
      const next = uncoveredGaps(gap, [covered]).reduce(mergeGap, gaps);
      tables.put("spaces", { ...stored, gaps: next, filled: mergeGap(stored.filled ?? [], covered) }, stored.ownerId);
      return true;
    }, signal);
  }

  nextRetry(ownerId: string) {
    return this.access("readonly", async (tables) =>
      (await request(tables.store("retry").index("due").getAll(ownerRange(ownerId), 1)))[0] as Retry | undefined);
  }

  retryBody(retry: Retry, page: SyncHistory | undefined, signal: AbortSignal) {
    return this.access("readwrite", async (tables) => {
      const { ownerId, membershipId, conversationId, sequence, id } = retry;
      const key = [ownerId, sequence];
      const current = await tables.get<Retry>("retry", key);
      const space = await tables.get<StoredSpace>("spaces", ownerId);
      if (!current || current.id !== id || current.due !== retry.due || current.membershipId !== membershipId ||
        !space || space.membershipId !== membershipId || space.conversationId !== conversationId)
        return false;
      const message = page?.conversationId === conversationId &&
        page.messages.find((message) => message.id === id && message.sequence === sequence && validMessage(message));
      if (message && !(message.body === "unavailable" && message.retryable)) {
        const row = await tables.get<SyncMessage>("messages", key);
        if (row?.id !== id) return false;
        const body = message.body === "unavailable" ? row : message;
        await this.upsert(tables, space, {
          ...row, text: body.text, parts: body.parts, sticker: body.sticker, spoken: body.spoken,
          body: message.body, retryable: message.retryable,
        });
        return true;
      }
      const attempts = retry.attempts + 1;
      tables.put("retry", { ...retry, attempts, due: Date.now() + Math.min(300_000, 2 ** attempts * 1000) }, key);
      return false;
    }, signal);
  }

  usage(space: SyncSpace, page: SyncHistory, signal: AbortSignal) {
    return this.access("readwrite", async (tables) => {
      if (space.conversationId !== page.conversationId ||
        !sameGrant(await tables.get<StoredSpace>("spaces", space.ownerId), space)) return false;
      let changed = false;
      for (const row of page.messages) {
        const key = [space.ownerId, row.sequence];
        const stored = await tables.get<SyncMessage>("messages", key);
        if (stored?.id !== row.id || !terminal(stored.status)) continue;
        const usage = stored.usage ?? row.usage;
        const trace = stored.trace ?? row.trace;
        if (usage === stored.usage && trace === stored.trace) continue;
        tables.put("messages", { ...stored, usage, trace }, key);
        changed = true;
      }
      return changed;
    }, signal);
  }

  authors(space: SyncSpace, page: Pick<SyncHistory, "conversationId"> & {
    messages: Pick<SyncMessage, "id" | "sequence" | "author">[];
  }, signal: AbortSignal) {
    return this.access("readwrite", async (tables) => {
      if (space.conversationId !== page.conversationId ||
        !sameGrant(await tables.get<StoredSpace>("spaces", space.ownerId), space)) return false;
      let changed = false;
      for (const row of page.messages) {
        const key = [space.ownerId, row.sequence];
        const message = await tables.get<SyncMessage>("messages", key);
        if (message?.id !== row.id || JSON.stringify(message.author) === JSON.stringify(row.author)) continue;
        tables.put("messages", { ...message, author: row.author }, key);
        changed = true;
      }
      return changed;
    }, signal);
  }
}
