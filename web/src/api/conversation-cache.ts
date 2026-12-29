import { t } from "../i18n/runtime";
import { deliveredFileIds } from "../delivered-images";
import { removeDownloads } from "./download-cache";
import {
  hasMessageContent,
  terminal,
  type Message,
  type MessageAuthor,
} from "./types";

/** Below this many messages the chat scrolls fine; older ones load on demand. */
export const PAGE_SIZE = 10;

/**
 * Finished messages of one conversation kept on this device, so the chat
 * opens from local storage and only the newest stored page and new messages
 * are fetched. See `contracts/conversation-cache.md`. Only terminal messages
 * are stored. A stored message's content is never rewritten; its `author`
 * follows later reads (a rename, a deleted account).
 */
export interface ConversationCache {
  conversationId(): Promise<string | undefined>;
  setConversationId(id: string): Promise<void>;
  title(): Promise<string | undefined>;
  setTitle(title: string | undefined): Promise<void>;
  newestSequence(): Promise<number | undefined>;
  /** The newest `limit` messages, oldest first. */
  latest(limit?: number): Promise<Message[]>;
  /** Up to `limit` messages below `sequence`, oldest first. */
  before(sequence: number, limit?: number): Promise<Message[]>;
  store(messages: Message[]): Promise<void>;
  reachedStart(): Promise<boolean>;
  setReachedStart(value: boolean): Promise<void>;
  confirmedEmpty(): Promise<boolean>;
  setConfirmedEmpty(value: boolean): Promise<void>;
  /** Drops this conversation; the next read starts from the server again. */
  reset(): Promise<void>;
}

export function withAuthor(
  stored: Message,
  read: Message,
): Message | undefined {
  const clientMessageId = stored.clientMessageId ?? (stored.id === read.id && stored.role === "user" && read.role === "user" ? read.clientMessageId : undefined);
  if (sameAuthor(stored.author, read.author) && clientMessageId === stored.clientMessageId) return undefined;
  const { author: _, ...content } = stored;
  const enriched = clientMessageId ? { ...content, clientMessageId } : content;
  return read.author === undefined ? enriched : { ...enriched, author: read.author };
}
function sameAuthor(a?: MessageAuthor, b?: MessageAuthor) {
  if (!a || !b) return a === b;
  return (
    a.name === b.name &&
    a.self === b.self &&
    a.kind === b.kind &&
    (a.userId ?? null) === (b.userId ?? null) &&
    (a.imageUrl ?? null) === (b.imageUrl ?? null) &&
    a.pairingId === b.pairingId
  );
}

/** A finished message with content. An empty finished reply may hydrate later. */
export function storable(message: Message): boolean {
  if (!terminal(message.status)) return false;
  return message.role === "user" || hasMessageContent(message);
}

interface Meta {
  conversationId?: string;
  title?: string;
  reachedStart: boolean;
  confirmedEmpty?: boolean;
}

/** In-memory cache for tests and for browsers without IndexedDB. */
export class MemoryConversationCache implements ConversationCache {
  private messages = new Map<number, Message>();
  private meta: Meta = { reachedStart: false };
  private sorted() {
    return [...this.messages.keys()].sort((a, b) => a - b);
  }
  async conversationId() {
    return this.meta.conversationId;
  }
  async setConversationId(id: string) {
    this.meta.conversationId = id;
  }
  async title() {
    return this.meta.title;
  }
  async setTitle(title: string | undefined) {
    this.meta.title = title;
  }
  async newestSequence() {
    return this.sorted().at(-1);
  }
  async latest(limit = PAGE_SIZE) {
    return this.sorted()
      .slice(-limit)
      .map((s) => this.messages.get(s)!);
  }
  async before(sequence: number, limit = PAGE_SIZE) {
    return this.sorted()
      .filter((s) => s < sequence)
      .slice(-limit)
      .map((s) => this.messages.get(s)!);
  }
  async store(messages: Message[]) {
    for (const message of messages) {
      if (!storable(message)) continue;
      const stored = this.messages.get(message.sequence);
      const next = stored ? withAuthor(stored, message) : message;
      if (next) this.messages.set(message.sequence, next);
    }
  }
  async reachedStart() {
    return this.meta.reachedStart;
  }
  async setReachedStart(value: boolean) {
    this.meta.reachedStart = value;
  }
  async confirmedEmpty() {
    return this.meta.confirmedEmpty === true;
  }
  async setConfirmedEmpty(value: boolean) {
    this.meta.confirmedEmpty = value;
  }
  async reset() {
    this.messages.clear();
    this.meta = { reachedStart: false };
  }
}

