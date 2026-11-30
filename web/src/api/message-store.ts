import {
  hasMessageContent,
  terminal,
  type ActiveSubmission,
  type Message,
  type Part,
} from "./types";
import type { StreamState } from "./stream";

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
const historyOnly = new Set(["data-impo-gadget", "data-impo-call"]);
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
  connection?: "reconnecting" | "offline";
  /** Open streams by submission, with the message each one writes once known. */
  private streams = new Map<string, string | undefined>();
  private broken = new Map<string, number>();
  private failedReads = 0;
  private reads = new Map<string, Read>();

  get working() {
    return this.active.length > 0;
  }
  /** The next forward read starts below the oldest reply still to recover. */
  syncAfter(latestSequence: number) {
    const open = this.messages.filter(toRecover).map((m) => m.sequence - 1);
    return Math.min(latestSequence, ...open);
  }
  restored(messages: Message[]) {
    const shown = new Set(this.messages.map((m) => m.id));
    this.place(messages.filter((m) => !shown.has(m.id)));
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
    const active = new Set(
      activeSubmissions
        .filter((run) => !terminal(run.status))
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
    if (!this.messages.some((m) => m.id === receipt.messageId))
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
    if (!id) return;
    this.streams.set(submissionId, id);
    const prior = this.messages.find((m) => m.id === id);
    const kept = (prior?.parts ?? []).filter((p) => historyOnly.has(p.type));
    const parts: Part[] = [...snapshot.parts, ...kept];
    const message: Message = {
      id,
      role: "assistant",
      text: snapshot.text,
      parts,
      status: snapshot.finished
        ? snapshot.error
          ? "failed"
          : snapshot.status
        : "streaming",
      createdAt: prior ? prior.createdAt : now,
      sequence: prior?.sequence ?? this.nextSequence(),
      replyError: snapshot.error === "content_policy_violation" ? snapshot.error : prior?.replyError,
      // Usage is history metadata; text snapshots never remove it.
      usage: prior?.usage,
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
    for (const read of this.reads.values()) {
      read.messages.add(messageId);
      read.submissions.add(submissionId);
    }
  }
  private nextSequence() {
    return Math.max(0, ...this.messages.map((m) => m.sequence)) + 1;
  }
  /** A read replaces a message unless a stream owns it or something changed it after the read started. */
  private merge(incoming: Message[], changed: Read) {
    const owned = new Set(this.streams.values());
    const byId = new Map(this.messages.map((m) => [m.id, m]));
    const added: Message[] = [];
    for (const message of incoming) {
      const current = byId.get(message.id);
      if (!current) {
        added.push(message);
        continue;
      }
      const next =
        owned.has(message.id) || changed.messages.has(message.id)
          ? {
              ...current,
              sequence: message.sequence,
              usage: message.usage ?? current.usage,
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
