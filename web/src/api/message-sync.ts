import { debugMode } from "../debug-mode";
import { isCatchUpSync } from "../sync-status";
import { ApiError, ImpoClient } from "./client";
import { MessageSyncDatabase, messageSyncDatabaseName, type SyncWindow } from "./message-sync-db";
import {
  isSyncPage,
  isSyncPosition,
  messageSyncHeaders,
  sameGrant,
  syncPageSize,
  validMessage,
  type StoredSpace,
  type SyncDeletion,
  type SyncGap,
  type SyncHistory,
  type SyncMessage,
  type SyncPage,
} from "./message-sync-types";

export interface MessageSyncSnapshot {
  phase: "opening" | "syncing" | "current" | "offline" | "unsupported";
  catchUpStartedAt?: number;
  spaces: readonly StoredSpace[];
  complete: boolean;
  confirmed: boolean;
  revision: number;
}

export type LegacyChat = (space: StoredSpace, signal: AbortSignal) => Promise<{
  rows: () => Promise<SyncMessage[]>;
  remove: () => Promise<void>;
} | undefined>;

const initial: MessageSyncSnapshot = { phase: "opening", spaces: [], complete: false, confirmed: false, revision: 0 };

export class MessageSync {
  private lifetime = new AbortController();
  private db?: MessageSyncDatabase;
  private channel?: BroadcastChannel;
  private listeners = new Set<() => void>();
  private followingJoin = new Map<string, number>();
  private requests = 0;
  private follow = false;
  private run?: Promise<void>;
  private retryTimer?: ReturnType<typeof setTimeout>;
  private bodyTimers = new Map<string, ReturnType<typeof setTimeout>>();
  private bodyRunning = new Set<string>();
  private misses = 0;
  private lastSuccessAt?: number;
  private afterOffline = false;
  private fills = new Map<string, Promise<boolean>>();
  private imports = new Map<string, Promise<void>>();
  private cleaning = new Set<string>();
  private windows = new Map<string, SyncWindow>();
  private warming?: Promise<void>;
  private snapshot = initial;

  constructor(
    private api: ImpoClient,
    private legacy: LegacyChat,
    private purgeFile: (owner: string | undefined, fileId: string) => void | Promise<void> = () => {},
    private purgeLegacy: (current: readonly StoredSpace[], previous: readonly StoredSpace[]) => Promise<void> = async () => {},
  ) {}

