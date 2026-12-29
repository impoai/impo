import { record } from "./api/types";

const valueLimit = 1024 * 1024;
const totalLimit = 10 * 1024 * 1024;
export const storeMessageLimit = 2 * valueLimit + 16 * 1024;
export const storeMessageStart = '{"t":"store",';

const database = "impo-mini-games-v1";
const records = "saves";
type Row = { save: string; name: string; value: string };

const prefix = (scope: string) => "impo:game:" + encodeURIComponent(scope);
const bytes = (text: string) => new TextEncoder().encode(text).length;
const entrySize = (name: string, value: string) => bytes(JSON.stringify(name)) + bytes(JSON.stringify(value)) + 2;

function openDatabase() {
  return new Promise<IDBDatabase>((resolve, reject) => {
    const request = indexedDB.open(database, 1);
    request.onupgradeneeded = () => request.result.createObjectStore(records, { keyPath: ["save", "name"] });
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

function transact<T>(db: IDBDatabase, mode: IDBTransactionMode, work: (rows: IDBObjectStore) => IDBRequest<T>) {
  return new Promise<T>((resolve, reject) => {
    const tx = db.transaction(records, mode);
    const request = work(tx.objectStore(records));
    tx.oncomplete = () => resolve(request.result);
    tx.onabort = () => reject(tx.error);
    tx.commit?.();
  });
}

function earlierSave(save: string) {
  try {
    const raw = localStorage.getItem(save);
    if (raw === null) return;
    const saved = record(JSON.parse(raw)) ?? {};
    return {
      raw,
      entries: Object.entries(saved).filter((entry): entry is [string, string] =>
        !!entry[0] && entry[0].length <= 1024 && typeof entry[1] === "string"),
    };
  } catch {}
}

export class GameStorage {
  private readonly save: string;
  private readonly sizes = new Map<string, number>();
  private total = 1;
  private db?: Promise<IDBDatabase>;
  private readable = false;

  constructor(scope: string, id: string) { this.save = prefix(scope) + ":" + id; }

  private get rows() { return IDBKeyRange.bound([this.save], [this.save, []]); }

  async load(): Promise<Record<string, string>> {
    const values: Record<string, string> = Object.create(null);
    const earlier = earlierSave(this.save);
    try {
      this.db = openDatabase();
      const db = await this.db;
      const kept = await transact(db, earlier ? "readwrite" : "readonly", (rows) => {
        const all = rows.getAll(this.rows) as IDBRequest<Row[]>;
        for (const [name, value] of earlier?.entries ?? []) rows.put({ save: this.save, name, value } satisfies Row);
        return all;
      });
      for (const { name, value } of kept) values[name] = value;
      this.readable = true;
      if (earlier && localStorage.getItem(this.save) === earlier.raw) localStorage.removeItem(this.save);
    } catch {}
    for (const [name, value] of earlier?.entries ?? []) values[name] = value;
    for (const [name, value] of Object.entries(values)) this.count(name, entrySize(name, value));
    return values;
  }

  async change({ op, key: name, value }: Record<string, unknown>): Promise<boolean> {
    try {
      if (op === "clear") {
        this.sizes.clear();
        this.total = 1;
        await this.write((rows) => rows.delete(this.rows));
        return true;
      }
      if (typeof name !== "string" || !name || name.length > 1024) return false;
      if (op === "remove") {
        this.count(name, 0);
        await this.write((rows) => rows.delete([this.save, name]));
        return true;
      }
      if (op !== "set" || typeof value !== "string" || bytes(value) > valueLimit) return false;
      const size = entrySize(name, value);
      if (this.total - (this.sizes.get(name) ?? 0) + size > totalLimit) return false;
      this.count(name, size);
      await this.write((rows) => rows.put({ save: this.save, name, value } satisfies Row));
      return true;
    } catch {
      return false;
    }
  }

  close() { void this.db?.then((db) => db.close(), () => {}); }

  private count(name: string, size: number) {
    this.total += size - (this.sizes.get(name) ?? 0);
    if (size) this.sizes.set(name, size);
    else this.sizes.delete(name);
  }

  private async write(work: (rows: IDBObjectStore) => IDBRequest) {
    if (!this.readable || !this.db) throw new Error("storage");
    await transact(await this.db, "readwrite", work);
  }
}

export async function openGameStorage(scope: string, game: { id: string; players: number }, signal: AbortSignal) {
  if (game.players !== 1) return { saves: {} };
  const storage = new GameStorage(scope, game.id);
  signal.addEventListener("abort", () => storage.close(), { once: true });
  return { storage, saves: await storage.load() };
}

export async function deleteGameStorage(account: string) {
  const root = prefix(account);
  try {
    for (const name of Object.keys(localStorage)) {
      if (name.startsWith(root + ":") || name.startsWith(root + "~")) localStorage.removeItem(name);
    }
  } catch {}
  try {
    const db = await openDatabase();
    try {
      for (const [from, to] of [[root + ":", root + ";"], [root + "~", root + "\x7f"]])
        await transact(db, "readwrite", (rows) => rows.delete(IDBKeyRange.bound([from], [to], false, true)));
    } finally { db.close(); }
  } catch {}
}
