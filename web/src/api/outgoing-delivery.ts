export type DeliveryPhase = "preparing" | "sending" | "failed" | "accepted";
export interface OutgoingDelivery {
  scope: string;
  clientId: string;
  text: string;
  phase: DeliveryPhase;
  attempt: number;
  receiptKey: string | null;
  serverMessageId: string | null;
  failureCode: string | null;
  retryable: boolean;
}
export interface DeliveryMessage {
  scope: string;
  id: string;
  role: string;
  clientId?: string | null;
  receiptKey?: string | null;
}
export interface DeliveryEvent {
  type: "attemptStarted" | "attemptFailed" | "receiptAccepted" | "messageObserved" | "restored" | "dismissed";
  scope: string;
  clientId: string;
  attempt?: number;
  code?: string;
  retryable?: boolean;
  receiptKey?: string;
  serverMessageId?: string;
  messageId?: string;
  role?: string;
  messageClientId?: string;
  messageReceiptKey?: string;
}
export const newDelivery = (scope: string, clientId: string, text: string): OutgoingDelivery => ({
  scope, clientId, text, phase: "preparing", attempt: 0,
  receiptKey: null, serverMessageId: null, failureCode: null, retryable: false,
});
export const canRetryDelivery = (state: OutgoingDelivery) => state.phase === "failed" && state.retryable;
export function matchesDelivery(state: OutgoingDelivery, message: DeliveryMessage) {
  return message.scope === state.scope && message.role === "user" && (
    message.clientId === state.clientId ||
    (!!state.serverMessageId && message.id === state.serverMessageId) ||
    (!!state.receiptKey && message.receiptKey === state.receiptKey)
  );
}
export function reduceDelivery(state: OutgoingDelivery | null, event: DeliveryEvent): OutgoingDelivery | null {
  if (!["attemptStarted", "attemptFailed", "receiptAccepted", "messageObserved", "restored", "dismissed"].includes(event.type))
    throw new Error(`Unknown delivery event: ${event.type}`);
  if (!state || event.scope !== state.scope || event.clientId !== state.clientId) return state;
  switch (event.type) {
    case "attemptStarted":
      return (state.phase === "preparing" || canRetryDelivery(state)) && event.attempt! > state.attempt
        ? { ...state, phase: "sending", attempt: event.attempt!, failureCode: null, retryable: false } : state;
    case "attemptFailed":
      return state.phase !== "accepted" && event.attempt === state.attempt
        ? { ...state, phase: "failed", failureCode: event.code!, retryable: event.retryable === true } : state;
    case "receiptAccepted":
      return state.phase === "accepted" ? state : { ...state, phase: "accepted", receiptKey: event.receiptKey!,
        serverMessageId: event.serverMessageId ?? state.serverMessageId, failureCode: null, retryable: false };
    case "messageObserved":
      return matchesDelivery(state, { scope: event.scope, id: event.messageId!, role: event.role!,
        clientId: event.messageClientId, receiptKey: event.messageReceiptKey })
        ? { ...state, serverMessageId: event.messageId! } : state;
    case "restored":
      return state.phase === "preparing" || state.phase === "sending"
        ? { ...state, phase: "failed", failureCode: "unconfirmed", retryable: true } : state;
    case "dismissed": return state.phase === "failed" ? null : state;
  }
}
export function projectDelivery(activeScope: string, outgoing: OutgoingDelivery | null, canonical: DeliveryMessage[]) {
  const rows = canonical.filter((message) => message.scope === activeScope);
  const visible = outgoing?.scope === activeScope ? outgoing : null;
  const matched = visible && rows.find((message) => matchesDelivery(visible, message));
  const localVisible = !!visible && !matched;
  return { localVisible, matchedServerId: matched ? matched.id : null,
    visibleUserRows: rows.filter((message) => message.role === "user").length + Number(localVisible),
    attachedPhase: visible?.phase ?? null };
}