// The name changes when cached messages can no longer be read as current parts;
// retired databases are deleted (-2: widgets moved from tool parts into the answer text).
const DATABASE = "impo-conversations-3";
const RETIRED = ["impo-conversations", "impo-conversations-2"];
let database: Promise<IDBDatabase> | undefined;

function request<T>(target: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    target.onsuccess = () => resolve(target.result);
    target.onerror = () => reject(target.error);
  });
}
function done(transaction: IDBTransaction): Promise<void> {
  return new Promise((resolve, reject) => {
    transaction.oncomplete = () => resolve();
    transaction.onerror = () => reject(transaction.error);
    transaction.onabort = () => reject(transaction.error);
  });
}
function openVersion(version?: number): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const opening =
      version === undefined
        ? indexedDB.open(DATABASE)
        : indexedDB.open(DATABASE, version);
    opening.onupgradeneeded = () => {
      const db = opening.result;
      if (!db.objectStoreNames.contains("messages"))
        db.createObjectStore("messages", { keyPath: ["scope", "sequence"] });
      if (!db.objectStoreNames.contains("meta"))
        db.createObjectStore("meta", { keyPath: "scope" });
    };
    opening.onsuccess = () => {
      const db = opening.result;
      // Another tab upgrading or deleting the database must not be blocked.
      db.onversionchange = () => {
        db.close();
        database = undefined;
      };
      resolve(db);
    };
    opening.onerror = () => reject(opening.error);
    opening.onblocked = () =>
      reject(new Error(t("conversationCache.conversationCacheOpenAnotherWindow")));
  });
}
const complete = (db: IDBDatabase) =>
  db.objectStoreNames.contains("messages") &&
  db.objectStoreNames.contains("meta");
function open(): Promise<IDBDatabase> {
  return (database ??= (async () => {
    for (const name of RETIRED) indexedDB.deleteDatabase(name);
    const db = await openVersion();
    if (complete(db)) return db;
    // The database exists without its stores (opened elsewhere without a
    // version, or a failed first upgrade); a version bump recreates them.
    const next = db.version + 1;
    db.close();
    const upgraded = await openVersion(next);
    if (!complete(upgraded)) {
      upgraded.close();
      throw new Error(t("conversationCache.conversationCacheCouldNotBe"));
    }
    return upgraded;
  })().catch((error) => {
    database = undefined;
    throw error;
  }));
}

interface Row {
  scope: string;
  sequence: number;
  message: Message;
}

/** One IndexedDB database for every conversation of the browser origin. */
export class IndexedDBConversationCache implements ConversationCache {
  constructor(private readonly scope: string) {}
  private range(upper = Number.MAX_SAFE_INTEGER) {
    return IDBKeyRange.bound([this.scope, 0], [this.scope, upper], false, true);
  }
  private async meta(): Promise<Meta> {
    const db = await open();
    const row = await request(
      db.transaction("meta").objectStore("meta").get(this.scope),
    );
    return (
      (row as (Meta & { scope: string }) | undefined) ?? {
        reachedStart: false,
      }
    );
  }
  private async patchMeta(patch: Partial<Meta>) {
    const db = await open();
    const transaction = db.transaction("meta", "readwrite");
    const store = transaction.objectStore("meta");
    const current = ((await request(store.get(this.scope))) as
      | (Meta & { scope: string })
      | undefined) ?? { scope: this.scope, reachedStart: false };
    store.put({ ...current, ...patch, scope: this.scope });
    await done(transaction);
  }
  /** Up to `limit` rows at the top of `range`, oldest first. */
  private async tail(range: IDBKeyRange, limit: number): Promise<Message[]> {
    const db = await open();
    const store = db.transaction("messages").objectStore("messages");
    const rows: Message[] = [];
    await new Promise<void>((resolve, reject) => {
      const cursor = store.openCursor(range, "prev");
      cursor.onerror = () => reject(cursor.error);
      cursor.onsuccess = () => {
        const result = cursor.result;
        if (!result || rows.length >= limit) return resolve();
        rows.push((result.value as Row).message);
        result.continue();
      };
    });
    return rows.reverse();
  }
  async conversationId() {
    return (await this.meta()).conversationId;
  }
  async setConversationId(id: string) {
    await this.patchMeta({ conversationId: id });
  }
  async title() {
    return (await this.meta()).title;
  }
  async setTitle(title: string | undefined) {
    await this.patchMeta({ title });
  }
  async newestSequence() {
    return (await this.tail(this.range(), 1))[0]?.sequence;
  }
  latest(limit = PAGE_SIZE) {
    return this.tail(this.range(), limit);
  }
  before(sequence: number, limit = PAGE_SIZE) {
    return this.tail(this.range(sequence), limit);
  }
  async store(messages: Message[]) {
    const rows = messages.filter(storable);
    if (!rows.length) return;
    const db = await open();
    const transaction = db.transaction("messages", "readwrite");
    const store = transaction.objectStore("messages");
    for (const message of rows) {
      const key = [this.scope, message.sequence];
      // A stored sequence keeps its content; only the author follows the server.
      const existing = (await request(store.get(key))) as
        | { message: Message }
        | undefined;
      if (existing === undefined)
        store.add({ scope: this.scope, sequence: message.sequence, message });
      else {
        const next = withAuthor(existing.message, message);
        if (next)
          store.put({ scope: this.scope, sequence: message.sequence, message: next });
      }
    }
    await done(transaction);
  }
  async reachedStart() {
    return (await this.meta()).reachedStart;
  }
  async setReachedStart(value: boolean) {
    await this.patchMeta({ reachedStart: value });
  }
  async confirmedEmpty() {
    return (await this.meta()).confirmedEmpty === true;
  }
  async setConfirmedEmpty(value: boolean) {
    await this.patchMeta({ confirmedEmpty: value });
  }
  async reset() {
    const db = await open();
    const transaction = db.transaction(["messages", "meta"], "readwrite");
    transaction.objectStore("messages").delete(this.range());
    transaction.objectStore("meta").delete(this.scope);
    await done(transaction);
  }
}