  getSnapshot = () => this.snapshot;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };

  private update(patch: Partial<MessageSyncSnapshot>) {
    if (this.lifetime.signal.aborted) return;
    this.snapshot = { ...this.snapshot, ...patch };
    for (const listener of this.listeners) listener();
  }

  private get signal() { return this.lifetime.signal; }

  async start() {
    try {
      const name = await messageSyncDatabaseName(this.api);
      if (this.signal.aborted) return;
      const db = await MessageSyncDatabase.open(name);
      if (this.signal.aborted) {
        db.close();
        return;
      }
      this.db = db;
      if (typeof BroadcastChannel !== "undefined") {
        const channel = new BroadcastChannel(name);
        channel.onmessage = ({ data }) => {
          if (data === "clear") {
            this.close();
            this.api.close();
          }
          if (data === "commit") void this.publish().catch(() => {});
          if (data?.type === "purge") void Promise.resolve(this.purgeFile(data.owner, data.fileId)).catch(() => {});
        };
        this.channel = channel;
      }
      await this.publish();
      this.wake();
    } catch {
      this.update({ phase: "unsupported" });
    }
  }

  close() {
    if (this.signal.aborted) return;
    this.lifetime.abort();
    clearTimeout(this.retryTimer);
    for (const timer of this.bodyTimers.values()) clearTimeout(timer);
    this.channel?.close();
    this.db?.close();
    this.db = undefined;
    this.windows.clear();
    this.snapshot = { ...initial, phase: "offline", complete: true };
    for (const listener of this.listeners) listener();
  }

  private async publish(notifyTabs = false, request?: number) {
    const db = this.db;
    if (!db) return;
    const { spaces, state } = await db.inventory();
    if (this.signal.aborted) return;
    const before = this.snapshot;
    const previous = before.spaces;
    if (request !== undefined) {
      for (const space of spaces) {
        const key = space.ownerId.toLowerCase();
        if ((this.followingJoin.get(key) ?? request) < request) this.followingJoin.delete(key);
      }
    }
    this.update({ spaces, complete: state.complete, confirmed: this.snapshot.confirmed || request !== undefined,
      revision: this.snapshot.revision + 1 });
    if (notifyTabs && !this.signal.aborted) this.channel?.postMessage("commit");
    for (const space of spaces) {
      if (!space.imported && space.conversationId && (space.ready || state.complete))
        this.importSpace(db, space);
    }
    if (state.complete) {
      const grantsChanged = previous.length !== spaces.length ||
        spaces.some((space) => !sameGrant(previous.find((old) => old.ownerId === space.ownerId), space));
      if (!before.revision || request !== undefined && (!before.complete || !before.confirmed || grantsChanged))
        void this.purgeLegacy(spaces, previous).catch(() => {});
      for (const space of spaces)
        if (space.legacyCleanup) this.cleanLegacy(db, space);
    }
    void this.purgeFiles(db);
  }

  private importSpace(db: MessageSyncDatabase, space: StoredSpace) {
    const key = JSON.stringify([space.ownerId, space.membershipId, space.conversationId]);
    if (this.imports.has(key)) return;
    const job = (async () => {
      const legacy = await this.legacy(space, this.signal);
      if (!await db.importLegacy(space, await legacy?.rows() ?? [], !!legacy, this.signal)) return;
      await this.publish(true);
    })().catch(() => {}).finally(() => this.imports.delete(key));
    this.imports.set(key, job);
  }

  private cleanLegacy(db: MessageSyncDatabase, space: StoredSpace) {
    const key = JSON.stringify([space.ownerId, space.membershipId, space.conversationId]);
    if (this.cleaning.has(key)) return;
    this.cleaning.add(key);
    void (async () => {
      const legacy = await this.legacy(space, this.signal);
      this.signal.throwIfAborted();
      if (!sameGrant(this.space(space.kind === "personal" ? undefined : space.ownerId), space)) return;
      await legacy?.remove();
      await db.finishLegacyCleanup(space, this.signal);
    })().catch(() => {}).finally(() => this.cleaning.delete(key));
  }

  private async purgeFiles(db: MessageSyncDatabase) {
    try {
      for (const purge of await db.purges()) {
        this.signal.throwIfAborted();
        if (!purge.retained) {
          const owner = purge.kind === "personal" ? undefined : purge.ownerId;
          await this.purgeFile(owner, purge.fileId);
          this.channel?.postMessage({ type: "purge", owner, fileId: purge.fileId });
        }
        await db.finishPurge(purge, this.signal);
      }
    } catch {}
  }

  fileAccess(owner: string | undefined, messageId: string, fileId: string) {
    const grant = this.space(owner);
    return async () => {
      if (this.signal.aborted) return false;
      const current = this.space(owner);
      if (grant && !sameGrant(current, grant)) return false;
      return current && this.db
        ? this.db.canReadFile(current, messageId, fileId)
        : !this.snapshot.complete;
    };
  }

  joined(owner: string) {
    this.followingJoin.set(owner.toLowerCase(), this.requests);
    this.update({ revision: this.snapshot.revision + 1 });
    this.wake();
  }

  revoked(owner?: string) {
    if (this.signal.aborted) return true;
    if (!this.snapshot.confirmed || !owner || this.followingJoin.has(owner.toLowerCase())) return false;
    return !this.space(owner);
  }

  space(owner?: string) {
    if (owner && this.followingJoin.has(owner.toLowerCase())) return;
    return this.snapshot.spaces.find((space) =>
      owner ? space.ownerId.toLowerCase() === owner.toLowerCase() : space.kind === "personal");
  }

  read(owner?: string, from?: number, omitted?: SyncGap) {
    const space = this.space(owner);
    const reading = space && this.db?.readWindow(space.ownerId, from, omitted);
    if (!omitted) void reading?.then((window) => this.keepWindow(window)).catch(() => {});
    return reading;
  }

  kept(space: StoredSpace) {
    const window = this.windows.get(space.ownerId.toLowerCase());
    return window && sameGrant(window.space, space) ? window : undefined;
  }

  warm(owner?: string) {
    if (!this.signal.aborted) void this.read(owner)?.catch(() => {});
  }

  warmAll() {
    if (this.warming || this.signal.aborted) return;
    this.warming = (async () => {
      for (const space of this.snapshot.spaces) {
        if (this.signal.aborted) return;
        if (this.kept(space)) continue;
        await this.read(space.kind === "personal" ? undefined : space.ownerId)?.catch(() => undefined);
      }
    })().finally(() => { this.warming = undefined; });
  }

  private keepWindow(window: SyncWindow | undefined) {
    if (!window || this.signal.aborted) return;
    const extra = window.messages.length - syncPageSize;
    this.windows.set(window.space.ownerId.toLowerCase(), extra > 0
      ? { ...window, messages: window.messages.slice(extra), hasOlder: true }
      : window);
  }

  older(space: StoredSpace, before: number) { return this.db?.older(space.ownerId, before); }

  omittedHistory(space: StoredSpace, after: number, before: number) {
    return this.db?.omittedHistory(space.ownerId, after, before);
  }

  preview<T>(space: StoredSpace, project: (row: SyncMessage) => T | undefined, acceptedId?: string) {
    return this.db?.preview(space.ownerId, project, acceptedId);
  }

  bytes() { return this.db?.bytes() ?? Promise.resolve(0); }

  async resetLocal() {
    if (!this.db || this.signal.aborted) return;
    this.update({ confirmed: false });
    this.windows.clear();
    await this.db.reset(this.signal);
    await this.publish(true);
    this.wake();
  }

  wakeIfIdle() {
    if (!this.run) this.wake();
  }

  offline() {
    if (this.snapshot.phase === "unsupported") return;
    this.afterOffline = true;
    this.update({ phase: "offline", catchUpStartedAt: undefined });
  }

  wake() {
    if (!this.db || this.signal.aborted || this.snapshot.phase === "unsupported") return;
    clearTimeout(this.retryTimer);
    if (globalThis.navigator?.onLine === false) {
      this.offline();
      return;
    }
    this.follow = true;
    if (this.run) return;
    const db = this.db;
    this.run = this.sync(db).finally(() => {
      this.run = undefined;
      if (this.follow) this.wake();
    });
  }

  private async sync(db: MessageSyncDatabase) {
    try {
      while (this.follow && !this.signal.aborted) {
        this.follow = false;
        const catchUpStartedAt = isCatchUpSync(Date.now(), this.lastSuccessAt, this.afterOffline) ? performance.now() : undefined;
        this.afterOffline = false;
        if (this.snapshot.phase !== "syncing" || this.snapshot.catchUpStartedAt !== catchUpStartedAt)
          this.update({ phase: "syncing", catchUpStartedAt });
        await this.batch(db);
        if (globalThis.navigator?.onLine === false) {
          this.offline();
          return;
        }
        this.lastSuccessAt = Date.now();
      }
      this.misses = 0;
      this.update({ phase: "current", catchUpStartedAt: undefined });
    } catch (error) {
      if (this.signal.aborted) return;
      if (!this.snapshot.complete && error instanceof ApiError &&
        (error.status === 404 || error.code === "session_required")) {
        this.update({ phase: "unsupported", catchUpStartedAt: undefined });
        return;
      }
      this.offline();
      this.retryTimer = setTimeout(() => this.wake(), Math.min(60_000, 1500 * 2 ** this.misses++));
    } finally {
      if (!this.signal.aborted) this.refreshBodyRetries(db);
    }
  }

  private async batch(db: MessageSyncDatabase) {
    let recoveries = 0;
    while (!this.signal.aborted) {
      const checkpoint = await db.checkpoint();
      const query = new URLSearchParams({ since: String(checkpoint.version) });
      if (checkpoint.cursor !== null) query.set("cursor", checkpoint.cursor);
      if (debugMode.enabled()) query.set("usage", "true");
      let page: SyncPage;
      const issued = ++this.requests;
      try {
        page = await this.get<SyncPage>(this.api, "/sync?" + query);
      } catch (error) {
        if (error instanceof ApiError && error.code === "invalid_sync_cursor" &&
          recoveries++ < 2 && (checkpoint.cursor || checkpoint.version > 0)) {
          await db.recover(checkpoint, this.signal);
          continue;
        }
        throw error;
      }
      if (!isSyncPage(page, checkpoint.version, checkpoint.upper) ||
        page.nextCursor !== null && page.nextCursor === checkpoint.cursor) {
        throw new Error("Invalid message sync page");
      }
      if (!await db.apply(checkpoint, page, this.signal)) continue;
      await this.publish(true, issued);
      this.refreshBodyRetries(db);
      if (page.nextCursor === null) return;
    }
  }

  private async get<T>(api: ImpoClient, path: string) {
    const signal = AbortSignal.any([this.signal, AbortSignal.timeout(30_000)]);
    return (await api.response(path, { signal, headers: messageSyncHeaders })).json() as Promise<T>;
  }

  private history<T>(space: StoredSpace, query: string) {
    const api = space.kind === "personal" ? this.api : this.api.forOwner(space.ownerId);
    return this.get<T>(api, "/conversation?" + query);
  }

  async collect<T>(space: StoredSpace, project: (message: SyncMessage) => T[], signal: AbortSignal) {
    const active = () => !this.signal.aborted && !signal.aborted && space.kind === "family" && sameGrant(this.space(space.ownerId), space);
    if (!this.db || !active()) return;
    const result = await this.db.collect(space, project, AbortSignal.any([this.signal, signal]));
    if (active()) return result;
  }

  fill(space: StoredSpace, gap: SyncGap, after?: number) {
    const key = JSON.stringify([space.ownerId, space.membershipId, space.conversationId, gap, after]);
    const current = this.fills.get(key);
    if (current) return current;
    const load = this.fillPage(space, gap, after).finally(() => this.fills.delete(key));
    this.fills.set(key, load);
    return load;
  }

  private async fillPage(space: StoredSpace, gap: SyncGap, after?: number) {
    const db = this.db;
    if (!db || this.signal.aborted || !sameGrant(this.space(space.kind === "personal" ? undefined : space.ownerId), space)) return false;
    const start = after === undefined ? `beforeSequence=${gap.beforeSequence}` : `afterSequence=${after}`;
    const page = await this.history<SyncHistory>(space, `${start}&limit=${syncPageSize}`);
    if (!Array.isArray(page.messages) || !page.messages.every(validMessage) || typeof page.hasMore !== "boolean" ||
      (page.hasMore && (!page.messages.length || (after === undefined
        ? !isSyncPosition(page.nextBeforeSequence) || page.nextBeforeSequence >= gap.beforeSequence
        : !isSyncPosition(page.nextAfterSequence) || page.nextAfterSequence <= after || page.messages.at(-1)?.sequence !== page.nextAfterSequence)))) {
      throw new Error("Invalid gap history page");
    }
    if (!await db.fill(space, gap, page, this.signal, after)) return false;
    await this.publish(true);
    return true;
  }

  private refreshBodyRetries(db: MessageSyncDatabase) {
    for (const space of this.snapshot.spaces) void this.scheduleBodyRetry(db, space);
  }

  private async scheduleBodyRetry(db: MessageSyncDatabase, space: StoredSpace) {
    const { ownerId } = space;
    clearTimeout(this.bodyTimers.get(ownerId));
    this.bodyTimers.delete(ownerId);
    if (this.signal.aborted || this.bodyRunning.has(ownerId)) return;
    this.bodyRunning.add(ownerId);
    let next = -1;
    try {
      const work = await db.nextRetry(ownerId);
      if (!work) return;
      if (!sameGrant(space, { ...space, ...work })) return;
      if (work.due > Date.now()) {
        next = work.due - Date.now();
        return;
      }
      const page = await this.history<SyncHistory>(space, `afterSequence=${work.sequence - 1}&limit=1`).catch(() => undefined);
      if (await db.retryBody(work, page, this.signal)) await this.publish(true);
      next = 0;
    } catch {
      next = 1500;
    } finally {
      this.bodyRunning.delete(ownerId);
      const current = this.space(space.kind === "personal" ? undefined : space.ownerId);
      if (!this.signal.aborted && current && (next >= 0 || !sameGrant(current, space))) {
        this.bodyTimers.set(ownerId, setTimeout(() => void this.scheduleBodyRetry(db, current), Math.max(next, 0)));
      }
    }
  }

  async refreshUsage(space: StoredSpace, afterSequence: number) {
    const db = this.db;
    if (!db || this.signal.aborted || !debugMode.enabled()) return;
    try {
      const page = await this.history<SyncHistory>(space, `afterSequence=${afterSequence}&limit=${syncPageSize}&usage=true`);
      if (Array.isArray(page.messages) && await db.usage(space, page, this.signal)) await this.publish(true);
    } catch {}
  }

  async refreshAuthors(space: StoredSpace, messages: readonly SyncMessage[]) {
    const db = this.db;
    if (!db || space.kind !== "family" || this.signal.aborted) return;
    const sequences = messages.filter((message) => message.role === "user").slice(-100).map((message) => message.sequence);
    if (!sequences.length) return;
    try {
      const page = await this.history<Pick<SyncHistory, "conversationId"> & {
        messages: Pick<SyncMessage, "id" | "sequence" | "author">[];
      }>(space, `authorSequences=${sequences.join(",")}`);
      if (Array.isArray(page.messages) && await db.authors(space, page, this.signal)) await this.publish(true);
    } catch {}
  }

  async deleted(owner: string | undefined, deleted: SyncDeletion) {
    const db = this.db;
    const space = this.space(owner);
    if (db && space) {
      this.windows.delete(space.ownerId.toLowerCase());
      await db.deleteMessage(space, deleted, this.signal);
      await this.publish(true);
    }
    this.wake();
  }
}
