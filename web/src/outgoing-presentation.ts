import type { OutgoingDelivery } from "./api/outgoing-delivery";

export type DeliveryPresentation = "indicator" | "line" | "none";

export const deliveryPresentation = (delivery: Pick<OutgoingDelivery, "phase"> | undefined): DeliveryPresentation =>
  delivery?.phase === "preparing" || delivery?.phase === "sending" ? "indicator" : delivery?.phase === "failed" ? "line" : "none";

export const startsReply = (path: string): boolean => path !== "/family/main-chat/messages";

export const replyAwaited = (working: boolean, local: ReadonlyArray<{ delivery: Pick<OutgoingDelivery, "phase">; command: { path: string } }>): boolean =>
  working || local.some((row) => deliveryPresentation(row.delivery) === "indicator" && startsReply(row.command.path));
