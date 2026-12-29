import { interfaceTime, t } from "./i18n/runtime";
import { record, terminal, type Message } from "./api/types";
import { taskResultLink } from "./api/task-result";
import { browserCards } from "./api/browser";
import { deliveredImages } from "./delivered-images";
import { replyActivity } from "./reply-activity";

// Gadget conversation history parts (contracts/gadget-conversation.md).
export type GadgetOrigin =
  | { origin: "voice" }
  | { origin: "event"; name: string; label: string }
  | {
      origin: "live_session";
      startedAt: string;
      endedAt: string;
      transcript: { who: "person" | "gadget"; text: string }[];
    }
  | { origin: "spoken" };

/** The origin a gadget message carries; unknown or malformed origins render as ordinary messages. */
export function gadgetOrigin(message: Message): GadgetOrigin | undefined {
  const data = record(
    message.parts?.find((part) => part.type === "data-impo-gadget")?.data,
  );
  if (!data) return undefined;
  if (message.role === "assistant")
    return data.origin === "spoken" ? { origin: "spoken" } : undefined;
  if (message.role !== "user") return undefined;
  if (data.origin === "voice") return { origin: "voice" };
  if (
    data.origin === "event" &&
    typeof data.name === "string" &&
    typeof data.label === "string"
  )
    return { origin: "event", name: data.name, label: data.label };
  if (
    data.origin === "live_session" &&
    typeof data.startedAt === "string" &&
    typeof data.endedAt === "string" &&
    Array.isArray(data.transcript)
  )
    return {
      origin: "live_session",
      startedAt: data.startedAt,
      endedAt: data.endedAt,
      transcript: data.transcript.flatMap((line) => {
        const value = record(line);
        return value &&
          (value.who === "person" || value.who === "gadget") &&
          typeof value.text === "string"
          ? [{ who: value.who, text: value.text }]
          : [];
      }),
    };
  return undefined;
}

/** Whole minutes of a Live session, at least one. */
export function liveMinutes(startedAt: string, endedAt: string): number {
  const ms = Date.parse(endedAt) - Date.parse(startedAt);
  return Number.isFinite(ms) ? Math.max(1, Math.round(ms / 60000)) : 1;
}

export const liveLabel = (startedAt: string, endedAt: string) =>
  t("gadgetConversation.liveDuration", { minutes: liveMinutes(startedAt, endedAt) });

/** The gadget's name in captions; `your gadget` when the gadget is not known. */
export const gadgetDisplayName = (name?: string) =>
  name?.trim() || t("chatMentions.yourGadget");

/** Replies in a gadget conversation are labelled with the gadget, the one talking. */
export const gadgetLabel = (name?: string) => {
  const text = gadgetDisplayName(name);
  return text.charAt(0).toUpperCase() + text.slice(1);
};

/** Local 24-hour time of an event row. */
export const eventTime = (date: Date) =>
  interfaceTime(date, { hour: "2-digit", minute: "2-digit", hourCycle: "h23" });

export const eventAccessibleLabel = (
  name: string | undefined,
  label: string,
  time: string,
) => t("gadgetConversation.eventTitle", { name: gadgetLabel(name), label, when: time ? "timed" : "untimed", time: time ?? "" });

export function voiceCaption(name?: string): string {
  const gadget = name?.trim();
  return gadget ? t("gadgetConversation.saidValue", { value: gadget }) : t("gadgetConversation.saidToYourGadget");
}

export const spokenCaption = () => t("gadgetConversation.spokenAloud");

export const transcriptLine = (
  line: { who: "person" | "gadget"; text: string },
  name?: string,
) => t("common.nameAndText", { name: line.who === "person" ? t("settings.you") : gadgetLabel(name), text: line.text });

/**
 * A finished reply with nothing to show: the gadget chose to stay quiet.
 * Running, failed and stopped replies keep their row and status.
 */
export function quietReply(message: Message): boolean {
  if (message.role !== "assistant" || message.status !== "completed" || message.body === "unavailable")
    return false;
  return !replyContent(message);
}

export function startsQuietRun(message: Message): boolean {
  const origin = message.role === "user" ? gadgetOrigin(message)?.origin : undefined;
  return origin === "event" || origin === "live_session";
}

export const unstartedReply = (message: Message): boolean =>
  message.role === "assistant" &&
  !terminal(message.status) &&
  message.status !== "reconnecting" &&
  replyActivity({ ...message, text: message.text.trim() }) === t("conversationHistory.thinking") &&
  !replyContent(message);

export function replyContent(message: Message): boolean {
  if (message.text.trim() || taskResultLink(message)) return true;
  const parts = message.parts ?? [];
  return (
    parts.some(
      (part) =>
        (part.type === "text" &&
          typeof part.text === "string" &&
          !!part.text.trim()) ||
        part.type === "data-instant-file" ||
        part.type === "data-impo-products" ||
        (part.type === "dynamic-tool" &&
          record(part.output)?.kind === "client_action"),
    ) ||
    deliveredImages(message).length > 0 ||
    browserCards(parts).length > 0
  );
}
