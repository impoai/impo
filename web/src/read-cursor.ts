export interface CursorWrite {
  sessionId: string;
  seq: number;
  coversNewest: boolean;
}

export interface PendingReadStorage {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
}

const key = (sessionId: string) => sessionId.toLowerCase();

export class PendingReads {
  private entries: Readonly<Record<string, number>>;
  private answered: Readonly<Record<string, number>> = {};
  private held: Readonly<Record<string, number>>;
  private listeners = new Set<() => void>();
  constructor(
    private readonly storage: PendingReadStorage | undefined,
    private readonly storageKey: string,
  ) {
    this.entries = this.load();
    this.held = this.entries;
  }

  snapshot = (): Readonly<Record<string, number>> => this.entries;

  positions = (): Readonly<Record<string, number>> => this.held;

  get(sessionId: string): number | undefined {
    return this.entries[key(sessionId)];
  }

  add(sessionId: string, seq: number) {
    const id = key(sessionId);
    if ((this.entries[id] ?? -1) >= seq) return;
    this.change({ ...this.entries, [id]: seq });
  }

  settle(sessionId: string, seq: number, stored = seq) {
    const id = key(sessionId);
    if (Number.isSafeInteger(stored) && stored > (this.answered[id] ?? -1))
      this.answered = { ...this.answered, [id]: stored };
    const entry = this.entries[id];
    if (entry === undefined || entry > seq) return;
    const { [id]: _settled, ...rest } = this.entries;
    this.change(rest);
  }

  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };

  private change(next: Record<string, number>) {
    this.entries = next;
    const held = { ...this.answered };
    for (const [id, seq] of Object.entries(next)) held[id] = Math.max(held[id] ?? -1, seq);
    this.held = held;
    try {
      this.storage?.setItem(this.storageKey, JSON.stringify(next));
    } catch {}
    this.listeners.forEach((listener) => listener());
  }

  private load(): Record<string, number> {
    try {
      const raw = JSON.parse(this.storage?.getItem(this.storageKey) ?? "{}") as unknown;
      if (!raw || typeof raw !== "object" || Array.isArray(raw)) return {};
      return Object.fromEntries(Object.entries(raw).filter(([, seq]) =>
        typeof seq === "number" && Number.isSafeInteger(seq) && seq >= 0));
    } catch {
      return {};
    }
  }
}

const stores = new Map<string, PendingReads>();
export function pendingReadsFor(account: string, storage: PendingReadStorage | undefined): PendingReads {
  const storageKey = `impo.pendingReads:${account}`;
  let store = stores.get(storageKey);
  if (!store) {
    store = new PendingReads(storage, storageKey);
    stores.set(storageKey, store);
  }
  return store;
}

export interface CursorReporterOptions {
  send: (write: CursorWrite) => Promise<number>;
  visible: () => boolean;
  pending: PendingReads;
}

export class CursorReporter {
  private known = new Map<string, number>();
  private writing = new Set<string>();
  private covering = new Map<string, boolean>();
  private closed = false;
  constructor(private readonly options: CursorReporterOptions) {}

  cursor(sessionId: string): number | undefined {
    const known = this.known.get(key(sessionId));
    const pending = this.options.pending.get(sessionId);
    return known === undefined ? pending : pending === undefined ? known : Math.max(known, pending);
  }

  learn(sessionId: string, seq: number) {
    if (!Number.isSafeInteger(seq) || seq < 0) return;
    const known = this.known.get(key(sessionId));
    if (known === undefined || seq > known) this.known.set(key(sessionId), seq);
  }

  report(sessionId: string, seq: number, coversNewest: boolean) {
    if (!Number.isSafeInteger(seq) || seq < 0 || this.closed) return;
    const cursor = this.cursor(sessionId);
    if (cursor !== undefined && seq <= cursor) return;
    if (!this.options.visible()) return;
    this.learn(sessionId, seq);
    this.covering.set(key(sessionId), coversNewest);
    this.options.pending.add(sessionId, seq);
    void this.write(sessionId);
  }

  flush() {
    if (this.closed) return;
    for (const sessionId of Object.keys(this.options.pending.snapshot()))
      void this.write(sessionId);
  }

  close() {
    this.closed = true;
  }

  private async write(sessionId: string) {
    const id = key(sessionId);
    const seq = this.options.pending.get(id);
    if (seq === undefined || this.writing.has(id) || this.closed) return;
    this.writing.add(id);
    let answered = false;
    try {
      const stored = await this.options.send({ sessionId, seq, coversNewest: this.covering.get(id) ?? false });
      answered = true;
      this.options.pending.settle(id, seq, stored);
      if (Number.isSafeInteger(stored) && stored >= 0 && stored < seq && this.known.get(id) === seq) this.known.set(id, stored);
      else this.learn(id, stored);
    } catch {
      answered = false;
    } finally {
      this.writing.delete(id);
      if (answered && (this.options.pending.get(id) ?? -1) > seq) void this.write(sessionId);
    }
  }
}
