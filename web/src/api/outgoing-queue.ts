import type { DeliveryPhase } from "./outgoing-delivery";

export const unconfirmedLimit = 50;

export interface QueueEntry {
  clientId: string;
  phase: DeliveryPhase;
  retryable?: boolean;
}

export type QueueAction =
  | { type: "capture"; clientId: string }
  | { type: "start"; clientId: string }
  | { type: "fail"; clientId: string; retryable?: boolean }
  | { type: "accept"; clientId: string }
  | { type: "retry"; clientId: string }
  | { type: "dismiss"; clientId: string }
  | { type: "restore" };

export const queueActions = ["capture", "start", "fail", "accept", "retry", "dismiss", "restore"] as const;

export const unconfirmedCount = (entries: readonly QueueEntry[]) =>
  entries.filter((entry) => entry.phase !== "accepted").length;

export const canCapture = (entries: readonly QueueEntry[], limit = unconfirmedLimit) =>
  unconfirmedCount(entries) < limit;

export function nextToSend(entries: readonly QueueEntry[]): string | null {
  if (entries.some((entry) => entry.phase === "sending")) return null;
  return entries.find((entry) => entry.phase === "preparing")?.clientId ?? null;
}

export function reduceQueue(entries: readonly QueueEntry[], action: QueueAction, limit = unconfirmedLimit): { entries: QueueEntry[]; refused: boolean } {
  if (!queueActions.includes(action.type)) throw new Error(`Unknown queue action: ${(action as { type: string }).type}`);
  const same = { entries: [...entries], refused: false };
  if (action.type === "restore")
    return { entries: entries.map((entry) => entry.phase === "preparing" || entry.phase === "sending"
      ? { ...entry, phase: "failed", retryable: true } : entry), refused: false };
  const index = entries.findIndex((entry) => entry.clientId === action.clientId);
  const entry = index < 0 ? undefined : entries[index];
  const replaced = (next: QueueEntry) => ({ entries: entries.map((value, at) => at === index ? next : value), refused: false });
  switch (action.type) {
    case "capture":
      return entry || !canCapture(entries, limit)
        ? { ...same, refused: true }
        : { entries: [...entries, { clientId: action.clientId, phase: "preparing" }], refused: false };
    case "start":
      return entry && nextToSend(entries) === entry.clientId ? replaced({ clientId: entry.clientId, phase: "sending" }) : same;
    case "fail":
      return entry?.phase === "sending" ? replaced({ clientId: entry.clientId, phase: "failed", retryable: action.retryable ?? true }) : same;
    case "accept":
      return entry && (entry.phase === "sending" || entry.phase === "failed") ? replaced({ clientId: entry.clientId, phase: "accepted" }) : same;
    case "retry":
      return entry?.phase === "failed" && entry.retryable === true
        ? { entries: [...entries.filter((_, at) => at !== index), { clientId: entry.clientId, phase: "preparing" }], refused: false }
        : same;
    case "dismiss":
      return entry?.phase === "failed" ? { entries: entries.filter((_, at) => at !== index), refused: false } : same;
  }
}
