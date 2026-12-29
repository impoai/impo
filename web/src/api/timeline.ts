import { terminal, type Message } from "./types";
import { taskResultLink } from "./task-result";

export type TimelinePhase = "sending" | "sent" | "failed";

export interface TimelineSend<Local> {
  clientId: string;
  phase: TimelinePhase;
  wantsReply: boolean;
  local: Local;
  serverMessageId?: string;
  sequence?: number;
  submissionId?: string;
  replyMessageId?: string;
  shownAt?: string;
}

export interface TimelineRow {
  message: Message;
  placed: boolean;
  submissionId?: string;
  quiet?: boolean;
}

export interface TimelineEntry<Local> {
  readonly key: string;
  readonly kind: "message" | "reply";
  readonly server?: Message;
  readonly sequence?: number;
  readonly local?: Local;
  readonly clientId?: string;
  readonly phase?: TimelinePhase;
  readonly submissionId?: string;
  readonly open: boolean;
  readonly shownAt?: string;
}

export interface TimelineRules {
  listed(message: Message): boolean;
  clientId(message: Message): string | undefined;
}

export const replyKey = (clientId: string) => `reply:${clientId}`;

const sameMessage = (a: Message, b: Message) => {
  const keys = new Set([...Object.keys(a), ...Object.keys(b)]) as Set<keyof Message>;
  for (const key of keys) if (a[key] !== b[key]) return false;
  return true;
};

export function forwardCopy(old: Message, next: Message, listed: (message: Message) => boolean): Message {
  if (next.role !== "assistant") {
    const kept = {
      clientMessageId: next.clientMessageId ?? old.clientMessageId,
      text: next.text || old.text,
      parts: next.parts?.length ? next.parts : old.parts,
      sticker: next.sticker ?? old.sticker,
    };
    if (kept.clientMessageId === next.clientMessageId && kept.text === next.text && kept.parts === next.parts && kept.sticker === next.sticker) return next;
    const merged = { ...next, ...kept };
    return sameMessage(merged, old) ? old : merged;
  }
  if (terminal(next.status)) return next.status !== "completed" || listed(next) || !listed(old) ? next : old;
  if (terminal(old.status)) return old;
  return next.text.length >= old.text.length ? next : old;
}

export class ChatTimeline<Local> {
  private list: TimelineEntry<Local>[] = [];
  private shown: readonly TimelineEntry<Local>[] = [];
  private changed = false;
  private active = new Set<string>();
  private gone = new Set<string>();
  private positions = new Map<string, number>();
  private stale = false;
  private servers = new Map<string, string>();
  private aliases = new Map<string, string>();
  private waiting = new Set<string>();
  private asked = new Set<string>();
  private quiet = new Set<string>();

  constructor(private rules: TimelineRules) {}

  get entries(): readonly TimelineEntry<Local>[] {
    if (this.changed) {
      this.shown = this.list.slice();
      this.changed = false;
    }
    return this.shown;
  }

  shows(entry: TimelineEntry<Local>): boolean {
    return (!!entry.server && this.rules.listed(entry.server)) || (entry.kind === "message" && entry.local !== undefined);
  }

