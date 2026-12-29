import { callSession } from "./call-session";
import { syncFileIds, type SyncMessage } from "./api/message-sync-types";
import { hasMessageContent, record, terminal, type Message } from "./api/types";
import { matchesDelivery } from "./api/outgoing-delivery";
import type { OutgoingCommand } from "./api/outgoing-commands";
import { deliveredFileNames, deliveredImages, hasVideoFile } from "./delivered-images";
import { messageDate } from "./message-time";
import { splitQuotedDraft } from "./quoted-draft";
import { t } from "./i18n/runtime";

const kinds = ["text", "image", "video", "voice", "sticker", "file", "call", "failed", "stopped", "other"] as const;
type MessageKind = (typeof kinds)[number];

interface Preview {
  id: string;
  kind: MessageKind;
  text: string;
  addressedTo?: "agent";
  createdAt: string;
}

export interface LastMessage extends Preview {
  seq: number;
  sender: { kind: "person" | "agent" | "system"; id?: string; name: string };
}

export interface OwnSpaceMessage extends Preview {
  seq?: number;
}

export interface SpaceMessageLook {
  lastMessage?: LastMessage | null;
  pending?: OwnSpaceMessage;
  accepted?: OwnSpaceMessage;
}

function decodePreview(value: unknown): Preview | undefined {
  const data = record(value);
  if (!data || typeof data.id !== "string" || !data.id || typeof data.kind !== "string" ||
      typeof data.text !== "string" || typeof data.createdAt !== "string" || !messageDate(data.createdAt)) return;
  const kind = kinds.find((known) => known === data.kind) ?? "other";
  return {
    id: data.id, kind, text: kind === "other" ? "" : data.text, createdAt: data.createdAt,
    ...(data.addressedTo === "agent" ? { addressedTo: data.addressedTo } : {}),
  };
}

const sequence = (value: unknown): value is number =>
  typeof value === "number" && Number.isSafeInteger(value) && value > 0;

export function decodeLastMessage(value: unknown): LastMessage | null | undefined {
  if (value === null) return null;
  const data = record(value);
  const preview = decodePreview(value);
  const sender = record(data?.sender);
  if (!preview || !sequence(data?.seq) || !sender || typeof sender.name !== "string" ||
      (sender.kind !== "person" && sender.kind !== "agent" && sender.kind !== "system")) return;
  return { ...preview, seq: data.seq, sender: {
    kind: sender.kind, name: sender.name, ...(typeof sender.id === "string" && sender.id ? { id: sender.id } : {}),
  } };
}

function decodeOwnMessage(value: unknown): OwnSpaceMessage | undefined {
  const preview = decodePreview(value);
  const seq = record(value)?.seq;
  return preview && { ...preview, ...(sequence(seq) ? { seq } : {}) };
}

export function decodeSpaceMessageLook(value: unknown): SpaceMessageLook {
  const data = record(value);
  const lastMessage = decodeLastMessage(data?.lastMessage);
  const pending = decodeOwnMessage(data?.pending);
  const accepted = decodeOwnMessage(data?.accepted);
  return {
    ...(lastMessage === undefined ? {} : { lastMessage }),
    ...(pending ? { pending } : {}),
    ...(accepted ? { accepted } : {}),
  };
}

function newer(candidate: OwnSpaceMessage, previous?: OwnSpaceMessage | null): boolean {
  if (!previous) return true;
  if (candidate.id === previous.id) return false;
  if (candidate.seq !== undefined && previous.seq !== undefined) return candidate.seq > previous.seq;
  return Date.parse(candidate.createdAt) > Date.parse(previous.createdAt);
}

export function withServerLastMessage(look: SpaceMessageLook, lastMessage: LastMessage | null): SpaceMessageLook {
  const { accepted, ...rest } = look;
  return { ...rest, lastMessage, ...(accepted && newer(accepted, lastMessage) ? { accepted } : {}) };
}

