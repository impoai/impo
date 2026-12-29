import {
  hasMessageContent,
  needsMessageHydration,
  record,
  replyErrorNotice,
  terminal,
  type ActiveSubmission,
  type Message,
  type Part,
} from "./types";
import type { StreamState } from "./stream";
import { taskResultPart } from "./task-result";

/** contracts/message-store.md: one conversation's messages and who may change each one. */
export type StoreEffect =
  | { type: "subscribe"; submissionId: string }
  | {
      type: "refresh";
      reason:
        | "accepted"
        | "followed"
        | "stream-finished"
        | "stream-broken"
        | "reconnect";
    };
export type StreamOutcome = "finished" | "broken" | "aborted";
export type StreamSnapshot = Pick<
  StreamState,
  "messageId" | "text" | "parts" | "status" | "finished" | "error"
>;

/** Parts the stream never sends; history keeps them while a stream writes the message. */
const historyOnly = new Set(["data-impo-gadget", "data-impo-call", taskResultPart]);
const callStates = ["input-streaming", "input-available"];
function partId(part: Part): string | undefined {
  if (typeof part.toolCallId === "string") return `call:${part.toolCallId}`;
  const data = record(part.data);
  if (part.type === "data-instant-file")
    return typeof data?.fileId === "string" ? `file:${data.fileId}` : undefined;
  if (part.type !== "data-impo-products") return undefined;
  const first = Array.isArray(data?.productIds) ? data.productIds[0] : undefined;
  const id = data?.selectionId || first;
  return typeof id === "string" ? `products:${id}` : undefined;
}
const callRank = (part: Part) => {
  const rank = callStates.indexOf(String(part.state));
  return rank < 0 ? callStates.length : rank;
};
function streamedParts(shown: readonly Part[], snapshot: readonly Part[]): Part[] {
  const held = new Map<string, Part>();
  for (const part of shown) {
    const id = partId(part);
    if (id !== undefined) held.set(id, part);
  }
  const parts = snapshot.map((part) => {
    const id = partId(part);
    const prior = id === undefined ? undefined : held.get(id);
    if (id !== undefined) held.delete(id);
    return prior && callRank(prior) > callRank(part) ? prior : part;
  });
  return [
    ...parts,
    ...held.values(),
    ...shown.filter((part) => historyOnly.has(part.type)),
  ];
}
const unfinished = (m: Message) =>
  m.role === "assistant" && !terminal(m.status);
/** History can report a reply completed before its content arrives. */
const toRecover = (m: Message) =>
  unfinished(m) ||
  (m.role === "assistant" && m.status === "completed" && !hasMessageContent(m));

interface Read {
  messages: Set<string>;
  submissions: Set<string>;
  finished: Set<string>;
}

export class MessageStore {
  messages: Message[] = [];
  active: string[] = [];
  replyIds: ReadonlyMap<string, string> = new Map();
  runSigns = 0;
  connection?: "reconnecting" | "offline";
  /** Open streams by submission, with the message each one writes once known. */
  private streams = new Map<string, string | undefined>();
  private broken = new Map<string, number>();
  private failedReads = 0;
  private reads = new Map<string, Read>();
  private unplaced = new Set<string>();
  private writers = new Map<string, string>();
  private deleted = new Set<string>();

  isDeleted(id: string) { return this.deleted.has(id); }

  remove(ids: readonly string[]) {
    for (const id of ids) this.deleted.add(id);
    const runs = [...this.replyIds].filter(([, id]) => this.isDeleted(id)).map(([run]) => run);
    this.messages = this.messages.filter((message) => !this.isDeleted(message.id));
    this.active = this.active.filter((id) => !runs.includes(id));
    return runs;
  }