/** Reads and writes that fail (private mode, quota, corruption) must not break the chat. */
export class TolerantConversationCache implements ConversationCache {
  private unavailable = false;
  constructor(
    private readonly inner: ConversationCache,
    private readonly timeoutMs = 2000,
  ) {}
  private async attempt<T>(fallback: T, read: () => Promise<T>): Promise<T> {
    if (this.unavailable) return fallback;
    let timer: ReturnType<typeof setTimeout> | undefined;
    try {
      // An IndexedDB upgrade or stalled storage operation must never keep a
      // cold chat waiting forever. The server remains the source of truth.
      return await Promise.race([
        read(),
        new Promise<never>((_resolve, reject) => {
          timer = setTimeout(
            () => reject(new Error(t("conversationCache.conversationCacheTimedOut"))),
            this.timeoutMs,
          );
        }),
      ]);
    } catch (error) {
      this.unavailable = true;
      console.warn("Conversation cache unavailable", error);
      return fallback;
    } finally {
      clearTimeout(timer);
    }
  }
  conversationId() {
    return this.attempt(undefined, () => this.inner.conversationId());
  }
  setConversationId(id: string) {
    return this.attempt(undefined, () => this.inner.setConversationId(id));
  }
  title() {
    return this.attempt(undefined, () => this.inner.title());
  }
  setTitle(title: string | undefined) {
    return this.attempt(undefined, () => this.inner.setTitle(title));
  }
  newestSequence() {
    return this.attempt(undefined, () => this.inner.newestSequence());
  }
  latest(limit?: number) {
    return this.attempt<Message[]>([], () => this.inner.latest(limit));
  }
  before(sequence: number, limit?: number) {
    return this.attempt<Message[]>([], () =>
      this.inner.before(sequence, limit),
    );
  }
  store(messages: Message[]) {
    return this.attempt(undefined, () => this.inner.store(messages));
  }
  reachedStart() {
    return this.attempt(false, () => this.inner.reachedStart());
  }
  setReachedStart(value: boolean) {
    return this.attempt(undefined, () => this.inner.setReachedStart(value));
  }
  confirmedEmpty() {
    return this.attempt(false, () => this.inner.confirmedEmpty());
  }
  setConfirmedEmpty(value: boolean) {
    return this.attempt(undefined, () => this.inner.setConfirmedEmpty(value));
  }
  reset() {
    return this.attempt(undefined, () => this.inner.reset());
  }
}

/** The device cache for one account's conversation at `historyPath`. */
export function openConversationCache(
  account: string,
  historyPath: string,
): ConversationCache {
  const scope = `${encodeURIComponent(account)}|${historyPath}`;
  if (typeof indexedDB === "undefined") return new MemoryConversationCache();
  return new TolerantConversationCache(new IndexedDBConversationCache(scope));
}