function plain(text: string, person = true): string {
  const body = person ? splitQuotedDraft(text).body : text;
  return Array.from((body.trim() ? body : text)
    .replace(/^[ \t]*(?:>[ \t]?)+/gm, "")
    .replace(/!?\[([^\]\n]*)\]\([^\n)]*\)/g, "$1")
    .replace(/^[ \t]*(?:#{1,6}|[-+*]|\d+[.)])\s+/gm, "")
    .replace(/(\*\*|__|~~|`+)([^\n]*?)\1/g, "$2")
    .replace(/([*_])([^\n]+?)\1/g, "$2")
    .trim().replace(/\s+/g, " ")).slice(0, 160).join("");
}

export function projectSyncedMessage(message: SyncMessage, viewer: string, agent: string, person: string, personal: boolean): LastMessage | undefined {
  if (message.role === "system" || !terminal(message.status) || !messageDate(message.createdAt)) return;
  const words = plain(message.text, message.role === "user");
  const files = syncFileIds(message).size > 0;
  const kind = callSession(message) ? "call" : message.sticker ? "sticker" :
    message.spoken && (words || files) ? "voice" : words ? "text" :
      files ? hasVideoFile(message) ? "video" : deliveredImages(message).length ? "image" : "file" :
        hasMessageContent(message) ? "other" : message.role !== "assistant" ? undefined :
          message.status === "failed" ? "failed" : message.status === "cancelled" ? "stopped" : message.status !== "completed" ? "other" : undefined;
  if (!kind) return;
  const text = kind === "text" || kind === "voice" ? words : kind === "file" ? fileNames(message) : "";
  const author = message.author;
  const sender: LastMessage["sender"] = message.role === "assistant" ? { kind: "agent", name: agent } :
    author ? { kind: "person", name: author.name, id: author.userId ?? (author.self ? viewer : undefined) } :
      message.role === "user" && personal ? { kind: "person", name: person, id: viewer } :
        { kind: "system", name: t("common.system") };
  return { id: message.id, seq: message.sequence, kind, text, sender, createdAt: message.createdAt, addressedTo: message.addressedTo };
}

function outgoingMessage(row: OutgoingCommand, message: Message | undefined): OwnSpaceMessage | undefined {
  const { command, delivery } = row;
  const receipt = command.receipt;
  const seq = message?.sequence ?? (receipt && "sequence" in receipt ? receipt.sequence : undefined);
  const text = plain(message?.text || receipt?.text || delivery.text);
  const kind = command.body.sticker ? "sticker" : message?.spoken ? "voice" : text ? "text" :
    hasVideoFile({ parts: command.parts }) ? "video" : deliveredImages({ parts: command.parts }).length ? "image" :
      command.voice ? "voice" : command.parts?.length ? "file" : "other";
  if (!messageDate(command.createdAt)) return;
  return {
    id: message?.id ?? receipt?.messageId ?? delivery.serverMessageId ?? delivery.clientId,
    kind, text: kind === "text" || kind === "voice" ? text : kind === "file" ? fileNames({ parts: message?.parts ?? command.parts }) : "",
    createdAt: message?.createdAt || command.createdAt,
    ...(sequence(seq) ? { seq } : {}),
    ...(command.body.addressedTo === "agent" ? { addressedTo: "agent" } : {}),
  };
}

export function withOwnSpaceMessages(look: SpaceMessageLook, rows: readonly OutgoingCommand[], messages: readonly Message[]): SpaceMessageLook {
  let pending: OwnSpaceMessage | undefined;
  let accepted = look.accepted;
  for (const row of rows) {
    const { delivery } = row;
    const matched = messages.find((message) => message.author?.self !== false && matchesDelivery(delivery,
      { scope: delivery.scope, id: message.id, role: message.role, clientId: message.clientMessageId }));
    const candidate = outgoingMessage(row, matched);
    if (!candidate) continue;
    if (matched || row.delivery.phase === "accepted") {
      if (!accepted || candidate.id === accepted.id || newer(candidate, accepted)) accepted = candidate;
    } else if (newer(candidate, pending)) pending = candidate;
  }
  return {
    ...(look.lastMessage !== undefined ? { lastMessage: look.lastMessage } : {}),
    ...(pending ? { pending } : {}),
    ...(accepted && newer(accepted, look.lastMessage) ? { accepted } : {}),
  };
}

export function spaceMessagePreview(look: SpaceMessageLook | undefined, group: boolean, readerId?: string) {
  if (!look) return;
  const { lastMessage, pending, accepted } = look;
  const local = pending && newer(pending, accepted) ? pending : accepted;
  const own = local && newer(local, lastMessage) ? local : undefined;
  const message = own ?? lastMessage;
  if (!message) return;
  const words = messageLine(message.kind, message.text);
  const sender = lastMessage?.sender;
  const self = !!readerId && sender?.kind === "person" && sender.id?.toLowerCase() === readerId.toLowerCase();
  const name = own || self ? t("settings.you") : sender?.name;
  return {
    text: group && name ? t("spacesPage.senderPreview", { name, message: words }) : words,
    date: messageDate(message.createdAt),
  };
}

export function messageLine(kind: MessageKind, text: string): string {
  const words = text.trim();
  if (kind === "text") return words || kindLabel("other");
  return (kind === "voice" || kind === "file") && words ? `${kindLabel(kind)} ${words}` : kindLabel(kind);
}

function fileNames(message: Pick<Message, "parts">): string {
  return Array.from(deliveredFileNames(message).split("\n").filter(Boolean).join(", ").replace(/\s+/g, " ").trim()).slice(0, 160).join("");
}

function kindLabel(kind: MessageKind) {
  switch (kind) {
    case "image": return t("spacesPage.photo");
    case "video": return t("spacesPage.video");
    case "voice": return t("spacesPage.voiceMessage");
    case "sticker": return t("spacesPage.sticker");
    case "file": return t("spacesPage.file");
    case "call": return t("spacesPage.call");
    case "failed": return t("spacesPage.replyFailed");
    case "stopped": return t("spacesPage.replyStopped");
    default: return t("spacesPage.message");
  }
}
