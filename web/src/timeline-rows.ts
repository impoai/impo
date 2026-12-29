import { gapKey } from "./message-sync-gaps";
import type { SyncGap } from "./api/message-sync-types";
import type { Message } from "./api/types";
import { taskResultLink } from "./api/task-result";
import type { OutgoingCommand } from "./api/outgoing-commands";
import type { TimelineEntry, TimelineRules } from "./api/timeline";
import { deliveredFileNames, uniqueFileParts } from "./delivered-images";
import { quietReply, replyContent } from "./gadget-conversation";
import { interfaceLanguage } from "./i18n/runtime";
import { messageTimeLabels, type HourCycle } from "./message-time";
import { isGroupQuestion } from "./group-ask";
import { splitQuotedDraft } from "./quoted-draft";
import { groupEventMessage } from "./group-events";
import { messageVoice, voiceWords, withoutVoice } from "./voice-message";

export function groupReplyQuestions(rows: readonly HistoryMessage[]): ReadonlyMap<string, string> {
  const questions = new Map<string, string>();
  let previous: HistoryMessage | undefined;
  let separated = false;
  for (const message of rows) {
    if (message.unplaced) {
      if (message.outgoing) separated = true;
      continue;
    }
    if (message.gap || message.sequence <= 0) continue;
    if (message.role === "assistant" && separated && previous?.sequence === message.sequence - 1 && isGroupQuestion(previous) && !taskResultLink(message)) {
      const excerpt = splitQuotedDraft(voiceWords(previous)).body.trim() || deliveredFileNames(previous);
      if (excerpt) questions.set(message.rowKey, excerpt);
    }
    previous = message;
    separated = false;
  }
  return questions;
}

export type ChatEntry = TimelineEntry<OutgoingCommand>;

export interface HistoryMessage extends Message {
  rowKey: string;
  outgoing?: OutgoingCommand;
  replyOpen?: boolean;
  placeholder?: true;
  unplaced?: true;
  timeLabel?: string;
  gap?: SyncGap;
}

export const timelineRules: TimelineRules = {
  listed: (message) => message.role === "system" ? !!groupEventMessage(message) :
    message.role !== "assistant" || message.body === "unavailable" || message.status === "failed" || message.status === "cancelled" || replyContent(message),
  clientId: (message) =>
    message.role === "user" && message.author?.self !== false ? message.clientMessageId : undefined,
};

export function historyGap(gap: SyncGap): HistoryMessage {
  const key = gapKey(gap);
  return { id: key, rowKey: key, role: "system", status: "completed", sequence: gap.beforeSequence,
    createdAt: "", text: "", gap };
}

export const messageIdentity = (message: HistoryMessage) => message.rowKey;

export const drawsRow = (message: HistoryMessage) => !!message.replyOpen || !quietReply(message);

export function timeLabelledRows() {
  let clock: Date | undefined;
  let cycle: HourCycle | undefined;
  let locale: string | undefined;
  let drawn: readonly HistoryMessage[] = [];
  let labels: readonly (string | undefined)[] = [];
  const labelled = new WeakMap<HistoryMessage, HistoryMessage>();
  return (rows: readonly HistoryMessage[], now: Date, hourCycle: HourCycle): HistoryMessage[] => {
    const language = interfaceLanguage();
    const next = rows.filter(drawsRow);
    const sameTimes =
      now === clock &&
      hourCycle === cycle &&
      locale === language &&
      next.length === drawn.length &&
      next.every(
        (row, index) =>
          row === drawn[index] ||
          (row.rowKey === drawn[index].rowKey && row.createdAt === drawn[index].createdAt),
      );
    if (!sameTimes) labels = messageTimeLabels(next, now, hourCycle);
    clock = now;
    cycle = hourCycle;
    locale = language;
    drawn = next;
    let at = 0;
    return rows.map((row) => {
      if (row !== next[at]) return row;
      const label = labels[at++];
      if (!label) return row;
      const kept = labelled.get(row);
      if (kept?.timeLabel === label) return kept;
      const made = { ...row, timeLabel: label };
      labelled.set(row, made);
      return made;
    });
  };
}

export function outgoingMessage(row: OutgoingCommand): Message {
  const { body } = row.command;
  const sticker = typeof body.sticker === "string" ? body.sticker : undefined;
  return {
    id: row.delivery.clientId,
    clientMessageId: row.delivery.clientId,
    role: "user",
    sequence: 0,
    text: sticker ? row.command.stickerEmoji ?? row.delivery.text : row.delivery.text,
    status: "completed",
    createdAt: row.command.createdAt,
    ...(row.command.parts?.length ? { parts: row.command.parts } : {}),
    ...(body.addressedTo === "agent" ? { addressedTo: "agent" as const } : {}),
    ...(sticker ? { sticker } : {}),
  };
}

function row(entry: ChatEntry, newestOpen: boolean): HistoryMessage {
  const { server, local, key } = entry;
  const unplaced = entry.sequence === undefined ? { unplaced: true as const } : {};
  if (entry.kind === "reply") {
    const createdAt = entry.shownAt ?? server?.createdAt ?? "";
    const replyOpen = entry.open && (newestOpen || !server || !timelineRules.listed(server));
    return server
      ? { ...server, createdAt, rowKey: key, replyOpen, ...unplaced }
      : { id: key, role: "assistant", text: "", status: "accepted", sequence: 0, createdAt, rowKey: key, replyOpen, placeholder: true, unplaced: true };
  }
  const sent = local && outgoingMessage(local);
  if (!server) return { ...sent!, rowKey: key, outgoing: local, unplaced: true };
  const createdAt = entry.shownAt ?? server.createdAt;
  const shown = { ...server, sequence: entry.sequence ?? server.sequence, createdAt, rowKey: key, ...unplaced };
  if (!sent) return shown;
  return {
    ...shown,
    clientMessageId: entry.clientId,
    text: sent.text || server.text,
    parts: uniqueFileParts([...(messageVoice(server.parts) ? withoutVoice(sent.parts) : sent.parts ?? []), ...(server.parts ?? [])]),
    addressedTo: sent.addressedTo ?? server.addressedTo,
    sticker: sent.sticker ?? server.sticker,
    outgoing: local,
  };
}

const drawn = new WeakMap<ChatEntry, { newestOpen: boolean; row: HistoryMessage }>();

export function historyRows(entries: readonly ChatEntry[]): HistoryMessage[] {
  let newest: ChatEntry | undefined;
  for (let index = entries.length - 1; index >= 0 && !newest; index--)
    if (entries[index].kind === "reply" && entries[index].open) newest = entries[index];
  return entries.map((entry) => {
    const newestOpen = entry === newest;
    const known = drawn.get(entry);
    if (known?.newestOpen === newestOpen) return known.row;
    const next = row(entry, newestOpen);
    drawn.set(entry, { newestOpen, row: next });
    return next;
  });
}
