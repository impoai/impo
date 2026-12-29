import { ApiError, type ImpoClient } from "./client";
import { createDriveDocument, getDriveItem, saveDriveText, type DriveItem } from "./drive";
import {
  acceptDriveSave, driveTextHash, recreateDriveSave, refuseDriveSave, writeInProgress, type DriveWriting,
} from "../drive-writing";

const database = "impo-drive-writing-v1";
const records = "writing";
type Key = [account: string, owner: string, id: string];
const key = ({ account, owner, id }: DriveWriting): Key => [account, owner, id];
const keyString = (address: Key) => JSON.stringify(address);

function openWritingDatabase() {
  return new Promise<IDBDatabase>((resolve, reject) => {
    const request = indexedDB.open(database, 1);
    request.onupgradeneeded = () => request.result
      .createObjectStore(records, { keyPath: ["account", "owner", "id"] }).createIndex("account", "account");
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

function readWriting<T>(db: IDBDatabase, read: (rows: IDBObjectStore) => IDBRequest<T>) {
  return new Promise<T>((resolve, reject) => {
    const request = read(db.transaction(records).objectStore(records));
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

export async function clearDriveWriting(account: string) {
  if (!globalThis.indexedDB) return;
  const db = await openWritingDatabase();
  try {
    await new Promise<void>((resolve, reject) => {
      const tx = db.transaction(records, "readwrite");
      const cursor = tx.objectStore(records).index("account").openCursor(IDBKeyRange.only(account));
      cursor.onsuccess = () => {
        if (!cursor.result) return;
        cursor.result.delete();
        cursor.result.continue();
      };
      tx.oncomplete = () => resolve();
      tx.onabort = () => reject(tx.error);
    });
  } finally { db.close(); }
}

const signalFor = (api: ImpoClient) => AbortSignal.any([api.controller.signal, AbortSignal.timeout(30_000)]);

export class DriveWritingStore {
  private db?: Promise<IDBDatabase>;
  private channel?: BroadcastChannel;
  private listeners = new Set<() => void>();
  private snapshot = { entries: [] as DriveWriting[], working: new Set<string>() };
  private readGeneration = 0;
  private readonly ownerSignals = new Map<string, AbortController>();
  private readonly heldOwners: Set<string>;
  onOwnerUnavailable?: (owner: string) => void;

  constructor(private api: ImpoClient, private saved: (owner: string | undefined, item: DriveItem) => void, heldOwners: string[] = []) {
    this.heldOwners = new Set(heldOwners);
  }

  holdOwner(owner: string) {
    this.heldOwners.add(owner);
    this.ownerSignals.get(owner)?.abort();
    this.ownerSignals.delete(owner);
  }

  releaseOwner(owner: string) { this.heldOwners.delete(owner); }

  async resumeOwner(owner: string) {
    await this.refresh();
    this.releaseOwner(owner);
    for (const entry of this.snapshot.entries) if (entry.owner === owner) this.send(entry);
  }

  async deleteOwnerDrafts(owner: string) {
    this.holdOwner(owner);
    const db = await this.connect();
    this.api.controller.signal.throwIfAborted();
    const range = IDBKeyRange.bound([this.api.account, owner], [this.api.account, owner, []], false, true);
    await new Promise<void>((resolve, reject) => {
      const tx = db.transaction(records, "readwrite");
      tx.objectStore(records).delete(range);
      tx.oncomplete = () => resolve();
      tx.onabort = () => reject(tx.error);
    });
    await this.refresh();
    this.channel?.postMessage(this.api.account);
  }

  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };
  getSnapshot = () => this.snapshot;

  private show(entries = this.snapshot.entries, working = this.snapshot.working) {
    this.snapshot = { entries, working };
    this.listeners.forEach((listener) => listener());
  }

  private connect() {
    this.api.controller.signal.throwIfAborted();
    return this.db ??= openWritingDatabase().catch((error) => {
      this.db = undefined;
      throw error;
    });
  }

  start() {
    if (typeof BroadcastChannel !== "undefined") {
      this.channel = new BroadcastChannel(database);
      this.channel.onmessage = ({ data }) => {
        if (data === this.api.account) this.resume();
      };
    }
    this.resume();
    return () => {
      this.channel?.close();
      this.channel = undefined;
      void this.db?.then((db) => db.close(), () => {});
      this.db = undefined;
    };
  }

  resume = () => {
    void this.refresh().then(() => {
      for (const entry of this.snapshot.entries) this.send(entry);
    }).catch(() => {});
  };

  private async refresh() {
    const generation = ++this.readGeneration;
    const db = await this.connect();
    const entries = await readWriting<DriveWriting[]>(db, (rows) => rows.index("account").getAll(this.api.account));
    if (generation !== this.readGeneration || this.api.controller.signal.aborted) return;
    const saved = this.snapshot.entries.filter((entry) => entry.saved && !writeInProgress(entry) &&
      !entries.some((value) => keyString(key(entry)) === keyString(key(value))));
    this.show([...entries, ...saved]);
  }

  async change(entry: DriveWriting, update: (current: DriveWriting | undefined) => DriveWriting | undefined) {
    if (entry.account !== this.api.account) return;
    const address = key(entry);
    const db = await this.connect();
    this.api.controller.signal.throwIfAborted();
    const next = await new Promise<DriveWriting | undefined>((resolve, reject) => {
      let result: DriveWriting | undefined;
      const tx = db.transaction(records, "readwrite", { durability: "strict" });
      const rows = tx.objectStore(records);
      const read = rows.get(address);
      read.onsuccess = () => {
        if (this.api.controller.signal.aborted) { tx.abort(); return; }
        const previous = read.result as DriveWriting | undefined;
        const memory = this.snapshot.entries.find((value) => keyString(key(value)) === keyString(address) && !writeInProgress(value));
        result = update(previous ?? memory);
        if (result && writeInProgress(result)) rows.put(result);
        else if (previous) rows.delete(address);
      };
      tx.oncomplete = () => resolve(result);
      tx.onabort = () => reject(tx.error);
    });
    this.api.controller.signal.throwIfAborted();
    this.readGeneration++;
    const rows = this.snapshot.entries.filter((value) => keyString(key(value)) !== keyString(address));
    this.show(next && (writeInProgress(next) || next.saved) ? [...rows, next] : rows);
    this.channel?.postMessage(this.api.account);
    return next;
  }

  send(entry: DriveWriting) {
    if (!entry.pending || entry.refused || this.heldOwners.has(entry.owner) || this.api.controller.signal.aborted || navigator.onLine === false) return;
    const address = key(entry);
    const id = keyString(address);
    if (this.snapshot.working.has(id)) return;
    this.show(this.snapshot.entries, new Set([...this.snapshot.working, id]));
    const work = () => this.drain(entry, address);
    const running = navigator.locks
      ? navigator.locks.request(database + ":" + id, { ifAvailable: true }, (lock) => lock ? work() : undefined)
      : work();
    void running.catch(() => {}).finally(() => {
      const working = new Set(this.snapshot.working);
      working.delete(id);
      this.show(this.snapshot.entries, working);
    });
  }

  isSending(entry: DriveWriting) { return this.snapshot.working.has(keyString(key(entry))); }

  private async drain(entry: DriveWriting, address: Key) {
    const owner = entry.owner || undefined;
    const api = owner ? this.api.forOwner(owner) : this.api;
    let ownerSignal = this.ownerSignals.get(entry.owner);
    if (!ownerSignal) this.ownerSignals.set(entry.owner, ownerSignal = new AbortController());
    const db = await this.connect();
    while (!ownerSignal.signal.aborted && !this.api.controller.signal.aborted && !this.heldOwners.has(entry.owner) && navigator.onLine !== false) {
      const writing = await readWriting<DriveWriting | undefined>(db, (rows) => rows.get(address));
      const save = writing?.pending;
      if (!writing || !save || writing.refused) return;
      const match = (current: DriveWriting | undefined) => current?.pending?.id === save.id && current.itemId === writing.itemId;
      const signal = AbortSignal.any([signalFor(this.api), ownerSignal.signal]);
      try {
        const hash = await driveTextHash(save.text);
        const answer = writing.base
          ? await saveDriveText(api, writing.itemId, {
            id: save.id, text: save.text, ...(save.replaceBase
              ? { baseVersionId: save.replaceBase, replace: true }
              : { baseVersionId: writing.base.versionId, baseSha256: writing.base.sha256 }),
          }, signal)
          : await createDriveDocument(api, { id: writing.itemId, name: writing.name, parentId: writing.parentId, text: save.text }, signal)
            .then(({ item }) => ({ item, version: item.currentVersion, text: undefined }));
        if (!answer.version) return;
        signal.throwIfAborted();
        const version = answer.version;
        const text = answer.text ?? save.text;
        const verified = (answer.text === undefined ? hash : await driveTextHash(text)) === version.sha256;
        await this.change(writing, (current) => match(current) && current ? acceptDriveSave(current, version, hash, verified ? text : undefined) : current);
        this.saved(owner, answer.item);
      } catch (error) {
        if (!(error instanceof ApiError) || this.api.controller.signal.aborted) return;
        if (owner && error.status === 403 && error.code === "owner_unavailable") {
          this.holdOwner(owner);
          this.onOwnerUnavailable?.(owner);
          return;
        }
        if (signal.aborted) return;
        if (error.status === 404 && error.code === "not_found") {
          await this.change(writing, (current) => match(current) && current ? recreateDriveSave(current, crypto.randomUUID()) : current);
          continue;
        }
        if (error.status === 409 && error.code === "drive_version_conflict") {
          await this.change(writing, (current) => match(current) && current ? refuseDriveSave(current, { kind: "conflict" }) : current);
        } else if (!error.retryable && error.status >= 400 && error.status < 500 && ![401, 408, 425, 429].includes(error.status)) {
          await this.change(writing, (current) => match(current) && current ? refuseDriveSave(current, { kind: "rejected", message: error.message }) : current);
        }
        return;
      }
    }
  }

  async retry(entry: DriveWriting, replace: boolean) {
    if (!entry.refused) { this.send(entry); return; }
    let replaceBase: string | undefined;
    if (replace) {
      const api = entry.owner ? this.api.forOwner(entry.owner) : this.api;
      try {
        replaceBase = (await getDriveItem(api, entry.itemId, signalFor(this.api))).item.currentVersion?.id;
        if (!replaceBase) return;
      } catch (error) {
        if (!(error instanceof ApiError) || error.status !== 404 || error.code !== "not_found") throw error;
        const next = await this.change(entry, (current) => current?.refused && current.pending?.id === entry.pending?.id ? {
          ...recreateDriveSave(current, crypto.randomUUID()), refused: undefined,
        } : current);
        if (next) this.send(next);
        return;
      }
    }
    const next = await this.change(entry, (current) => current?.refused && current.pending?.id === entry.pending?.id && current.pending ? {
      ...current, refused: undefined, pending: { id: crypto.randomUUID(), text: current.pending.text, replaceBase },
    } : current);
    if (next) this.send(next);
  }
}
