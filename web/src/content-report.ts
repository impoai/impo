import { t } from "./i18n/runtime";
import type { ImpoClient } from "./api/client";
import type { Message } from "./api/types";

export const reportReasons = ["harassment", "illegal", "spam", "other"] as const;
export type ReportReason = (typeof reportReasons)[number];
export const reportNoteLimit = 1000;

const serverMessageId = /^[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}$/i;

export function reportReasonLabel(reason: ReportReason): string {
  switch (reason) {
    case "harassment": return t("report.harassment");
    case "illegal": return t("report.illegal");
    case "spam": return t("report.spam");
    case "other": return t("report.other");
  }
}

export function reportNote(text: string): string {
  if (text.length <= reportNoteLimit) return text;
  const cut = text.slice(0, reportNoteLimit);
  return /[\uD800-\uDBFF]$/.test(cut) ? cut.slice(0, -1) : cut;
}

export function reportBody(reason: ReportReason, note: string, messageId?: string) {
  const trimmed = note.replaceAll("\0", "").trim();
  return { reason, ...(trimmed ? { note: reportNote(trimmed) } : {}), ...(messageId ? { messageId } : {}) };
}

export function reportableMessage(message: Pick<Message, "id" | "role" | "sequence" | "status"> & { placeholder?: true; unplaced?: true; replyOpen?: boolean },
  fromSomeoneElse: boolean): boolean {
  if (message.placeholder || message.unplaced || message.replyOpen || message.sequence <= 0 || !serverMessageId.test(message.id)) return false;
  if (message.role === "assistant") return message.status === "completed";
  return message.role === "user" && fromSomeoneElse;
}

export async function sendReport(api: ImpoClient, owner: string | undefined, reason: ReportReason, note: string,
  messageId?: string, signal?: AbortSignal): Promise<{ id: string; createdAt: string }> {
  const client = owner === api.owner ? api : api.forOwner(owner);
  try {
    const { report } = await client.mutate<{ report: { id: string; createdAt: string } }>(
      "/reports", reportBody(reason, note, messageId), "POST", signal);
    return report;
  } finally {
    if (client !== api) client.close();
  }
}
