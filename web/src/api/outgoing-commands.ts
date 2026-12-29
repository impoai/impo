import { t } from "../i18n/runtime";
import { Outbox, commandBytes, isPendingCommand, type PendingCommand, type StorageLike } from "./outbox";
import type { Message, Receipt, GroupMessageReceipt } from "./types";
import { newDelivery, reduceDelivery, canRetryDelivery, matchesDelivery, type OutgoingDelivery } from "./outgoing-delivery";
import { canCapture, nextToSend, reduceQueue, type QueueEntry } from "./outgoing-queue";
import { ApiError } from "./client";
import { releaseOutgoingUploads } from "./download-cache";
import { driveFileUnavailable, messageDriveFile, withoutDriveFile } from "../drive-chat";
import { messageVoice, voiceHeld, VoiceNotReady, voiceUnsaved } from "../voice-message";
import { voiceRecordings } from "../voice-recordings";
import { forgetSentFile } from "../sent-files";
export interface OutgoingCommand { command: PendingCommand; delivery: OutgoingDelivery; reason?: string }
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
const queueEntry = ({ delivery }: OutgoingCommand): QueueEntry =>
  ({ clientId: delivery.clientId, phase: delivery.phase, retryable: delivery.retryable });
const recoveryMessage = () => t("outgoingCommands.someSavedMessagesCouldnT");
const reasonOf = (error: unknown) =>
  (error instanceof Error ? error.message : typeof error === "string" ? error : "").trim() || undefined;
export const waitsForAuthorization = (row: OutgoingCommand) =>
  row.command.awaitingAuthorization === true && row.delivery.phase === "preparing" && row.delivery.attempt === 0;

function restored(command: PendingCommand, delivery: OutgoingDelivery) {
  if (!command.voice && waitsForAuthorization({ command, delivery })) return delivery;
  return reduceDelivery(delivery, { type: "restored", scope: delivery.scope, clientId: delivery.clientId })!;
}