  send(send: TimelineSend<Local>) {
    let found = this.own(send.clientId);
    if (found === undefined && send.serverMessageId !== undefined) {
      const key = this.servers.get(send.serverMessageId);
      const index = key === undefined ? undefined : this.index(key);
      if (key !== undefined && index !== undefined && this.list[index].kind === "message" && this.list[index].clientId === undefined) {
        this.aliases.set(send.clientId, key);
        found = index;
      }
    }
    if (found !== undefined && this.list[found].phase === "failed" && send.phase === "sending" &&
        !this.list[found].server && this.list[found].sequence === undefined) found = this.toEnd(found);
    if (found === undefined) {
      if (send.serverMessageId !== undefined && this.gone.has(send.serverMessageId)) return;
      if (this.index(send.clientId) !== undefined) return;
      const position = send.sequence === undefined ? this.list.length : this.place(send.sequence);
      this.insert({ key: send.clientId, kind: "message", open: false, shownAt: send.shownAt, sequence: send.sequence }, position);
      found = position;
    }
    const entry = this.list[found];
    this.set(found, {
      clientId: send.clientId,
      local: send.local,
      phase: entry.server ? "sent" : entry.phase === "sent" ? "sent" : send.phase,
      shownAt: entry.shownAt ?? send.shownAt,
      submissionId: send.submissionId ?? entry.submissionId,
      sequence: entry.sequence ?? send.sequence,
    });
    const id = send.serverMessageId;
    if (id !== undefined && !entry.server && !this.servers.has(id) && !this.gone.has(id)) this.servers.set(id, entry.key);
    this.slot(found, send);
  }

  rows(rows: readonly TimelineRow[]) {
    let ordered = rows;
    for (let index = 1; index < rows.length; index++) {
      if (rows[index - 1].message.sequence <= rows[index].message.sequence) continue;
      ordered = [...rows].sort((a, b) => a.message.sequence - b.message.sequence);
      break;
    }
    const fresh: TimelineRow[] = [];
    for (const row of ordered) {
      if (this.gone.has(row.message.id)) continue;
      const index = this.find(row);
      if (index === undefined) fresh.push(row);
      else this.update(index, row);
    }
    for (const row of fresh) {
      const index = this.find(row);
      if (index === undefined) this.add(row);
      else this.update(index, row);
    }
  }

  runs(active: Iterable<string>) {
    const next = new Set(active);
    if (next.size === this.active.size && [...next].every((id) => this.active.has(id))) return;
    this.active = next;
    for (let index = 0; index < this.list.length; index++)
      if (this.list[index].kind === "reply" && !this.list[index].open) this.refresh(index);
  }

  settle() {
    const removed = new Set<string>();
    for (let index = 0; index < this.list.length; index++) {
      const entry = this.list[index];
      if (entry.kind !== "reply" || !entry.open) continue;
      if (entry.submissionId !== undefined && this.active.has(entry.submissionId)) continue;
      if (this.shows(entry)) this.set(index, { open: false });
      else removed.add(entry.key);
    }
    this.drop(removed);
  }

  delivered(clientId: string) {
    const index = this.own(clientId);
    if (index === undefined || !this.list[index].server) return;
    this.set(index, { local: undefined, phase: "sent" });
  }

  discard(clientId: string): boolean {
    const index = this.own(clientId);
    if (index === undefined || this.list[index].server) return false;
    const removed = new Set([this.list[index].key]);
    const slot = this.unusedSlot(index, clientId);
    if (slot !== undefined) removed.add(this.list[slot].key);
    this.drop(removed);
    return true;
  }

  remove(ids: Iterable<string>) {
    const removed = new Set<string>();
    for (const id of ids) {
      this.gone.add(id);
      const key = this.servers.get(id);
      const index = key === undefined ? undefined : this.index(key);
      if (key === undefined || index === undefined) continue;
      removed.add(key);
      const entry = this.list[index];
      const slot = entry.kind === "message" && entry.clientId !== undefined ? this.unusedSlot(index, entry.clientId) : undefined;
      if (slot !== undefined) removed.add(this.list[slot].key);
    }
    this.drop(removed);
  }

  reset() {
    if (this.list.length) this.changed = true;
    this.list = [];
    this.active = new Set();
    this.gone = new Set();
    this.positions = new Map();
    this.stale = false;
    this.servers = new Map();
    this.aliases = new Map();
    this.waiting = new Set();
    this.asked = new Set();
    this.quiet = new Set();
  }

