import { debugMode } from "../debug-mode";
import { terminal } from "./types";
import type { SyncWindow } from "./message-sync-db";
import type { MessageSync, MessageSyncSnapshot } from "./message-sync";
import { sameGap, sameGrant, type StoredSpace, type SyncGap } from "./message-sync-types";
import { gapNearWindow } from "../message-sync-gaps";

export interface MainChatWindowState {
  phase: MessageSyncSnapshot["phase"];
  window?: SyncWindow;
  revoked: boolean;
  reset: boolean;
  older: boolean;
}

export class MainChatWindow {
  private unsubscribe?: () => void;
  private space?: StoredSpace;
  private window?: SyncWindow;
  private from?: number;
  private omitted?: SyncGap;
  private unreadStart?: number;
  private pendingWindow?: Promise<void>;
  private revision = -1;
  private authors?: string;
  private usage?: number;
  private readingOlder = false;

  constructor(
    private sync: MessageSync,
    private owner: string | undefined,
    private show: (state: MainChatWindowState) => void,
  ) {}

  attach() {
    if (!this.unsubscribe) {
      this.unsubscribe = this.sync.subscribe(() => this.update());
      this.revision = -1;
      this.authors = undefined;
      this.usage = undefined;
      this.update();
      this.sync.wakeIfIdle();
    }
  }

  prime() {
    const space = this.sync.space(this.owner);
    const kept = !this.window && space && this.sync.kept(space);
    if (!kept) return;
    this.space = space;
    this.window = kept;
    this.from = kept.messages[0]?.sequence;
    this.show({ phase: this.sync.getSnapshot().phase, reset: false, revoked: false, older: false, window: kept });
  }

  detach() {
    this.unsubscribe?.();
    this.unsubscribe = undefined;
    this.pendingWindow = undefined;
  }

  get local() {
    const { complete, phase } = this.sync.getSnapshot();
    const space = this.sync.space(this.owner);
    return phase === "opening" || phase === "syncing" || !!space?.ready || !!space && complete || this.sync.revoked(this.owner) || !!this.window;
  }

  wake() {
    this.refreshUsage();
    this.sync.wake();
  }

  private refreshUsage(older = false) {
    if (!debugMode.enabled()) {
      this.usage = undefined;
      return;
    }
    const window = this.window;
    if (!window) return;
    const rows = older ? window.messages.slice(0, 50) : window.messages.slice(-50);
    const first = rows[0]?.sequence;
    if (first === undefined || first === this.usage ||
      !rows.some((row) => row.role === "assistant" && terminal(row.status) && (!row.usage || !row.trace))) return;
    this.usage = first;
    void this.sync.refreshUsage(window.space, first - 1);
  }

  private update() {
    const { phase, revision, complete } = this.sync.getSnapshot();
    const space = this.sync.space(this.owner);
    const reset = !!this.space && (!space || !sameGrant(this.space, space));
    if (reset) {
      this.pendingWindow = undefined;
      this.window = undefined;
      this.from = undefined;
      this.omitted = undefined;
      this.unreadStart = undefined;
      this.authors = undefined;
      this.usage = undefined;
    }
    this.space = space;
    if (!space?.ready && !complete || !space) {
      this.show({ phase, reset, revoked: this.sync.revoked(this.owner), older: false });
      return;
    }
    if (this.revision === revision && !reset) {
      this.show({ phase, reset, revoked: false, older: false, window: this.window });
      return;
    }
    this.revision = revision;
    if (reset) this.show({ phase, reset, revoked: false, older: false });
    void this.load(space, false).catch(() => {
      if (this.unsubscribe) this.show({ phase: "offline", reset: false, revoked: false, older: false, window: this.window });
    });
  }

  private load(space: StoredSpace, older: boolean) {
    const pending: Promise<void> = Promise.resolve(this.sync.read(this.owner, this.from, this.omitted)).then((window) => {
      if (this.pendingWindow !== pending) return this.pendingWindow;
      if (!window || !this.unsubscribe || !sameGrant(window.space, space) || !sameGrant(this.space, space)) return;
      this.present(window, older || this.readingOlder);
    });
    this.pendingWindow = pending;
    return pending;
  }

  private present(window: SyncWindow, older: boolean) {
    this.from = window.messages[0]?.sequence;
    this.window = window;
    const { phase } = this.sync.getSnapshot();
    this.show({ phase, reset: false, revoked: false, older, window });
    this.refreshUsage(older);
    const rows = older ? window.messages.slice(0, 50) : window.messages.slice(-50);
    const key = rows.map((row) => row.sequence).join(",");
    if (this.authors !== key) {
      this.authors = key;
      void this.sync.refreshAuthors(window.space, rows);
    }
  }

  async loadOlder() {
    const window = this.window;
    if (!window || this.readingOlder) return;
    const gap = gapNearWindow(window.space.gaps, this.from, window.hasOlder);
    if (gap) return this.loadGap(gap);
    if (!window.hasOlder || this.from === undefined) return;
    this.readingOlder = true;
    try {
      const older = await this.sync.older(window.space, this.from);
      if (!older?.length || !sameGrant(this.space, window.space)) return;
      this.from = older[0].sequence;
      await this.load(window.space, true);
    } finally {
      this.readingOlder = false;
    }
  }

  private async expand(space: StoredSpace, after: number, before: number) {
    const omitted = await this.sync.omittedHistory(space, after, before);
    if (!this.unsubscribe || !sameGrant(this.space, space)) return;
    this.omitted = omitted;
    this.from = Math.min(this.from ?? before, after + 1);
    await this.load(space, true);
  }

  async openUnread(after: number, gap?: SyncGap) {
    const space = this.window?.space;
    if (!space || this.readingOlder) return;
    this.unreadStart = after;
    if (gap) return this.loadGap(gap, after);
    if (this.from === undefined) return;
    this.readingOlder = true;
    try {
      await this.expand(space, after, this.from);
    } finally {
      this.readingOlder = false;
    }
  }

  async loadGap(gap: SyncGap, after?: number) {
    const space = this.window?.space;
    if (!space || this.readingOlder) return;
    this.readingOlder = true;
    try {
      const before = this.from ?? gap.beforeSequence;
      if (this.omitted && sameGap(this.omitted, gap)) {
        await this.expand(space, after ?? gap.afterSequence, gap.beforeSequence);
        return;
      }
      const forward = after ?? (this.unreadStart !== undefined && this.unreadStart < gap.beforeSequence - 1
        ? Math.max(this.unreadStart, gap.afterSequence) : undefined);
      const filled = await this.sync.fill(space, gap, forward);
      if (!this.unsubscribe || !sameGrant(this.space, space)) return;
      if (!filled) {
        await this.load(space, true);
        if (this.window?.space.gaps.some((current) => sameGap(current, gap))) throw new Error("History page unavailable");
        return;
      }
      if (forward !== undefined) {
        if (before > forward) await this.expand(space, forward, before);
        else await this.load(space, true);
        return;
      }
      if (gap.beforeSequence <= before) {
        const added = await this.sync.older(space, gap.beforeSequence);
        if (added?.length) this.from = added[0].sequence;
      }
      await this.load(space, true);
    } finally {
      this.readingOlder = false;
    }
  }
}
