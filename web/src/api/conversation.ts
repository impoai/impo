import { ImpoClient } from "./client";
import {
  MemoryConversationCache,
  PAGE_SIZE,
  openConversationCache,
  type ConversationCache,
} from "./conversation-cache";
import { consumeStream } from "./stream";
import {
  terminal,
  needsMessageHydration,
  type Conversation,
  type Message,
  type Receipt,
} from "./types";

export interface ConversationState {
  messages: Message[];
  active: string[];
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
  title?: string;
}
const ignore = () => {};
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
    loading: true,
    hasOlder: false,
    loadingOlder: false,
  };
  private controller = new AbortController();
  private streams = new Map<string, AbortController>();
  private failures = new Map<string, number>();
  private timer?: ReturnType<typeof setTimeout>;
  private loading = false;
  private revision = 0;
  private hydrated = false;
  private latestSequence = 0;
  private oldestSequence = 0;
  private reconcileAfter?: number;
  private streamRevision = 0;
  private emptyHistoryAttempts = 0;
  private refreshFailures = 0;
  private attached = false;
  /** The server said there is nothing older. Kept here as well as in the cache, which may be unavailable. */
  private reachedStart = false;
  constructor(
    private api: ImpoClient,
    readonly historyPath: string,
    private change: (state: ConversationState) => void,
    private cache: ConversationCache = new MemoryConversationCache(),
  ) {
    this.attached = change !== ignore;
  }
  private emit(patch: Partial<ConversationState> = {}) {
    if (!this.controller.signal.aborted) {
      this.state = { ...this.state, ...patch };
      if (this.attached) this.change(this.state);
    }
  }
  /** A view starts observing; it receives the current state at once. */
  attach(change: (state: ConversationState) => void) {
    this.change = change;
    this.attached = true;
    this.emptyHistoryAttempts = 0;
    // A returning view gets a fresh chance to load older pages automatically.
    if (this.state.olderError)
      this.state = { ...this.state, olderError: undefined };
    change(this.state);
  }
  private async markReachedStart() {
    this.reachedStart = true;
    await this.cache.setReachedStart(true);
  }
  /** The view left. Streams and timers stop; state and cursors stay for the next view. */
  detach() {
    this.change = ignore;
    this.attached = false;
    clearTimeout(this.timer);
    this.streams.forEach((stream) => stream.abort());
    this.streams.clear();
  }
  /** Merge a bounded page without discarding older pages or newer stream text. */
  private merge(incoming: Message[], snapshot: Map<string, Message>) {
    const byId = new Map(this.state.messages.map((m) => [m.id, m]));
    for (const message of incoming) {
      const current = byId.get(message.id);
      const changedDuringRead = current && current !== snapshot.get(message.id);
      const next =
        current && (current.status === "streaming" || changedDuringRead)
          ? { ...current, sequence: message.sequence }
          : message;
      byId.set(
        message.id,
        current && JSON.stringify(current) === JSON.stringify(next)
          ? current
          : next,
      );
    }
    return [...byId.values()].sort((a, b) => a.sequence - b.sequence);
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
      if (!valid) throw new Error("Conversation pagination did not advance.");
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
    const cached = await this.cache.latest(PAGE_SIZE);
    if (this.controller.signal.aborted || !cached.length) return;
    this.oldestSequence = cached[0].sequence;
    this.latestSequence = cached.at(-1)!.sequence;
    this.hydrated = true;
    this.emit({
      messages: this.merge(cached, new Map()),
      loading: false,
      title: this.state.title ?? (await this.cache.title()),
    });
    this.emit({ hasOlder: await this.olderAvailable() });
  }
  /** The stored conversation belongs to a conversation the account no longer has. */
  private async replaced(page: Conversation) {
    const known = await this.cache.conversationId();
    if (!known || known === page.conversationId) {
      if (!known) await this.cache.setConversationId(page.conversationId);
      return false;
    }
    await this.cache.reset();
    this.hydrated = false;
    this.latestSequence = 0;
    this.oldestSequence = 0;
    this.reconcileAfter = undefined;
    this.reachedStart = false;
    this.emit({ messages: [], hasOlder: false });
    return true;
  }
  async loadOlder() {
    if (
      !this.hydrated ||
      !this.state.hasOlder ||
      this.state.loadingOlder ||
      this.controller.signal.aborted
    )
      return;
    this.emit({ loadingOlder: true, olderError: undefined });
    const snapshot = new Map(this.state.messages.map((m) => [m.id, m]));
    try {
      let older = await this.cache.before(this.oldestSequence, PAGE_SIZE);
      if (
        older.length < PAGE_SIZE &&
        !this.reachedStart &&
        !(await this.cache.reachedStart())
      ) {
        const page = await this.page({
          beforeSequence: older[0]?.sequence ?? this.oldestSequence,
        });
        if (this.controller.signal.aborted) return;
        await this.cache.store(page.messages);
        if (!page.hasMore) await this.markReachedStart();
        older = [...page.messages, ...older];
      }
      if (this.controller.signal.aborted) return;
      if (older.length)
        this.oldestSequence = Math.min(this.oldestSequence, older[0].sequence);
      this.emit({ messages: this.merge(older, snapshot) });
      this.emit({ hasOlder: await this.olderAvailable() });
    } catch (error) {
      if (!this.controller.signal.aborted)
        this.emit({ olderError: error as Error });
    } finally {
      this.emit({ loadingOlder: false });
    }
  }
  async refresh() {
    if (this.loading || this.controller.signal.aborted) return;
    this.loading = true;
    const revision = this.revision;
    const streamRevision = this.streamRevision;
    try {
      if (!this.hydrated) await this.restore();
      if (this.controller.signal.aborted) return;
      let after = Math.min(
        this.latestSequence,
        this.reconcileAfter ?? this.latestSequence,
      );
      let more = true;
      while (more) {
        const initial = !this.hydrated;
        const snapshot = new Map(this.state.messages.map((m) => [m.id, m]));
        const page = await this.page(
          initial ? undefined : { afterSequence: after },
        );
        if (this.controller.signal.aborted || revision !== this.revision)
          return;
        if (await this.replaced(page)) {
          after = 0;
          continue;
        }
        await this.cache.store(page.messages);
        if (initial && !page.hasMore) await this.markReachedStart();
        if (page.title !== undefined) await this.cache.setTitle(page.title);
        if (this.controller.signal.aborted || revision !== this.revision)
          return;
        const messages = this.merge(page.messages, snapshot);
        for (const message of page.messages)
          this.latestSequence = Math.max(this.latestSequence, message.sequence);
        if (initial) this.oldestSequence = page.nextBeforeSequence;
        this.hydrated = true;
        this.emit({
          messages,
          title: page.title ?? this.state.title,
          loading: false,
          ...(initial ? { hasOlder: page.hasMore } : {}),
          active: page.activeSubmissions
            .filter((run) => !terminal(run.status))
            .map((run) => run.submissionId),
          // Live updates pause after repeated interruptions; the run continues on the server.
          connection: page.activeSubmissions.some(
            (run) =>
              !terminal(run.status) &&
              (this.failures.get(run.submissionId) || 0) >= 5,
          )
            ? "offline"
            : undefined,
        });
        for (const run of page.activeSubmissions)
          if (!terminal(run.status) && !this.streams.has(run.submissionId))
            this.subscribe(run.submissionId);
        // The first request is the newest page. Its hasMore points BACKWARD;
        // only later incremental reads may continue forward automatically.
        more = !initial && page.hasMore;
        after = page.nextAfterSequence;
      }
      // Revisit unfinished replies even when their sequence is below the sync
      // cursor. A cursor alone cannot recover final text or parts after a gap.
      if (streamRevision === this.streamRevision) {
        const unfinished = this.state.messages.filter(
          (m) => !terminal(m.status) || needsMessageHydration(m),
        );
        this.reconcileAfter = unfinished.length
          ? Math.min(...unfinished.map((m) => m.sequence - 1))
          : undefined;
      }
      const emptyHistory =
        this.state.messages.length > 0 &&
        this.state.messages.every(needsMessageHydration);
      this.emptyHistoryAttempts = emptyHistory
        ? this.emptyHistoryAttempts + 1
        : 0;
      this.refreshFailures = 0;
      this.emit({
        recoveringEmpty: emptyHistory && this.emptyHistoryAttempts < 5,
        ...(emptyHistory && this.emptyHistoryAttempts >= 5
          ? { connection: "offline" as const }
          : {}),
      });
    } catch {
      if (!this.controller.signal.aborted) {
        // The timer keeps retrying; after a few misses, offer an explicit reload.
        this.refreshFailures++;
        this.emit({
          loading: false,
          recoveringEmpty: false,
          connection: this.refreshFailures >= 3 ? "offline" : "reconnecting",
        });
      }
    } finally {
      this.loading = false;
      if (!this.controller.signal.aborted && this.attached) {
        clearTimeout(this.timer);
        this.timer = setTimeout(
          () => void this.refresh(),
          revision !== this.revision
            ? 0
            : this.state.recoveringEmpty
              ? 2000
              : this.state.active.length
                ? 15000
                : 60000,
        );
      }
    }
  }
  accepted(receipt: Receipt, text: string, createdAt: string) {
    this.revision++;
    if (!this.state.messages.some((m) => m.id === receipt.messageId))
      this.emit({
        messages: [
          ...this.state.messages,
          {
            id: receipt.messageId,
            role: "user",
            text,
            status: "completed",
            createdAt,
            sequence:
              Math.max(0, ...this.state.messages.map((m) => m.sequence)) + 1,
          },
        ],
      });
    this.subscribe(receipt.submissionId);
    void this.refresh();
  }
  /** A device continuation already has server-owned messages; recover them as-is. */
  resumeSubmission(submissionId: string) {
    this.revision++;
    this.subscribe(submissionId);
    void this.refresh();
  }
  private subscribe(id: string) {
    if (
      this.streams.has(id) ||
      this.controller.signal.aborted ||
      (this.failures.get(id) || 0) >= 5
    )
      return;
    const stream = new AbortController();
    this.streams.set(id, stream);
    this.emit({ active: [...new Set([...this.state.active, id])] });
    const signal = AbortSignal.any([
      stream.signal,
      this.controller.signal,
      this.api.controller.signal,
    ]);
    void (async () => {
      let assistantId: string | undefined;
      let completed = false;
      try {
        const response = await this.api.response(
          `/submissions/${encodeURIComponent(id)}/stream`,
          { headers: { Accept: "text/event-stream" }, signal },
        );
        await consumeStream(
          response,
          (value) => {
            if (!value.messageId || signal.aborted) return;
            assistantId = value.messageId;
            if (value.done && terminal(value.status)) completed = true;
            const prior = this.state.messages.find(
              (m) => m.id === value.messageId,
            );
            const message: Message = {
              id: value.messageId,
              role: "assistant",
              text: value.text,
              parts: value.parts,
              status: value.finished
                ? value.error
                  ? "failed"
                  : value.status
                : "streaming",
              createdAt: prior ? prior.createdAt : new Date().toISOString(),
              sequence:
                prior?.sequence ??
                Math.max(0, ...this.state.messages.map((m) => m.sequence)) + 1,
            };
            this.streamRevision++;
            this.reconcileAfter = Math.min(
              this.reconcileAfter ?? message.sequence - 1,
              message.sequence - 1,
            );
            this.emit({
              messages: prior
                ? this.state.messages.map((m) =>
                    m.id === message.id ? message : m,
                  )
                : [...this.state.messages, message],
            });
          },
          signal,
        );
        this.failures.delete(id);
      } catch {
        if (!signal.aborted) {
          const failures = (this.failures.get(id) || 0) + 1;
          this.failures.set(id, failures);
          this.emit({ connection: failures >= 5 ? "offline" : "reconnecting" });
        }
      } finally {
        this.streams.delete(id);
        if (assistantId)
          this.emit({
            messages: this.state.messages.map((m) =>
              m.id === assistantId && m.status === "streaming"
                ? { ...m, status: "reconnecting" }
                : m,
            ),
          });
        if (completed)
          this.emit({ active: this.state.active.filter((run) => run !== id) });
        if (!this.controller.signal.aborted && this.attached) {
          clearTimeout(this.timer);
          this.timer = setTimeout(
            () => void this.refresh(),
            Math.min(1500 * 2 ** (this.failures.get(id) || 0), 30000),
          );
        }
      }
    })();
  }
  reconnect() {
    this.emptyHistoryAttempts = 0;
    this.refreshFailures = 0;
    this.failures.clear();
    this.emit({ connection: "reconnecting" });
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
    this.controller.abort();
    clearTimeout(this.timer);
    this.streams.forEach((stream) => stream.abort());
    this.streams.clear();
  }
}

const live = new WeakMap<ImpoClient, Map<string, ConversationController>>();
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
      openConversationCache(api.account, historyPath),
    );
    controllers.set(historyPath, controller);
  }
  return controller;
}