  private slot(index: number, send: TimelineSend<Local>) {
    if (!send.wantsReply || send.phase !== "sent") return;
    const next = index + 1;
    const question = this.list[index];
    if (!this.asked.has(question.key)) {
      this.asked.add(question.key);
      const after = this.list[next];
      if (after && after.kind === "reply" && after.clientId === undefined && this.answers(after, question, send.submissionId)) {
        this.set(next, { clientId: send.clientId });
      } else {
        const key = replyKey(send.clientId);
        if (this.index(key) !== undefined) return;
        this.insert({ key, kind: "reply", clientId: send.clientId, open: true, shownAt: send.shownAt }, next);
        this.waiting.add(key);
      }
    }
    const reply = this.list[next];
    if (!reply || reply.kind !== "reply" || reply.clientId !== send.clientId) return;
    if (reply.submissionId === undefined && send.submissionId !== undefined) this.set(next, { submissionId: send.submissionId });
    const id = send.replyMessageId;
    if (id !== undefined && !reply.server && !this.servers.has(id) && !this.gone.has(id)) this.servers.set(id, reply.key);
    this.refresh(next);
  }

  private answers(reply: TimelineEntry<Local>, question: TimelineEntry<Local>, run: string | undefined) {
    if (reply.server && taskResultLink(reply.server)) return false;
    if (run !== undefined && reply.submissionId === run) return true;
    if (question.sequence === undefined || reply.sequence === undefined) return false;
    return reply.sequence === question.sequence + 1;
  }

  private unusedSlot(index: number, clientId: string) {
    const next = this.list[index + 1];
    return next && next.kind === "reply" && next.clientId === clientId && !next.server && next.submissionId === undefined ? index + 1 : undefined;
  }

  private find(row: TimelineRow) {
    const message = row.message;
    const known = this.servers.get(message.id);
    const direct = known === undefined ? undefined : this.index(known);
    if (direct !== undefined) return direct;
    if (taskResultLink(message)) return undefined;
    if (message.role !== "assistant") {
      const client = this.rules.clientId(message);
      const index = client === undefined ? undefined : this.own(client);
      return index === undefined || this.list[index].server ? undefined : index;
    }
    for (const key of this.waiting) {
      const index = this.index(key);
      if (index === undefined || this.list[index].server) continue;
      if (row.submissionId !== undefined && this.list[index].submissionId === row.submissionId) return index;
      if (!row.placed || index === 0) continue;
      const question = this.list[index - 1];
      if (question.kind === "message" && question.clientId === this.list[index].clientId &&
          question.sequence !== undefined && question.sequence + 1 === message.sequence) return index;
    }
    return undefined;
  }

  private update(index: number, row: TimelineRow) {
    const entry = this.list[index];
    if (entry.server === row.message && (!row.placed || entry.sequence !== undefined) &&
        (row.submissionId === undefined || row.submissionId === entry.submissionId)) return;
    this.set(index, {
      server: entry.server ? forwardCopy(entry.server, row.message, this.rules.listed) : row.message,
      sequence: row.placed && entry.sequence === undefined ? row.message.sequence : entry.sequence,
      submissionId: entry.kind === "reply" && row.submissionId !== undefined ? row.submissionId : entry.submissionId,
      phase: entry.kind === "message" && entry.clientId !== undefined ? "sent" : entry.phase,
    });
    if (entry.kind === "message" && row.quiet) this.quiet.add(entry.key);
    this.servers.set(row.message.id, entry.key);
    this.waiting.delete(entry.key);
    this.refresh(index);
  }

