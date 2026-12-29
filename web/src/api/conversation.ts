import { t } from "../i18n/runtime";
import { ImpoClient } from "./client";
import { debugMode } from "../debug-mode";
import {
  MemoryConversationCache,
  PAGE_SIZE,
  openConversationCache,
  removeCachedChatMessages,
  type ConversationCache,
} from "./conversation-cache";
import {
  MessageStore,
  type StoreEffect,
  type StreamOutcome,
} from "./message-store";
import { consumeStream } from "./stream";
import { ChatTimeline, type TimelineRow } from "./timeline";
import { MainChatWindow, type MainChatWindowState } from "./main-chat-window";
import type { MessageSync } from "./message-sync";
import { sameGrant, type SyncDeletion, type SyncGap } from "./message-sync-types";
import { removeDownloads } from "./download-cache";
import { deliveredFileIds } from "../delivered-images";
import { forgetSentFile } from "../sent-files";
import type { OutgoingCommand } from "./outgoing-commands";
import { startsQuietRun } from "../gadget-conversation";
import { startsReply } from "../outgoing-presentation";
import { timelineRules, type ChatEntry } from "../timeline-rows";
import {
  needsMessageHydration,
  terminal,
  type Branch,
  type Conversation,
  type ConversationAccess,
  type GroupMessageReceipt,
  type Message,
  type Part,
  type Receipt,
} from "./types";

export interface ConversationState {
  messages: Message[];
  active: string[];
  entries: readonly ChatEntry[];
  event: string;
  loading: boolean;
  hasOlder: boolean;
  loadingOlder: boolean;
  recoveringEmpty?: boolean;
  olderError?: Error;
  /**
   * Live updates are recovering on their own, or recovery stopped and needs an
   * explicit reload. A reload never resends anything.
   */
  connection?: "reconnecting" | "offline";
  catchingUp?: boolean;
  keptReadSequence?: number;
  checkedUnreadAfter?: number;
  syncStatus?: "receiving" | "offline";
  gaps?: readonly SyncGap[];
  hasLocalOlder?: boolean;
  loadingGap?: number;
  failedGap?: number;
  refreshingHistory?: boolean;
  conversationId?: string;
  title?: string;
  /** Set for a branch (contracts/branches.md); each read replaces it. */
  branch?: Branch;
  /** Set while the gadget this conversation stands for is shared (contracts/gadget-sharing.md); each read replaces it. */
  access?: ConversationAccess;
}
const ignore = () => {};
/** An unchanged branch keeps its object, so the page around the list does not redraw. */
function sameBranch(a?: Branch, b?: Branch) {
  return (
    !b ||
    (!!a &&
      a.sourceMessageId === b.sourceMessageId &&
      a.status === b.status &&
      a.summary === b.summary &&
      a.excerpt === b.excerpt)
  );
}
/**
 * Owns paged history and subscriptions. Leaving never cancels durable runs.
 *
 * Finished messages live in the device cache (`contracts/conversation-cache.md`):
 * the chat opens from it at once and the server is read only for what this
 * device has not seen. A detached controller keeps its state so a view that
 * returns to the conversation renders without a loading state.
 */