function admissionFailure(error: unknown) {
  if (error instanceof VoiceNotReady) return { code: voiceHeld, retryable: true };
  if (error instanceof ApiError && error.status === 404 && error.code === driveFileUnavailable)
    return { code: driveFileUnavailable, retryable: false };
  if (error instanceof ApiError && error.status >= 400 && error.status < 500 &&
      ![401, 408, 425, 429].includes(error.status) && !error.retryable) {
    return { code: error.code, retryable: false };
  }
  return { code: "admission_unconfirmed", retryable: true };
}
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
const memoryOnly = ({ delivery }: OutgoingCommand) => delivery.failureCode === voiceUnsaved;
const draining = new WeakSet<OutgoingCommands>();
export async function drainOutgoing(commands: OutgoingCommands, sendable: () => OutgoingCommand | undefined,
  send: (row: OutgoingCommand) => Promise<void>) {
  if (draining.has(commands)) return;
  draining.add(commands);
  try {
    for (let row = sendable(); row; row = sendable()) {
      await send(row);
      if (commands.next() === row) break;
    }
  } finally {
    draining.delete(commands);
  }
}
export class OutgoingCommands {
  private rows: OutgoingCommand[] = [];
  private listeners = new Set<() => void>();
  private flights = new Map<string, Promise<AdmissionReceipt>>();
  private readonly key: string;
  private opaque: unknown[] = [];
  private deliveryUnreadable = false;
  private outboxUnreadable = false;
  departures = 0;
  constructor(readonly outbox: Outbox, readonly scope: string, private storage: StorageLike, private signal?: AbortSignal) {
    this.key = outbox.key.replace("impo:outbox:", "impo:delivery:");
    signal?.addEventListener("abort", () => {
      if (admittedRows.get(storage)?.get(this.key)?.signal === signal) admittedRows.get(storage)?.delete(this.key);
    }, { once: true });
    this.reload();
  }
  getRecovery = () => this.deliveryUnreadable || this.outboxUnreadable || this.opaque.length > 0 ? recoveryMessage() : undefined;
  next = () => {
    const clientId = nextToSend(this.rows.map(queueEntry));
    return clientId === null ? undefined : this.rows.find((row) => row.delivery.clientId === clientId);
  };
  reload = () => {
    this.signal?.throwIfAborted();
    this.deliveryUnreadable = false; this.outboxUnreadable = false; this.opaque = [];
    let saved: unknown[] = [];
    try {
      const value: unknown = JSON.parse(this.storage.getItem(this.key) || "[]");
      if (!Array.isArray(value)) throw new Error(recoveryMessage());
      saved = value;
    } catch { this.deliveryUnreadable = true; }
    const rows: OutgoingCommand[] = [];
    for (const value of saved) {
      try {
        if (!validRow(value) || !(value.delivery.scope === this.scope || value.delivery.scope.startsWith(this.outbox.account + ":") &&
          value.command.receipt && "taskId" in value.command.receipt && value.command.receipt.taskId === this.outbox.conversation)) throw new Error(recoveryMessage());
        const receipt = value.command.receipt;
        const admitted = receipt ? reduceDelivery(value.delivery, { type: "receiptAccepted", scope: value.delivery.scope, clientId: value.delivery.clientId,
          receiptKey: "submissionId" in receipt ? receipt.submissionId : receipt.messageId, serverMessageId: receipt.messageId })! : value.delivery;
        const delivery = restored(value.command, admitted);
        rows.push({ command: frozenSnapshot(value.command), delivery,
          ...(delivery.phase === "failed" && typeof value.reason === "string" ? { reason: value.reason } : {}) });
      } catch { this.opaque.push(value); }
    }
    let commands: PendingCommand[] = [];
    try { commands = this.outbox.list(); }
    catch { this.outboxUnreadable = true; }
    for (const pending of commands) {
      if (!pending.replacesFileRefusal) continue;
      const replaced = rows.findIndex((row) => row.delivery.clientId === pending.replacesFileRefusal && row.delivery.failureCode === driveFileUnavailable);
      if (replaced >= 0) rows.splice(replaced, 1);
    }
    for (const pending of commands) {
      if (rows.some((row) => row.delivery.clientId === pending.body.clientMessageId)) continue;
      try {
        const clientId = String(pending.body.clientMessageId);
        const delivery = newDelivery(this.scope, clientId, String(pending.body.text || ""));
        rows.push({ command: frozenSnapshot(pending), delivery: reduceDelivery(delivery,
          { type: "restored", scope: this.scope, clientId })! });
      } catch { this.outboxUnreadable = true; }
    }
    const remembered = admittedRows.get(this.storage)?.get(this.key);
    const current = [...this.rows.filter((row) => this.flights.has(row.delivery.clientId) || memoryOnly(row) || !!this.getRecovery()).map((row) => this.flights.has(row.delivery.clientId) ? row :
      { ...row, delivery: restored(row.command, row.delivery) }),
      ...(remembered?.signal === this.signal && !this.signal?.aborted ? remembered?.rows.filter((row) => row.delivery.phase === "accepted") ?? [] : [])];
    this.rows = rows;
    for (const row of current) {
      const index = this.rows.findIndex((value) => value.delivery.clientId === row.delivery.clientId);
      this.rows = index < 0 ? [...this.rows, row] : this.rows.map((value, at) => at === index ? row : value);
    }
    const settled = commands.filter((pending) => this.rows.some((row) => row.delivery.clientId === pending.body.clientMessageId &&
      row.delivery.phase === "accepted" && row.command.receipt));
    if (settled.length) this.saveAdmission(this.rows, settled);
    this.listeners.forEach((listener) => listener());
  };
  private persist(rows: OutgoingCommand[]) {
    if (this.deliveryUnreadable) return false;
    this.storage.setItem(this.key, JSON.stringify([...this.opaque, ...rows.filter((row) => !memoryOnly(row))]));
    return true;
  }
  private acknowledge(commands: readonly PendingCommand[]) {
    for (const command of commands) {
      try {
        if (!this.outbox.acknowledge(command)) continue;
        const bytes = commandBytes(command);
        if (bytes.length) void releaseOutgoingUploads(this.outbox.account, bytes).catch(() => {});
      } catch { this.outboxUnreadable = true; }
    }
  }
  get = () => this.rows;
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private publish(rows: OutgoingCommand[]) {
    this.persist(rows);
    this.rows = rows;
    admittedRows.get(this.storage)?.set(this.key, { signal: this.signal, rows });
    this.listeners.forEach((listener) => listener());
  }
  private saveAdmission(rows: OutgoingCommand[], acknowledged: readonly PendingCommand[] = []) {
    this.rows = rows;
    const memory = admittedRows.get(this.storage) ?? new Map();
    memory.set(this.key, { signal: this.signal, rows });
    admittedRows.set(this.storage, memory);
    try {
      if (this.persist(rows)) this.acknowledge(acknowledged);
    } catch {}
    this.listeners.forEach((listener) => listener());
  }
  capture(input: PendingCommand, consume: () => void = () => {}) {
    this.signal?.throwIfAborted();
    if (this.getRecovery()) throw new Error(recoveryMessage());
    const command = frozenSnapshot(input);
    const row = { command, delivery: newDelivery(this.scope, String(command.body.clientMessageId), String(command.body.text || "")) };
    const entries = this.rows.map(queueEntry);
    if (reduceQueue(entries, { type: "capture", clientId: row.delivery.clientId }).refused)
      throw new Error(t(canCapture(entries) ? "outgoingCommands.thisMessageCannotBeSent" : "outbox.tooManyUnsentMessages"));
    const previous = this.rows;
    this.outbox.save(command);
    try { this.publish([...previous.filter((value) => !(value.delivery.phase === "accepted" && value.command.receipt && "taskId" in value.command.receipt)), row]); consume(); }
    catch (error) {
      this.acknowledge([command]);
      this.publish(previous);
      throw error;
    }
    return row;
  }
  keepVoice(input: PendingCommand, sends: boolean, consume: () => void) {
    this.signal?.throwIfAborted();
    let reason: string | undefined;
    if (sends) {
      try { return this.capture(input, consume); }
      catch (error) { reason = reasonOf(error); }
    }
    const command = frozenSnapshot(input);
    const delivery: OutgoingDelivery = { ...newDelivery(this.scope, String(command.body.clientMessageId), String(command.body.text || "")),
      phase: "failed", failureCode: voiceHeld, retryable: true };
    let row: OutgoingCommand = { command, delivery, ...(reason ? { reason } : {}) };
    if (!this.store(command, () => [...this.rows, row])) {
      row = { command, delivery: { ...delivery, failureCode: voiceUnsaved } };
      this.show([...this.rows, row]);
    }
    consume();
    return row;
  }
  private store(command: PendingCommand, rows: () => OutgoingCommand[]): boolean {
    if (this.getRecovery()) return false;
    try {
      this.outbox.save(command);
      this.publish(rows());
      return true;
    } catch {
      try { this.outbox.acknowledge(command); } catch {}
      return false;
    }
  }
  leave() {
    if (this.signal?.aborted) return;
    this.departures++;
    for (const { command, delivery } of this.rows) if (command.voice) this.setAside(delivery.clientId, voiceHeld);
  }
  adopt(row: OutgoingCommand) {
    this.signal?.throwIfAborted();
    if (!row.command.receipt || !("taskId" in row.command.receipt) || !row.command.receipt.taskId ||
      !this.scope.endsWith(`:${row.command.receipt.taskId}`) || !row.delivery.scope.startsWith(this.outbox.account + ":")) throw new Error(t("outgoingCommands.conversationReceiptDoesNotMatch"));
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
      const drive = messageDriveFile(row.command.parts);
      const complete = (!row.delivery.text || !!found.text) && (!row.command.voice || !!messageVoice(found.parts)) && (!drive || messageDriveFile(found.parts)?.itemId === drive.itemId) &&
        fileIds.every((id) => found.parts?.some((part) => part.type === "data-instant-file" && (part.data as { fileId?: string })?.fileId === id));
      if (row.delivery.phase === "accepted" && complete && !this.deliveryUnreadable) { changed = true; return []; }
      if (row.delivery.serverMessageId === found.id) return [row];
      changed = true;
      return [{ ...row, delivery: reduceDelivery(row.delivery, { type: "messageObserved", scope: row.delivery.scope,
        clientId: row.delivery.clientId, messageId: found.id, role: found.role, messageClientId: found.clientMessageId })! }];
    });
    if (changed) {
      const removed = this.rows.filter((row) => !rows.includes(row) && row.delivery.phase === "accepted" && !rows.some((value) => value.delivery.clientId === row.delivery.clientId));
      this.publish(rows); this.acknowledge(removed.map((row) => row.command));
    }
  }
  dismiss(clientId: string) {
    const row = this.rows.find((value) => value.delivery.clientId === clientId);
    if (!row || row.delivery.phase !== "failed" || this.getRecovery()) return;
    const rows = this.rows.filter((value) => value !== row);
    if (memoryOnly(row)) this.show(rows);
    else this.publish(rows);
    this.acknowledge([row.command]);
    if (!row.command.voice) return;
    voiceRecordings.forget(row.command.voice.id);
    forgetSentFile(this.outbox.account, row.command.voice.id);
  }
  retry(clientId: string) {
    this.signal?.throwIfAborted();
    const row = this.rows.find((value) => value.delivery.clientId === clientId);
    if (!row || !canRetryDelivery(row.delivery)) return false;
    if (memoryOnly(row)) return this.store(row.command, () => this.requeued(row));
    this.publish(this.requeued(row));
    return true;
  }
  setAside(clientId: string, code: string) {
    const row = this.rows.find((value) => value.delivery.clientId === clientId);
    if (!row || row.delivery.phase !== "preparing" || this.flights.has(clientId)) return;
    const failed = this.rows.map((value) => value === row ? { command: row.command, delivery: reduceDelivery(row.delivery,
      { type: "attemptFailed", scope: row.delivery.scope, clientId, attempt: row.delivery.attempt, code, retryable: true })! } : value);
    try { this.publish(failed); }
    catch { this.show(failed); }
  }
  private show(rows: OutgoingCommand[]) {
    this.rows = rows;
    this.listeners.forEach((listener) => listener());
  }
  private requeued(row: OutgoingCommand) {
    const clientId = row.delivery.clientId;
    const queued: OutgoingCommand = { command: row.command, delivery: { ...row.delivery, phase: "preparing", failureCode: null, retryable: false } };
    return reduceQueue(this.rows.map(queueEntry), { type: "retry", clientId }).entries.map((entry) =>
      entry.clientId === clientId ? queued : this.rows.find((value) => value.delivery.clientId === entry.clientId)!);
  }
  restoreOwnerAccess() {
    const rows = this.rows.map((row) => row.delivery.phase === "failed" && row.delivery.failureCode === "owner_unavailable"
      ? { ...row, delivery: { ...row.delivery, retryable: true } }
      : row);
    if (rows.some((row, index) => row !== this.rows[index])) this.publish(rows);
  }
  replaceFileRefusal(clientId: string, id: string, createdAt: string, awaitingAuthorization = false) {
    this.signal?.throwIfAborted();
    const row = this.rows.find((value) => value.delivery.clientId === clientId);
    if (!row || row.delivery.phase !== "failed" || row.delivery.failureCode !== driveFileUnavailable || this.getRecovery()) return;
    const command = frozenSnapshot({ ...withoutDriveFile(row.command, id, createdAt),
      ...(awaitingAuthorization ? { awaitingAuthorization: true } : {}) });
    this.outbox.replace(row.command, command);
    try {
      this.publish([...this.rows.filter((value) => value !== row), { command, delivery: newDelivery(this.scope, id, row.delivery.text) }]);
    } catch (error) {
      this.outbox.replace(command, row.command);
      throw error;
    }
    if (row.command.pendingUploads?.length) void releaseOutgoingUploads(this.outbox.account, row.command.pendingUploads).catch(() => {});
    return command;
  }
  dispatch(clientId: string, transport: (command: PendingCommand) => Promise<AdmissionReceipt>): Promise<AdmissionReceipt> {
    if (this.signal?.aborted) return Promise.reject(this.signal.reason);
    const running = this.flights.get(clientId);
    if (running) return running;
    let row = this.rows.find((value) => value.delivery.clientId === clientId);
    if (!row) return Promise.reject(new Error(t("outgoingCommands.thisMessageNoLongerAvailable")));
    if (row.delivery.phase === "accepted" && row.command.receipt) {
      this.saveAdmission(this.rows, [row.command]);
      return Promise.resolve(row.command.receipt);
    }
    if (canRetryDelivery(row.delivery)) {
      try { this.publish(this.requeued(row)); }
      catch (error) { return Promise.reject(error); }
      row = this.rows.find((value) => value.delivery.clientId === clientId)!;
    }
    if (row.delivery.phase !== "preparing" || this.next() !== row) return Promise.reject(new Error(t("outgoingCommands.thisMessageCannotBeSent")));
    const delivery = reduceDelivery(row.delivery, { type: "attemptStarted", scope: row.delivery.scope, clientId, attempt: row.delivery.attempt + 1 })!;
    const startedRows = this.rows.map((value) => value === row ? { command: row.command, delivery } : value);
    try { this.publish(startedRows); }
    catch (error) {
      this.rows = startedRows.map((value) => value.delivery.clientId === clientId ? { ...value,
        delivery: reduceDelivery(value.delivery, { type: "attemptFailed", scope: delivery.scope, clientId,
          attempt: delivery.attempt, code: "storage", retryable: true })!, reason: reasonOf(error) } : value);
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
      this.saveAdmission(acceptedRows, [row.command]);
      if (row.command.voice) voiceRecordings.forget(row.command.voice.id);
      return receipt;
    }).catch((error) => {
      if (this.signal?.aborted) throw error;
      const current = this.rows.find((value) => value.delivery.clientId === clientId);
      if (current?.delivery.phase === "accepted" && current.command.receipt) return current.command.receipt;
      if (current) {
        const failure = admissionFailure(error);
        const failed = this.rows.map((value) => value === current ? { ...current,
          delivery: reduceDelivery(current.delivery, { type: "attemptFailed", scope: delivery.scope, clientId,
            attempt: delivery.attempt, ...failure })!, reason: failure.code === driveFileUnavailable ? undefined : reasonOf(error) } : value);
        try { this.publish(failed); }
        catch {
          this.rows = failed;
          this.listeners.forEach((listener) => listener());
        }
      }
      throw error;
    }).finally(() => { this.flights.delete(clientId); });
    this.flights.set(clientId, request);
    return request;
  }
}