  get working() {
    return this.active.length > 0;
  }
  isPlaced(messageId: string) {
    return !this.unplaced.has(messageId);
  }
  submissionOf(messageId: string) {
    return this.writers.get(messageId);
  }
  /** The next forward read starts below the oldest reply still to recover. */
  syncAfter(latestSequence: number) {
    const open = this.messages.filter(toRecover).map((m) => m.sequence - 1);
    return Math.min(latestSequence, ...open);
  }
  restored(messages: Message[]) {
    const shown = new Set(this.messages.map((m) => m.id));
    this.place(messages.filter((m) => !shown.has(m.id) && !this.isDeleted(m.id)));
  }
  readStarted(read: string) {
    this.reads.set(read, {
      messages: new Set(),
      submissions: new Set(),
      finished: new Set(),
    });
  }
  pageRead(
    read: string,
    messages: Message[],
    activeSubmissions: ActiveSubmission[],
  ): StoreEffect[] {
    const changed = this.endRead(read);
    this.merge(messages, changed);
    this.rememberReplies(activeSubmissions.map(({ submissionId, messageId }) => [submissionId, messageId]));
    const active = new Set(
      activeSubmissions
        .filter((run) => !terminal(run.status) && !this.isDeleted(run.messageId))
        .map((run) => run.submissionId),
    );
    for (const id of changed.submissions)
      if (this.active.includes(id)) active.add(id);
    for (const id of changed.finished) active.delete(id);
    this.active = [...active];
    this.failedReads = 0;
    this.connection = this.active.some((id) => this.offline(id))
      ? "offline"
      : undefined;
    return this.subscriptions();
  }
  olderRead(read: string, messages: Message[]) {
    this.merge(messages, this.endRead(read));
  }
  readFailed(read: string) {
    this.reads.delete(read);
    this.failedReads++;
    this.connection = this.failedReads >= 3 ? "offline" : "reconnecting";
  }
  accepted(receipt: {
    submissionId: string;
    messageId: string;
    text: string;
    createdAt: string;
  }): StoreEffect[] {
    if (!this.messages.some((m) => m.id === receipt.messageId)) {
      this.unplaced.add(receipt.messageId);
      this.place([
        {
          id: receipt.messageId,
          role: "user",
          text: receipt.text,
          status: "completed",
          createdAt: receipt.createdAt,
          sequence: this.nextSequence(),
        },
      ]);
    }
    this.touch(receipt.messageId, receipt.submissionId);
    if (!this.active.includes(receipt.submissionId))
      this.active = [...this.active, receipt.submissionId];
    return [
      { type: "subscribe", submissionId: receipt.submissionId },
      { type: "refresh", reason: "accepted" },
    ];
  }
  /** A run this client did not send, such as a device-recovery continuation. */
  followed(submissionId: string): StoreEffect[] {
    this.runSigns++;
    for (const read of this.reads.values()) read.submissions.add(submissionId);
    if (!this.active.includes(submissionId))
      this.active = [...this.active, submissionId];
    return [
      { type: "subscribe", submissionId },
      { type: "refresh", reason: "followed" },
    ];
  }
  streamOpened(submissionId: string) {
    this.streams.set(submissionId, undefined);
  }
  streamUpdated(submissionId: string, now: string, snapshot: StreamSnapshot) {
    const id = snapshot.messageId;
    if (!id || this.isDeleted(id)) return;
    this.rememberReplies([[submissionId, id]]);
    this.streams.set(submissionId, id);
    const prior = this.messages.find((m) => m.id === id);
    if (!prior) this.unplaced.add(id);
    const message: Message = {
      ...prior,
      id,
      role: "assistant",
      text: snapshot.text,
      parts: streamedParts(prior?.parts ?? [], snapshot.parts),
      status: snapshot.finished
        ? snapshot.error
          ? "failed"
          : snapshot.status
        : "streaming",
      createdAt: prior ? prior.createdAt : now,
      sequence: prior?.sequence ?? this.nextSequence(),
      replyError: replyErrorNotice(snapshot.error) ? snapshot.error : prior?.replyError,
    };
    this.messages = prior
      ? this.messages.map((m) => (m.id === id ? message : m))
      : [...this.messages, message];
    this.touch(id, submissionId);
    if (snapshot.finished && terminal(message.status)) {
      this.active = this.active.filter((run) => run !== submissionId);
      for (const read of this.reads.values()) read.finished.add(submissionId);
    }
    // Received data proves this subscription is connected, even if a parallel
    // history read failed. Keep warnings for other replies still awaiting recovery.
    const waiting = this.active.filter(
      (run) => this.brokenCount(run) > 0 && !this.streams.get(run),
    );
    this.connection = waiting.some((run) => this.offline(run))
      ? "offline"
      : waiting.length
        ? "reconnecting"
        : undefined;
  }
  streamEnded(submissionId: string, outcome: StreamOutcome): StoreEffect[] {
    const owned = this.streams.get(submissionId);
    this.streams.delete(submissionId);
    if (owned) {
      this.messages = this.messages.map((m) =>
        m.id === owned && m.status === "streaming"
          ? { ...m, status: "reconnecting" }
          : m,
      );
      this.touch(owned, submissionId);
    }
    if (outcome === "finished") {
      this.broken.delete(submissionId);
      return [{ type: "refresh", reason: "stream-finished" }];
    }
    if (outcome === "broken") {
      this.broken.set(submissionId, (this.broken.get(submissionId) ?? 0) + 1);
      this.connection = this.offline(submissionId) ? "offline" : "reconnecting";
      return [{ type: "refresh", reason: "stream-broken" }];
    }
    return [];
  }
  /** The person asked to try again: counts reset and every active run is followed. */
  reconnect(): StoreEffect[] {
    this.broken.clear();
    this.failedReads = 0;
    this.connection = "reconnecting";
    return [{ type: "refresh", reason: "reconnect" }];
  }

