import { t } from "./i18n/runtime";
import type { OutgoingDelivery } from "./api/outgoing-delivery";
import { driveFileUnavailable } from "./drive-chat";
import { voiceHeld, voiceUnsaved } from "./voice-message";
import { voiceRecordings } from "./voice-recordings";

export type DeliveryPresentation = "indicator" | "failed" | "none";

export const deliveryPresentation = (delivery: Pick<OutgoingDelivery, "phase"> | undefined): DeliveryPresentation =>
  delivery?.phase === "preparing" || delivery?.phase === "sending" ? "indicator" : delivery?.phase === "failed" ? "failed" : "none";

export const marksFailure = (rows: readonly { delivery: Pick<OutgoingDelivery, "clientId" | "phase"> }[], clientId: string): boolean =>
  rows.some((row) => row.delivery.clientId === clientId && deliveryPresentation(row.delivery) === "failed");

export const mayHaveArrived = ({ delivery }: { delivery: Pick<OutgoingDelivery, "retryable" | "serverMessageId" | "failureCode" | "attempt"> }): boolean =>
  !!delivery.serverMessageId || delivery.retryable &&
    !((delivery.failureCode === voiceHeld || delivery.failureCode === voiceUnsaved) && delivery.attempt <= 1);

export function failureReason(row: { reason?: string; command?: { voice?: { id: string } }; delivery: Pick<OutgoingDelivery, "failureCode"> }): string {
  if (row.command?.voice && voiceRecordings.unsaved(row.command.voice.id)) return t("voiceMessage.saveBeforeClosing");
  switch (row.delivery.failureCode) {
    case "empty_transcript": return t("outgoingMessages.noSpeechDetected");
    case "local_upload_missing": return t("outgoingMessages.fileNoLongerOnDevice");
    case driveFileUnavailable: return t("driveWriting.fileGone");
    default: return row.reason ?? t("outgoingMessages.notSent");
  }
}

export const startsReply = (path: string): boolean =>
  path !== "/family/main-chat/messages" && path !== "/family/main-chat/voice-messages";
