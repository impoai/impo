import { Outbox, isPendingCommand, type PendingCommand, type StorageLike } from "./outbox";
import type { Message, Receipt, GroupMessageReceipt } from "./types";
import { newDelivery, reduceDelivery, canRetryDelivery, matchesDelivery, type OutgoingDelivery } from "./outgoing-delivery";
export interface OutgoingCommand { command: PendingCommand; delivery: OutgoingDelivery }
export type AdmissionReceipt = Receipt | GroupMessageReceipt;
const admittedRows = new WeakMap<StorageLike, Map<string, { signal?: AbortSignal; rows: OutgoingCommand[] }>>();
function frozenSnapshot<T>(value: T): T {
  const result = JSON.parse(JSON.stringify(value)) as T;
  const freeze = (item: unknown) => {
    if (!item || typeof item !== "object") return;
    for (const child of Object.values(item)) freeze(child);
    Object.freeze(item);
  };
  freeze(result);
  return result;
}
const recoveryMessage = "Some saved messages couldn't be read. The original data is kept. You can still read available history. Reload saved messages before sending a new message.";
function validReceipt(value: unknown): value is AdmissionReceipt {
  if (!value || typeof value !== "object") return false;
  const receipt = value as Partial<AdmissionReceipt> & { submissionId?: unknown; sequence?: unknown; text?: unknown; taskId?: unknown };
  return typeof receipt.messageId === "string" && !!receipt.messageId.trim() &&
    (typeof receipt.submissionId === "string" && !!receipt.submissionId.trim() || Number.isInteger(receipt.sequence) && Number(receipt.sequence) > 0 && typeof receipt.text === "string") &&
    (receipt.taskId === undefined || typeof receipt.taskId === "string" && !!receipt.taskId.trim());
}
function validRow(value: unknown): value is OutgoingCommand {
  if (!value || typeof value !== "object") return false;
  const row = value as OutgoingCommand, state = row.delivery;
  return isPendingCommand(row.command) && !!state && typeof state.scope === "string" && typeof state.text === "string" &&
    state.clientId === row.command.body.clientMessageId && ["preparing", "sending", "failed", "accepted"].includes(state.phase) &&
    Number.isInteger(state.attempt) && state.attempt >= 0 && typeof state.retryable === "boolean" &&
    [state.receiptKey, state.serverMessageId, state.failureCode].every((field) => field === undefined || field === null || typeof field === "string") &&
    (row.command.receipt === undefined || validReceipt(row.command.receipt)) && (state.phase !== "accepted" || validReceipt(row.command.receipt));
}
export class OutgoingCommands {
  private rows: OutgoingCommand[] = [];
  private listeners = new Set<() => void>();
  private flights = new Map<string, Promise<AdmissionReceipt>>();
  private readonly key: string;
  private opaque: unknown[] = [];
  private deliveryUnreadable = false;
  private outboxUnreadable = false;
  private pendingCommand: PendingCommand | null = null;
  constructor(readonly outbox: Outbox, readonly scope: string, private storage: StorageLike, private signal?: AbortSignal) {
    this.key = outbox.key.replace("impo:outbox:", "impo:delivery:");
    signal?.addEventListener("abort", () => {
      if (admittedRows.get(storage)?.get(this.key)?.signal === signal) admittedRows.get(storage)?.delete(this.key);
    }, { once: true });
    this.reload();
  }
  getRecovery = () => this.deliveryUnreadable || this.outboxUnreadable || this.opaque.length > 0 ? recoveryMessage : undefined;
  pending = () => this.pendingCommand;
  reload = () => {
    this.signal?.throwIfAborted();
    this.deliveryUnreadable = false; this.outboxUnreadable = false; this.opaque = [];
    let saved: unknown[] = [];
    try {
      const value: unknown = JSON.parse(this.storage.getItem(this.key) || "[]");
      if (!Array.isArray(value)) throw new Error(recoveryMessage);
      saved = value;
    } catch { this.deliveryUnreadable = true; }
    const rows: OutgoingCommand[] = [];
    for (const value of saved) {
      try {
        if (!validRow(value) || !(value.delivery.scope === this.scope || value.delivery.scope.startsWith(this.outbox.account + ":") &&
          value.command.receipt && "taskId" in value.command.receipt && value.command.receipt.taskId === this.outbox.conversation)) throw new Error(recoveryMessage);
        const receipt = value.command.receipt;
        const admitted = receipt ? reduceDelivery(value.delivery, { type: "receiptAccepted", scope: value.delivery.scope, clientId: value.delivery.clientId,
          receiptKey: "submissionId" in receipt ? receipt.submissionId : receipt.messageId, serverMessageId: receipt.messageId })! : value.delivery;
        rows.push({ command: frozenSnapshot(value.command), delivery: reduceDelivery(admitted,
          { type: "restored", scope: value.delivery.scope, clientId: value.delivery.clientId })! });
      } catch { this.opaque.push(value); }
    }
    try { this.pendingCommand = this.outbox.read(); }
    catch { this.pendingCommand = null; this.outboxUnreadable = true; }
    const pending = this.pendingCommand;
    if (pending && !rows.some((row) => row.delivery.clientId === pending.body.clientMessageId)) {
      try {
        rows.push({ command: frozenSnapshot(pending), delivery: reduceDelivery(newDelivery(this.scope, String(pending.body.clientMessageId), String(pending.body.text || "")),
          { type: "restored", scope: this.scope, clientId: String(pending.body.clientMessageId) })! });
      } catch { this.outboxUnreadable = true; }
    }
    const remembered = admittedRows.get(this.storage)?.get(this.key);
    const current = [...this.rows.filter((row) => this.flights.has(row.delivery.clientId) || !!this.getRecovery()).map((row) => this.flights.has(row.delivery.clientId) ? row :
      { ...row, delivery: reduceDelivery(row.delivery, { type: "restored", scope: row.delivery.scope, clientId: row.delivery.clientId })! }),
      ...(remembered?.signal === this.signal && !this.signal?.aborted ? remembered?.rows.filter((row) => row.delivery.phase === "accepted") ?? [] : [])];
    this.rows = rows;
    for (const row of current) this.rows = [...this.rows.filter((value) => value.delivery.clientId !== row.delivery.clientId), row];
    if (pending && this.rows.some((row) => row.delivery.clientId === pending.body.clientMessageId && row.delivery.phase === "accepted" && row.command.receipt))
      this.saveAdmission(this.rows, pending);
    this.listeners.forEach((listener) => listener());
  };
  private persist(rows: OutgoingCommand[]) {
    if (this.deliveryUnreadable) return false;
    this.storage.setItem(this.key, JSON.stringify([...this.opaque, ...rows]));
    return true;
  }
  private acknowledge(command: PendingCommand) {
    try {
      if (this.outbox.acknowledge(command) && this.pendingCommand?.body.clientMessageId === command.body.clientMessageId) this.pendingCommand = null;
    } catch { this.outboxUnreadable = true; }
  }
  get = () => this.rows;
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private publish(rows: OutgoingCommand[]) {
    this.persist(rows);
    this.rows = rows;
    admittedRows.get(this.storage)?.set(this.key, { signal: this.signal, rows });
    this.listeners.forEach((listener) => listener());
  }
  private saveAdmission(rows: OutgoingCommand[], acknowledged?: PendingCommand) {
    this.rows = rows;
    const memory = admittedRows.get(this.storage) ?? new Map();
    memory.set(this.key, { signal: this.signal, rows });
    admittedRows.set(this.storage, memory);
    try {
      if (this.persist(rows) && acknowledged) this.acknowledge(acknowledged);
    } catch {}
    this.listeners.forEach((listener) => listener());
  }
  capture(input: PendingCommand, consume: () => void = () => {}) {
    this.signal?.throwIfAborted();
    if (this.getRecovery()) throw new Error(recoveryMessage);
    const command = frozenSnapshot(input);
    const row = { command, delivery: newDelivery(this.scope, String(command.body.clientMessageId), String(command.body.text || "")) };
    const previous = this.rows;
    this.outbox.save(command);
    this.pendingCommand = command;
    try { this.publish([...previous.filter((value) => !(value.delivery.phase === "accepted" && value.command.receipt && "taskId" in value.command.receipt)), row]); consume(); }
    catch (error) {
      this.acknowledge(command);
      this.publish(previous);
      throw error;
    }
    return row;
  }
  adopt(row: OutgoingCommand) {
    this.signal?.throwIfAborted();
    if (!row.command.receipt || !("taskId" in row.command.receipt) || !row.command.receipt.taskId ||
      !this.scope.endsWith(`:${row.command.receipt.taskId}`) || !row.delivery.scope.startsWith(this.outbox.account + ":")) throw new Error("Conversation receipt does not match this page.");
    this.saveAdmission([...this.rows.filter((current) => current.delivery.clientId !== row.delivery.clientId),
      { ...row, command: frozenSnapshot(row.command) }]);
  }
  observe(messages: Message[]) {
    let changed = false;
    const rows = this.rows.flatMap((row): OutgoingCommand[] => {
      const found = messages.find((message) => message.author?.self !== false && matchesDelivery(row.delivery,
        { scope: row.delivery.scope, id: message.id, role: message.role, clientId: message.clientMessageId }));
      if (!found) return [row];
      const fileIds = row.command.parts?.filter((part) => part.type === "data-instant-file").map((part) => (part.data as { fileId?: string })?.fileId) ?? [];
      const complete = (!row.delivery.text || !!found.text) && fileIds.every((id) => found.parts?.some((part) => part.type === "data-instant-file" && (part.data as { fileId?: string })?.fileId === id));
      if (row.delivery.phase === "accepted" && complete && !this.deliveryUnreadable) { changed = true; return []; }
      if (row.delivery.serverMessageId === found.id) return [row];
      changed = true;
      return [{ ...row, delivery: reduceDelivery(row.delivery, { type: "messageObserved", scope: row.delivery.scope,
        clientId: row.delivery.clientId, messageId: found.id, role: found.role, messageClientId: found.clientMessageId })! }];
    });
    if (changed) {
      const removed = this.rows.filter((row) => !rows.includes(row) && row.delivery.phase === "accepted" && !rows.some((value) => value.delivery.clientId === row.delivery.clientId));
      this.publish(rows); removed.forEach((row) => this.acknowledge(row.command));
    }
  }
  dismiss(clientId: string) {
    const row = this.rows.find((value) => value.delivery.clientId === clientId);
    if (!row || row.delivery.phase !== "failed" || this.getRecovery()) return;
    this.publish(this.rows.filter((value) => value !== row));
    this.acknowledge(row.command);
  }
  dispatch(clientId: string, transport: (command: PendingCommand) => Promise<AdmissionReceipt>): Promise<AdmissionReceipt> {
    if (this.signal?.aborted) return Promise.reject(this.signal.reason);
    const running = this.flights.get(clientId);
    if (running) return running;
    const row = this.rows.find((value) => value.delivery.clientId === clientId);
    if (!row) return Promise.reject(new Error("This message is no longer available."));
    if (row.delivery.phase === "accepted" && row.command.receipt) {
      this.saveAdmission(this.rows, row.command);
      return Promise.resolve(row.command.receipt);
    }
    if (row.delivery.phase !== "preparing" && !canRetryDelivery(row.delivery)) return Promise.reject(new Error("This message cannot be sent again."));
    const delivery = reduceDelivery(row.delivery, { type: "attemptStarted", scope: row.delivery.scope, clientId, attempt: row.delivery.attempt + 1 })!;
    const startedRows = this.rows.map((value) => value === row ? { ...row, delivery } : value);
    try { this.publish(startedRows); }
    catch (error) {
      this.rows = startedRows.map((value) => value.delivery.clientId === clientId ? { ...value,
        delivery: reduceDelivery(value.delivery, { type: "attemptFailed", scope: delivery.scope, clientId,
          attempt: delivery.attempt, code: "storage", retryable: true })! } : value);
      this.listeners.forEach((listener) => listener());
      return Promise.reject(error);
    }
    const request = Promise.resolve().then(() => transport(row.command)).then((receipt) => {
      this.signal?.throwIfAborted();
      const current = this.rows.find((value) => value.delivery.clientId === clientId);
      if (!current) return receipt;
      const accepted = { command: frozenSnapshot({ ...current.command, receipt }), delivery: reduceDelivery(current.delivery,
        { type: "receiptAccepted", scope: delivery.scope, clientId, attempt: delivery.attempt,
          receiptKey: "submissionId" in receipt ? receipt.submissionId : receipt.messageId, serverMessageId: receipt.messageId })! };
      const acceptedRows = this.rows.map((value) => value === current ? accepted : value);
      this.saveAdmission(acceptedRows, row.command);
      return receipt;
    }).catch((error) => {
      if (this.signal?.aborted) throw error;
      const current = this.rows.find((value) => value.delivery.clientId === clientId);
      if (current?.delivery.phase === "accepted" && current.command.receipt) return current.command.receipt;
      if (current) this.publish(this.rows.map((value) => value === current ? { ...current,
        delivery: reduceDelivery(current.delivery, { type: "attemptFailed", scope: delivery.scope, clientId,
          attempt: delivery.attempt, code: "admission_unconfirmed", retryable: true })! } : value));
      throw error;
    }).finally(() => { this.flights.delete(clientId); });
    this.flights.set(clientId, request);
    return request;
  }
}