  /** Streams of this submission that broke since its last finish or reconnect. */
  brokenCount(submissionId: string) {
    return this.broken.get(submissionId) ?? 0;
  }
  private offline(submissionId: string) {
    return this.brokenCount(submissionId) >= 5;
  }
  private subscriptions(): StoreEffect[] {
    return this.active
      .filter((id) => !this.streams.has(id) && !this.offline(id))
      .sort()
      .map((submissionId) => ({ type: "subscribe", submissionId }));
  }
  private endRead(read: string): Read {
    const changed = this.reads.get(read);
    this.reads.delete(read);
    return (
      changed ?? {
        messages: new Set(),
        submissions: new Set(),
        finished: new Set(),
      }
    );
  }
  private touch(messageId: string, submissionId: string) {
    this.runSigns++;
    for (const read of this.reads.values()) {
      read.messages.add(messageId);
      read.submissions.add(submissionId);
    }
  }
  private nextSequence() {
    return Math.max(0, ...this.messages.map((m) => m.sequence)) + 1;
  }
  private rememberReplies(ids: [string, string][]) {
    const added = ids.filter(([submission, message]) => message && this.replyIds.get(submission) !== message);
    if (added.length) this.replyIds = new Map([...this.replyIds, ...added]);
    for (const [submission, message] of added) this.writers.set(message, submission);
  }
  /** A read replaces a message unless a stream owns it or something changed it after the read started. */
  private merge(incoming: Message[], changed: Read) {
    const owned = new Set(this.streams.values());
    const byId = new Map(this.messages.map((m) => [m.id, m]));
    const added: Message[] = [];
    for (const message of incoming) {
      if (this.isDeleted(message.id)) continue;
      this.unplaced.delete(message.id);
      const current = byId.get(message.id);
      if (!current) {
        added.push(message);
        continue;
      }
      const next =
        owned.has(message.id) || changed.messages.has(message.id) ||
          (needsMessageHydration(message) && hasMessageContent(current))
          ? {
              ...current,
              sequence: message.sequence,
              usage: message.usage ?? current.usage,
              trace: message.trace ?? current.trace,
              clientMessageId: current.clientMessageId ?? message.clientMessageId,
            }
          : current.clientMessageId && current.clientMessageId !== message.clientMessageId ? { ...message, clientMessageId: current.clientMessageId } : message;
      byId.set(
        message.id,
        JSON.stringify(current) === JSON.stringify(next) ? current : next,
      );
    }
    this.messages = this.messages.map((m) => byId.get(m.id)!);
    this.place(added);
  }
  private place(messages: Message[]) {
    // A stable sort keeps first-seen order among equal sequences.
    this.messages = [...this.messages, ...messages].sort(
      (a, b) => a.sequence - b.sequence,
    );
  }
}