function accountRanges(account: string, compound: boolean) {
  return ["|", "~"].map((separator) => {
    const prefix = encodeURIComponent(account) + separator;
    const upper = prefix + "\uffff";
    return IDBKeyRange.bound(compound ? [prefix] : prefix, compound ? [upper] : upper);
  });
}

export async function chatStorageBytes(account: string): Promise<number> {
  if (typeof indexedDB === "undefined") return 0;
  const db = await open();
  const tx = db.transaction(["messages", "meta"]);
  const encoder = new TextEncoder();
  const counts = await Promise.all(["messages", "meta"].flatMap((name) =>
    accountRanges(account, name === "messages").map((range) => new Promise<number>((resolve, reject) => {
      let bytes = 0;
      const cursor = tx.objectStore(name).openCursor(range);
      cursor.onerror = () => reject(cursor.error);
      cursor.onsuccess = () => {
        const row = cursor.result;
        if (!row) { resolve(bytes); return; }
        bytes += encoder.encode(JSON.stringify(row.value)).byteLength;
        row.continue();
      };
    })),
  ));
  return counts.reduce((sum, bytes) => sum + bytes, 0);
}

export async function resetAccountChatStorage(account: string): Promise<void> {
  if (typeof indexedDB === "undefined") return;
  const db = await open();
  const tx = db.transaction(["messages", "meta"], "readwrite");
  const completion = done(tx);
  for (const name of ["messages", "meta"])
    for (const range of accountRanges(account, name === "messages"))
      tx.objectStore(name).delete(range);
  await completion;
}

export async function removeCachedChatMessages(
  ownerScope: string,
  conversationId: string | undefined,
  deleted: readonly { id: string; sequence: number }[],
): Promise<void> {
  if (typeof indexedDB === "undefined" || !deleted.length) return;
  const db = await open();
  const scope = `${encodeURIComponent(ownerScope)}|/conversation`;
  const transaction = db.transaction(["messages", "meta"], "readwrite");
  const completion = done(transaction);
  const fileIds = new Set<string>();
  const meta = await request(transaction.objectStore("meta").get(scope)) as Meta | undefined;
  if (!conversationId || !meta?.conversationId || meta.conversationId === conversationId) {
    const store = transaction.objectStore("messages");
    for (const item of deleted) {
      const key = [scope, item.sequence];
      const row = await request(store.get(key)) as Row | undefined;
      if (row?.message.id === item.id) {
        for (const id of deliveredFileIds(row.message)) fileIds.add(id);
        store.delete(key);
      }
    }
  }
  await completion;
  await removeDownloads(ownerScope, fileIds).catch(() => {});
}

export async function discardUnlistedFamilyChats(account: string, allowed: ReadonlySet<string>, replaced: ReadonlySet<string>) {
  if (typeof indexedDB === "undefined") return;
  const db = await open();
  const transaction = db.transaction(["messages", "meta"], "readwrite");
  const completion = done(transaction);
  const prefix = `${encodeURIComponent(account)}~`;
  const meta = transaction.objectStore("meta");
  const messages = transaction.objectStore("messages");
  const discard = (scope: string) => {
    if (!scope.endsWith("|/conversation")) return;
    const owner = scope.slice(prefix.length).split("|")[0].toLowerCase();
    if (allowed.has(owner) && !replaced.has(owner)) return;
    meta.delete(scope);
    messages.delete(IDBKeyRange.bound([scope, 0], [scope, Number.MAX_SAFE_INTEGER]));
  };
  const from = messages.openKeyCursor(IDBKeyRange.bound([prefix], [prefix + "\uffff"]));
  from.onsuccess = () => {
    const cursor = from.result;
    if (!cursor) return;
    const [scope] = cursor.key as [string, number];
    discard(scope);
    cursor.continue([scope, Number.MAX_SAFE_INTEGER + 1]);
  };
  const keys = await request(meta.getAllKeys(IDBKeyRange.bound(prefix, prefix + "\uffff")));
  keys.forEach((scope) => discard(String(scope)));
  await completion;
}

/** Every stored conversation on this device; used when the account changes. */
export async function clearConversationCaches(): Promise<void> {
  if (typeof indexedDB === "undefined") return;
  try {
    if (database) (await database.catch(() => undefined))?.close();
    database = undefined;
    for (const name of [DATABASE, ...RETIRED])
      await request(indexedDB.deleteDatabase(name));
  } catch (error) {
    console.warn("Conversation cache could not be cleared", error);
  }
}