export class ConversationController {
  state: ConversationState = {
    messages: [],
    active: [],
    entries: [],
    event: "open",
    loading: true,
    hasOlder: false,
    loadingOlder: false,
    catchingUp: true,
  };
  private visits = 0;
  private controller = new AbortController();
  /** Messages, runs and the merge rules (contracts/message-store.md). */
  private store = new MessageStore();
  private timeline = new ChatTimeline<OutgoingCommand>(timelineRules);
  private sends: readonly OutgoingCommand[] = [];
  private sent = new Set<string>();
  private reported = new WeakMap<Message, { placed: boolean; run?: string; running: boolean }>();
  private streams = new Map<string, AbortController>();
  private timer?: ReturnType<typeof setTimeout>;
  private loading = false;
  /** A refresh asked for while one runs; it runs again once that one ends. */
  private again = false;
  private reads = 0;
  private hydrated = false;
  private confirmedEmpty?: boolean;
  private latestSequence = 0;
  private oldestSequence = 0;
  private emptyHistoryAttempts = 0;
  private readFailures = 0;
  private attached = false;
  private usageEnabled = false;
  /** A terminal reply without provider usage is checked once per Debug visit. */
  private usageReads = new Set<string>();
  /** The server said there is nothing older. Kept here as well as in the cache, which may be unavailable. */
  private reachedStart = false;
  /**
   * Runs of messages this view sent while it was attached (contracts/message-actions.md, Auto read).
   * A detach forgets them: a reply already running when the view returns is not its own any more.
   */
  private own = new Set<string>();
  private ownReplyFinished?: (reply: Message) => void;
  private local?: MainChatWindow;
  private localSync?: MessageSync;
  private legacyStarted = false;
  private localWindow?: MainChatWindowState["window"];
  private deleting = new Set<string>();
  constructor(
    private api: ImpoClient,
    readonly historyPath: string,
    private change: (state: ConversationState) => void,
    private cache: ConversationCache = new MemoryConversationCache(),
  ) {
    this.attached = change !== ignore;
  }
  useMainChatSync(sync?: MessageSync) {
    if (this.historyPath !== "/conversation" || sync === this.localSync) return;
    this.local?.detach();
    this.localWindow = undefined;
    this.legacyStarted = false;
    this.localSync = sync;
    this.local = sync && new MainChatWindow(sync, this.api.owner, (change) => this.applyMainChat(change));
    this.local?.prime();
    if (this.attached) this.local?.attach();
  }
  private applyMainChat({ phase, window, reset, revoked, older }: MainChatWindowState) {
    if (!this.local?.local && !this.legacyStarted) {
      this.legacyStarted = true;
      void this.refresh();
    }
    const syncStatus = phase === "syncing" ? "receiving" : phase === "offline" ? "offline" : undefined;
    if (revoked || reset || window && this.state.conversationId &&
      this.state.conversationId !== window.space.conversationId) {
      this.resetHistory();
      this.own.clear();
      this.localWindow = undefined;
      this.show("reset", {
        conversationId: undefined, hasOlder: false, hasLocalOlder: undefined, gaps: undefined, olderError: undefined,
        failedGap: undefined, loadingGap: undefined, loading: !revoked, syncStatus, keptReadSequence: undefined, checkedUnreadAfter: undefined,
      });
      if (revoked) {
        this.api.onOwnerUnavailable?.();
        return;
      }
    }
    if (!window) {
      this.emit({ syncStatus, ...(this.local?.local ? { catchingUp: phase !== "current" } : {}) });
      return;
    }
    const { space, messages, deleted, hasOlder } = window;
    const patch: Partial<ConversationState> = {
      conversationId: space.conversationId ?? undefined,
      keptReadSequence: space.lastReadSequence,
      hasOlder: hasOlder || space.gaps.length > 0,
      hasLocalOlder: hasOlder,
      gaps: space.gaps,
      loading: false,
      recoveringEmpty: false,
      catchingUp: phase === "syncing" || phase === "opening",
      refreshingHistory: false,
      syncStatus,
    };
    const reattach = this.localWindow === undefined;
    if (this.localWindow === window) {
      this.emit(patch);
      return;
    }
    this.localWindow = window;
    const removed = deleted.filter(({ id }) => !this.store.isDeleted(id));
    if (removed.length) this.removeMessages(removed, false);
    const read = "message-sync-" + ++this.reads;
    const admitted = this.store.active.filter((id) => this.own.has(id) && !space.active.some((run) => run.submissionId === id));
    const active = [...space.active];
    for (const submissionId of admitted) {
      const messageId = this.store.replyIds.get(submissionId) ?? "";
      if (!messages.some((message) => message.id === messageId && terminal(message.status)))
        active.push({ submissionId, messageId, status: "accepted" });
    }
    this.store.readStarted(read);
    const effects = this.store.pageRead(read, messages, active);
    this.hydrated = true;
    this.show(removed.length ? "delete" : older ? "older" : reattach ? "restore" : "read", patch);
    this.run(effects);
    this.settle();
  }
  private emit(patch: Partial<ConversationState> = {}) {
    if (!this.controller.signal.aborted) {
      this.state = { ...this.state, ...patch };
      if (this.attached) this.change(this.state);
    }
  }
  /** Shows what the store holds, plus any other state change. */
  private show(event: string, patch: Partial<ConversationState> = {}) {
    const discarded = this.report();
    this.emit({
      messages: this.deleting.size ? this.store.messages.filter((m) => !this.deleting.has(m.id)) : this.store.messages,
      active: this.store.active,
      entries: this.deleting.size ? this.timeline.entries.filter((row) => !row.server || !this.deleting.has(row.server.id)) : this.timeline.entries,
      event: discarded ? "delete" : event,
      connection: this.store.connection,
      ...patch,
    });
  }
  private removeMessages(deleted: readonly SyncDeletion[], show = true) {
    const ids = deleted.map((item) => item.id);
    if (!this.local?.local) {
      const hidden = new Set(ids);
      const retained = new Set(this.store.messages.filter((row) => !hidden.has(row.id)).flatMap(deliveredFileIds));
      const fileIds = this.store.messages.filter((row) => hidden.has(row.id)).flatMap(deliveredFileIds).filter((id) => !retained.has(id));
      for (const id of fileIds) forgetSentFile(this.api.account, id);
      void removeDownloads(this.api.scope, fileIds).catch(() => {});
    }
    for (const run of this.store.remove(ids)) this.streams.get(run)?.abort();
    this.timeline.remove(ids);
    if (show) this.show("delete");
  }
  async deleteMessage(id: string) {
    const message = this.store.messages.find((row) => row.id === id);
    if (!message || this.historyPath !== "/conversation" || this.deleting.has(id)) return;
    this.deleting.add(id);
    this.show("delete");
    try {
      await this.api.response(`/messages/${encodeURIComponent(id)}`, { method: "DELETE", signal: this.controller.signal });
      this.removeMessages([message]);
      void removeCachedChatMessages(this.api.scope, this.state.conversationId, [message]).catch(() => {});
      void this.localSync?.deleted(this.api.owner, message).catch(() => {});
    } finally {
      this.deleting.delete(id);
      this.show("delete");
    }
  }
  private report(): boolean {
    const { store, timeline } = this;
    const active = new Set(store.active);
    timeline.runs(active);
    const rows: TimelineRow[] = [];
    for (const message of store.messages) {
      const submissionId = store.submissionOf(message.id);
      const placed = store.isPlaced(message.id);
      const running = submissionId !== undefined && active.has(submissionId);
      const known = this.reported.get(message);
      if (known && known.placed === placed && known.run === submissionId && known.running === running) continue;
      this.reported.set(message, { placed, run: submissionId, running });
      rows.push({ message, placed, submissionId, quiet: startsQuietRun(message) });
    }
    if (rows.length) timeline.rows(rows);
    const copies = new Map<string, Message>();
    if (this.sends.length)
      for (const message of store.messages) {
        const clientId = timelineRules.clientId(message);
        if (clientId !== undefined && !copies.has(clientId)) copies.set(clientId, message);
      }
    const sent = new Set<string>();
    for (const row of this.sends) {
      const { delivery, command } = row;
      if (sent.has(delivery.clientId)) continue;
      sent.add(delivery.clientId);
      const receipt = command.receipt;
      const phase = delivery.phase === "accepted" ? "sent" : delivery.phase === "failed" ? "failed" : "sending";
      const run = phase === "sent" && receipt && "submissionId" in receipt && startsReply(command.path) ? receipt.submissionId : undefined;
      const copy = copies.get(delivery.clientId);
      timeline.send({
        clientId: delivery.clientId,
        phase,
        wantsReply: run !== undefined && active.has(run),
        local: row,
        serverMessageId: delivery.serverMessageId ?? copy?.id,
        sequence: copy && store.isPlaced(copy.id) ? copy.sequence : receipt && "sequence" in receipt ? receipt.sequence : undefined,
        submissionId: run,
        replyMessageId: run === undefined ? undefined : store.replyIds.get(run),
        shownAt: command.createdAt,
      });
    }
    let discarded = false;
    for (const clientId of this.sent)
      if (!sent.has(clientId)) {
        timeline.delivered(clientId);
        if (timeline.discard(clientId)) discarded = true;
      }
    this.sent = sent;
    return discarded;
  }
  outgoing(rows: readonly OutgoingCommand[]) {
    if (rows === this.sends) return;
    this.sends = rows;
    this.show("send");
  }
  private settle() {
    if (this.store.active.length) return;
    const before = this.timeline.entries;
    this.timeline.settle();
    if (this.timeline.entries !== before) this.show("settle");
  }
  /** Carries out what the store asks; a stream's own end passes its submission for backoff. */
  private run(effects: StoreEffect[], submissionId?: string) {
    // Reads and accepted commands may settle after detach. Only the visible
    // observer owns subscriptions; reattachment refreshes and resumes them.
    if (!this.attached) return;
    for (const effect of effects) {
      if (effect.type === "subscribe") this.subscribe(effect.submissionId);
      else if (
        effect.reason === "accepted" ||
        effect.reason === "followed" ||
        effect.reason === "reconnect"
      )
        void this.refresh();
      else
        this.schedule(
          effect.reason === "stream-broken" && submissionId
            ? Math.min(1500 * 2 ** this.store.brokenCount(submissionId), 30000)
            : 1500,
        );
    }
  }
  private schedule(delay: number) {
    if (this.controller.signal.aborted || !this.attached) return;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => void this.refresh(), delay);
  }
  /**
   * A view starts observing; it receives the current state at once. `ownReplyFinished` hears each
   * reply to a message this view sends from now on whose live stream ends completed with text.
   */
  attach(
    change: (state: ConversationState) => void,
    ownReplyFinished?: (reply: Message) => void,
  ) {
    this.change = change;
    this.ownReplyFinished = ownReplyFinished;
    this.own.clear();
    this.attached = true;
    this.visits++;
    this.emptyHistoryAttempts = 0;
    // A returning view gets a fresh chance to load older pages automatically.
    if (this.state.olderError)
      this.state = { ...this.state, olderError: undefined };
    change(this.state);
    this.localWindow = undefined;
    this.local?.attach();
  }
  private async markReachedStart() {
    this.reachedStart = true;
    await this.cache.setReachedStart(true);
  }
  /** The view left. Streams and timers stop; state and cursors stay for the next view. */
  detach() {
    this.local?.detach();
    this.change = ignore;
    this.ownReplyFinished = undefined;
    this.own.clear();
    this.attached = false;
    this.visits++;
    this.state = { ...this.state, catchingUp: true };
    clearTimeout(this.timer);
    this.streams.forEach((stream) => stream.abort());
    this.streams.clear();
  }
  private async page(
    window?: { beforeSequence: number } | { afterSequence: number },
  ) {
    const page = await this.api.history(
      this.historyPath,
      this.controller.signal,
      window,
    );
    if (page.hasMore) {
      const before = !window
        ? Number.MAX_SAFE_INTEGER
        : "beforeSequence" in window
          ? window.beforeSequence
          : undefined;
      const valid =
        page.messages.length > 0 &&
        (before !== undefined
          ? Number.isSafeInteger(page.nextBeforeSequence) &&
            page.nextBeforeSequence > 0 &&
            page.nextBeforeSequence < before
          : Number.isSafeInteger(page.nextAfterSequence) &&
            page.nextAfterSequence >
              (window as { afterSequence: number }).afterSequence);
      if (!valid) throw new Error(t("conversation.conversationPaginationDidNotAdvance"));
    }
    return page;
  }
  /** Whether anything older than the oldest shown message exists, here or on the server. */
  private async olderAvailable() {
    if (!this.reachedStart && !(await this.cache.reachedStart())) return true;
    return (await this.cache.before(this.oldestSequence, 1)).length > 0;
  }
  /** Shows the stored tail of the conversation before anything is fetched. */
  private async restore() {
    const store = this.store;
    const [cached, conversationId, title] = await Promise.all([
      this.cache.latest(PAGE_SIZE), this.cache.conversationId(), this.cache.title(),
    ]);
    if (this.controller.signal.aborted || this.local?.local || store !== this.store) return;
    if (!cached.length) {
      const confirmed = await this.cache.confirmedEmpty();
      if (this.controller.signal.aborted || this.local?.local || store !== this.store ||
        this.confirmedEmpty === false || !conversationId || !confirmed) return;
      this.confirmedEmpty = true;
      this.show("restore", { loading: false, refreshingHistory: true, conversationId, title });
      return;
    }
    this.oldestSequence = cached[0].sequence;
    this.latestSequence = cached.at(-1)!.sequence;
    this.hydrated = true;
    store.restored(cached);
    this.show("restore", {
      loading: false,
      refreshingHistory: true,
      title: this.state.title ?? title,
      conversationId: this.state.conversationId ?? conversationId,
    });
    const hasOlder = await this.olderAvailable();
    if (!this.local?.local && store === this.store) this.emit({ hasOlder });
  }
  private async keepConfirmedEmpty(value: boolean) {
    if (this.controller.signal.aborted || this.local?.local || this.confirmedEmpty === value) return;
    this.confirmedEmpty = value;
    await this.cache.setConfirmedEmpty(value);
  }
  /** The stored conversation belongs to a conversation the account no longer has. */
  private async replaced(page: Conversation) {
    const known = await this.cache.conversationId();
    if (this.local?.local || this.controller.signal.aborted) return false;
    if (!known || known === page.conversationId) {
      if (!known) await this.cache.setConversationId(page.conversationId);
      return false;
    }
    await this.cache.reset();
    if (this.local?.local || this.controller.signal.aborted) return false;
    this.resetHistory();
    this.show("reset", { hasOlder: false });
    return true;
  }
  private resetHistory() {
    this.hydrated = false;
    this.confirmedEmpty = undefined;
    this.latestSequence = 0;
    this.oldestSequence = 0;
    this.reachedStart = false;
    this.streams.forEach((stream) => stream.abort());
    this.streams.clear();
    this.store = new MessageStore();
    this.timeline.reset();
    this.sent = new Set();
    this.reported = new WeakMap();
    this.usageReads.clear();
  }
  async loadGap(gap: SyncGap) {
    if (!this.local?.local || this.state.loadingOlder) return;
    this.emit({ loadingOlder: true, loadingGap: gap.beforeSequence, olderError: undefined, failedGap: undefined });
    try {
      await this.local.loadGap(gap);
    } catch {
      this.emit({ failedGap: gap.beforeSequence });
    } finally {
      this.emit({ loadingOlder: false, loadingGap: undefined });
    }
  }
  async openUnread(after: number, gap?: SyncGap) {
    if (!this.local?.local || this.state.loadingOlder) return;
    const initial = this.localWindow?.space;
    this.emit({ loadingOlder: true, loadingGap: gap?.beforeSequence, olderError: undefined, failedGap: undefined });
    try {
      await this.local.openUnread(after, gap);
      if (!gap && initial && sameGrant(this.localWindow?.space, initial)) this.emit({ checkedUnreadAfter: after });
    } catch {
      this.emit(gap ? { failedGap: gap.beforeSequence } : { olderError: new Error(t("conversationHistory.retryEarlierMessages")) });
    } finally {
      this.emit({ loadingOlder: false, loadingGap: undefined });
    }
  }
  async loadOlder() {
    if (this.local?.local) {
      if (this.state.loadingOlder) return;
      this.emit({ loadingOlder: true, olderError: undefined });
      try {
        await this.local.loadOlder();
      } catch {
        this.emit({ olderError: new Error(t("conversationHistory.retryEarlierMessages")) });
      } finally {
        this.emit({ loadingOlder: false });
      }
      return;
    }
    if (
      !this.hydrated ||
      !this.state.hasOlder ||
      this.state.loadingOlder ||
      this.controller.signal.aborted
    )
      return;
    this.emit({ loadingOlder: true, olderError: undefined });
    const read = `older-${++this.reads}`;
    const store = this.store;
    store.readStarted(read);
    try {
      const shownBefore = this.oldestSequence;
      let older = await this.cache.before(shownBefore, PAGE_SIZE);
      const fromCache = older.length > 0;
      if (
        older.length < PAGE_SIZE &&
        !this.reachedStart &&
        !(await this.cache.reachedStart())
      ) {
        const page = await this.page({
          beforeSequence: older[0]?.sequence ?? this.oldestSequence,
        });
        if (this.controller.signal.aborted) return;
        if (this.local?.local) return;
        await this.cache.store(page.messages.filter((row) => !this.store.isDeleted(row.id)));
        if (!page.hasMore) await this.markReachedStart();
        older = [...page.messages, ...older];
      }
      if (this.controller.signal.aborted || this.local?.local || store !== this.store) return;
      if (older.length)
        this.oldestSequence = Math.min(this.oldestSequence, older[0].sequence);
      store.olderRead(read, older);
      this.show("older");
      const hasOlder = await this.olderAvailable();
      if (!this.local?.local && store === this.store) this.emit({ hasOlder });
      if (fromCache) void this.refreshAuthors(shownBefore);
      // Cached history may predate Debug mode. Hydrate its usage without rewriting the cache.
      if (debugMode.enabled()) void this.refresh();
    } catch (error) {
      if (!this.controller.signal.aborted) {
        store.olderRead(read, []);
        this.emit({ olderError: error as Error });
      }
    } finally {
      this.emit({ loadingOlder: false });
    }
  }
  /**
   * Reads an older page shown from the cache once from the server, so the authors on it are
   * current (contracts/conversation-cache.md, Older messages). Only `author` changes in the
   * cache; a failed read leaves the page as stored and is not retried.
   */
  private async refreshAuthors(beforeSequence: number) {
    const read = `authors-${++this.reads}`;
    const store = this.store;
    store.readStarted(read);
    let page: Conversation | undefined;
    try {
      page = await this.page({ beforeSequence });
      if (this.controller.signal.aborted || this.local?.local || store !== this.store) return;
      // Another conversation now: the next refresh resets the cache (Opening a conversation, step 4).
      if (page.conversationId !== (await this.cache.conversationId())) page = undefined;
      else if (!this.local?.local) await this.cache.store(page.messages.filter((row) => !this.store.isDeleted(row.id)));
    } catch {
      page = undefined;
    }
    if (this.controller.signal.aborted || this.local?.local || store !== this.store) return;
    store.olderRead(read, page?.messages ?? []);
    if (page) this.show("read");
  }
  async refresh() {
    if (this.controller.signal.aborted) return;
    if (this.local?.local) {
      this.local.wake();
      return;
    }
    if (this.loading) {
      this.again = true;
      return;
    }
    this.loading = true;
    this.again = false;
    const visit = this.visits;
    let read: string | undefined;
    try {
      if (!this.hydrated) await this.restore();
      if (this.controller.signal.aborted || this.local?.local) return;
      if (!this.state.refreshingHistory) this.emit({ refreshingHistory: true });
      const usage = debugMode.enabled();
      if (usage !== this.usageEnabled) this.usageReads.clear();
      this.usageEnabled = usage;
      // The newest stored page is read again: a message's author can change after it was sent (contracts/family.md).
      const shown = this.hydrated
        ? (await this.cache.latest(PAGE_SIZE))[0]?.sequence
        : undefined;
      if (this.controller.signal.aborted) return;
      let after = this.store.syncAfter(
        shown === undefined ? this.latestSequence : shown - 1,
      );
      if (usage) {
        for (const message of this.store.messages)
          if (
            message.role === "assistant" &&
            terminal(message.status) &&
            (!message.usage || !message.trace) &&
            !this.usageReads.has(message.id)
          )
            after = Math.min(after, message.sequence - 1);
      }
      const followed = this.store;
      const idle = !followed.active.length;
      const signs = followed.runSigns;
      let more = true;
      while (more) {
        const initial = !this.hydrated;
        read = `read-${++this.reads}`;
        const store = this.store;
        store.readStarted(read);
        const page = await this.page(
          initial ? undefined : { afterSequence: after },
        );
        if (this.controller.signal.aborted || this.local?.local || store !== this.store) return;
        if (await this.replaced(page)) {
          after = 0;
          continue;
        }
        if (this.local?.local) return;
        await this.cache.store(page.messages.filter((row) => !this.store.isDeleted(row.id)));
        if (initial && !page.hasMore) await this.markReachedStart();
        if (page.title !== undefined) await this.cache.setTitle(page.title);
        if (this.controller.signal.aborted || store !== this.store) return;
        if (usage && debugMode.enabled())
          for (const message of page.messages)
            if (terminal(message.status)) this.usageReads.add(message.id);
        for (const message of page.messages)
          this.latestSequence = Math.max(this.latestSequence, message.sequence);
        if (initial) this.oldestSequence = page.nextBeforeSequence;
        this.hydrated = true;
        const effects = store.pageRead(
          read,
          page.messages,
          page.activeSubmissions,
        );
        read = undefined;
        this.show("read", {
          conversationId: page.conversationId,
          title: page.title ?? this.state.title,
          branch: sameBranch(this.state.branch, page.branch)
            ? this.state.branch
            : (page.branch ?? this.state.branch),
          // A read without `access` means the gadget has no members now.
          access:
            this.state.access?.role === page.access?.role
              ? this.state.access
              : page.access,
          loading: false,
          ...(initial ? { hasOlder: page.hasMore } : {}),
        });
        this.run(effects);
        const pageEmpty = !page.messages.length && !page.activeSubmissions.length;
        if (initial || !pageEmpty) {
          await this.keepConfirmedEmpty(
            initial && pageEmpty && !page.hasMore && !store.messages.length && !store.active.length,
          );
        }
        // The first request is the newest page. Its hasMore points BACKWARD;
        // only later incremental reads may continue forward automatically.
        more = !initial && page.hasMore;
        after = page.nextAfterSequence;
      }
      const emptyHistory =
        this.state.messages.length > 0 &&
        this.state.messages.every(needsMessageHydration);
      this.emptyHistoryAttempts = emptyHistory
        ? this.emptyHistoryAttempts + 1
        : 0;
      this.emit({
        recoveringEmpty: emptyHistory && this.emptyHistoryAttempts < 5,
        ...(emptyHistory && this.emptyHistoryAttempts >= 5
          ? { connection: "offline" as const }
          : {}),
        ...(this.attached && visit === this.visits ? { catchingUp: false } : {}),
      });
      this.readFailures = 0;
      if (idle && followed === this.store && signs === followed.runSigns) this.settle();
      else if (!this.store.active.length && this.timeline.entries.some((entry) => entry.kind === "reply" && entry.open)) this.again = true;
    } catch {
      if (!this.controller.signal.aborted && !this.local?.local) {
        // A failed read is retried with backoff; after three misses, the store offers an explicit reload.
        if (read) this.store.readFailed(read);
        this.readFailures++;
        this.show("read", { loading: false, recoveringEmpty: false });
      }
    } finally {
      if (read && this.local?.local) this.store.olderRead(read, []);
      this.loading = false;
      this.emit({ refreshingHistory: false });
      // No timer polls: the change stream (contracts/sync.md) asks for each refresh. Only a refresh
      // asked for meanwhile, a failed read's backoff and the empty-history retry are scheduled here.
      if (!this.controller.signal.aborted && this.attached) {
        if (this.again) this.schedule(0);
        else if (this.state.recoveringEmpty) this.schedule(2000);
        else if (this.readFailures && this.readFailures < 3)
          this.schedule(1500 * 2 ** (this.readFailures - 1));
      }
    }
  }
  /** The change stream named this conversation: an observed one refreshes, a detached one reads on attach. */
  changed() {
    if (this.attached && !this.controller.signal.aborted) void this.refresh();
  }
  replyTo(submissionId: string) {
    return this.store.replyIds.get(submissionId);
  }
  admitted(receipt: Receipt) {
    void this.keepConfirmedEmpty(false);
    if (this.attached) this.own.add(receipt.submissionId);
    const effects = this.store.followed(receipt.submissionId);
    this.show("receipt", { loading: false });
    this.run(effects);
  }
  accepted(receipt: Receipt, text: string, createdAt: string) {
    void this.keepConfirmedEmpty(false);
    // A receipt that arrives while the view is away is not read on its own when it returns.
    if (this.attached) this.own.add(receipt.submissionId);
    const effects = this.store.accepted({
      submissionId: receipt.submissionId,
      messageId: receipt.messageId,
      text,
      createdAt,
    });
    this.show("receipt");
    this.run(effects);
  }
  acceptedGroupMessage(receipt: GroupMessageReceipt, createdAt: string, parts?: Part[], sticker?: string, clientMessageId?: string) {
    void this.keepConfirmedEmpty(false);
    this.store.restored([{
      id: receipt.messageId,
      ...(clientMessageId ? { clientMessageId } : {}),
      sequence: receipt.sequence,
      role: "user",
      text: receipt.text,
      createdAt,
      status: "completed",
      parts,
      ...(sticker ? { sticker } : {}),
    }]);
    this.show("receipt");
    this.changed();
  }
  /** A device continuation already has server-owned messages; recover them as-is. */
  resumeSubmission(submissionId: string) {
    void this.keepConfirmedEmpty(false);
    const effects = this.store.followed(submissionId);
    this.show("receipt");
    this.run(effects);
  }
  private subscribe(id: string) {
    if (
      this.streams.has(id) ||
      this.controller.signal.aborted ||
      this.store.brokenCount(id) >= 5
    )
      return;
    const stream = new AbortController();
    const store = this.store;
    this.streams.set(id, stream);
    store.streamOpened(id);
    const signal = AbortSignal.any([
      stream.signal,
      this.controller.signal,
      this.api.controller.signal,
    ]);
    void (async () => {
      let outcome: StreamOutcome = "finished";
      try {
        const response = await this.api.response(
          `/submissions/${encodeURIComponent(id)}/stream`,
          { headers: { Accept: "text/event-stream" }, signal },
        );
        await consumeStream(
          response,
          (value) => {
            if (signal.aborted || store !== this.store) return;
            store.streamUpdated(id, new Date().toISOString(), value);
            this.show("stream");
            if (value.finished) this.finishedLive(id, value.messageId);
          },
          signal,
        );
      } catch {
        outcome = signal.aborted ? "aborted" : "broken";
      } finally {
        if (this.streams.get(id) === stream) this.streams.delete(id);
        if (store === this.store) {
          const effects = store.streamEnded(id, outcome);
          this.show("stream");
          this.run(effects, id);
        }
      }
    })();
  }
  /** A live stream ended: its reply is the view's own when this view sent the message (Auto read). */
  private finishedLive(submissionId: string, messageId: string) {
    if (!this.attached || !this.own.delete(submissionId)) return;
    const reply = this.store.messages.find((m) => m.id === messageId);
    if (reply?.status === "completed" && reply.text.trim())
      this.ownReplyFinished?.(reply);
  }
  reconnect() {
    this.emptyHistoryAttempts = 0;
    this.readFailures = 0;
    this.store.reconnect();
    this.show("read");
    return this.refresh();
  }
  async cancel() {
    await Promise.all(
      this.state.active.map((id) =>
        this.api.mutate(`/submissions/${encodeURIComponent(id)}/cancel`),
      ),
    );
  }
  close() {
    this.local?.detach();
    this.controller.abort();
    clearTimeout(this.timer);
    this.streams.forEach((stream) => stream.abort());
    this.streams.clear();
  }
}

const live = new WeakMap<ImpoClient, Map<string, ConversationController>>();
/** The account's open conversation controllers, for the change stream. */
export function openConversationControllers(
  api: ImpoClient,
): ConversationController[] {
  return [...(live.get(api)?.values() ?? [])];
}
/**
 * The one controller for a conversation while its account is signed in. Views
 * attach and detach; the controller, its cursors and any reply still streaming
 * outlive the route. Closing the client closes every controller.
 */
export function conversationController(
  api: ImpoClient,
  historyPath: string,
): ConversationController {
  let controllers = live.get(api);
  if (!controllers) {
    controllers = new Map();
    live.set(api, controllers);
    const open = controllers;
    api.controller.signal.addEventListener("abort", () => {
      open.forEach((controller) => controller.close());
      open.clear();
    });
  }
  let controller = controllers.get(historyPath);
  if (!controller) {
    controller = new ConversationController(
      api,
      historyPath,
      ignore,
      openConversationCache(api.scope, historyPath),
    );
    controllers.set(historyPath, controller);
  }
  return controller;
}