  private add(row: TimelineRow) {
    const message = row.message;
    const reply = message.role === "assistant";
    const running = reply && !terminal(message.status) && row.submissionId !== undefined && this.active.has(row.submissionId);
    if (!this.rules.listed(message) && !(running && !this.answersQuiet(row))) return;
    const question = reply ? this.asker(row.submissionId) : undefined;
    const asked = question === undefined ? undefined : this.list[question];
    const client = reply ? undefined : this.rules.clientId(message);
    const key = asked?.clientId !== undefined ? replyKey(asked.clientId)
      : client !== undefined && this.index(client) === undefined ? client : message.id;
    if (this.index(key) !== undefined) return;
    const sequence = row.placed ? message.sequence : undefined;
    const entry: TimelineEntry<Local> = {
      key, kind: reply ? "reply" : "message", server: message, sequence,
      submissionId: reply ? row.submissionId : undefined, open: running, shownAt: message.createdAt,
    };
    if (question !== undefined && asked?.clientId !== undefined) {
      this.asked.add(asked.key);
      this.insert({ ...entry, clientId: asked.clientId }, question + 1);
    } else this.insert(entry, this.place(sequence));
    if (!reply && row.quiet) this.quiet.add(key);
    this.servers.set(message.id, key);
  }

  private asker(run: string | undefined) {
    if (run === undefined) return undefined;
    const index = this.list.findIndex((entry) =>
      entry.kind === "message" && entry.clientId !== undefined && entry.submissionId === run && !this.asked.has(entry.key));
    return index < 0 ? undefined : index;
  }

  private answersQuiet(row: TimelineRow) {
    if (!row.placed) return false;
    const asked = row.message.sequence - 1;
    return this.list.some((entry) => entry.kind === "message" && entry.sequence === asked && this.quiet.has(entry.key));
  }

  private place(sequence: number | undefined) {
    let position = this.list.length;
    while (position > 0) {
      const known = this.list[position - 1].sequence;
      if (known !== undefined && (sequence === undefined || known <= sequence)) break;
      position--;
    }
    while (position < this.list.length) {
      const entry = this.list[position];
      const unplacedSend = entry.kind === "message" && entry.clientId !== undefined;
      if (entry.sequence !== undefined || unplacedSend || !(sequence === undefined || entry.clientId !== undefined)) break;
      position++;
    }
    return position;
  }

  private refresh(index: number) {
    const entry = this.list[index];
    if (entry.kind !== "reply") return;
    if (entry.server && terminal(entry.server.status) && this.rules.listed(entry.server)) this.set(index, { open: false });
    else if (entry.submissionId !== undefined && this.active.has(entry.submissionId)) this.set(index, { open: true });
  }

  private own(clientId: string) {
    const index = this.index(this.aliases.get(clientId) ?? clientId);
    return index !== undefined && this.list[index].kind === "message" ? index : undefined;
  }

  private index(key: string) {
    if (this.stale) {
      this.positions = new Map(this.list.map((entry, index) => [entry.key, index]));
      this.stale = false;
    }
    return this.positions.get(key);
  }

  private set(index: number, patch: Partial<TimelineEntry<Local>>) {
    const entry = this.list[index];
    for (const key of Object.keys(patch) as (keyof TimelineEntry<Local>)[]) {
      if (entry[key] === patch[key]) continue;
      this.list[index] = { ...entry, ...patch };
      this.changed = true;
      return;
    }
  }

  private insert(entry: TimelineEntry<Local>, position: number) {
    if (position === this.list.length && !this.stale) this.positions.set(entry.key, position);
    else this.stale = true;
    this.list.splice(position, 0, entry);
    this.changed = true;
  }

  private toEnd(index: number) {
    if (index === this.list.length - 1) return index;
    const [entry] = this.list.splice(index, 1);
    this.list.push(entry);
    this.stale = true;
    this.changed = true;
    return this.list.length - 1;
  }

  private drop(keys: ReadonlySet<string>) {
    if (!keys.size) return;
    this.list = this.list.filter((entry) => !keys.has(entry.key));
    for (const [id, key] of this.servers) if (keys.has(key)) this.servers.delete(id);
    for (const [id, key] of this.aliases) if (keys.has(key)) this.aliases.delete(id);
    for (const key of keys) {
      this.waiting.delete(key);
      this.asked.delete(key);
      this.quiet.delete(key);
    }
    this.stale = true;
    this.changed = true;
  }
}
