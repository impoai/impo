import { sentMentions, type MemberMention } from "../../contracts/main-chat-mentions";
import type { Message } from "./api/types";

export const MENTION_HOLD_MS = 400;

const loneMention = /(?:^|[^\p{L}\p{N}_@]|\p{Script=Han})@$/u;

export function insertMention(text: string, name: string): string {
  if (loneMention.test(text)) return `${text.slice(0, -1)}@${name} `;
  const separator = !text || /\s$/u.test(text) ? "" : " ";
  return `${text}${separator}@${name} `;
}

export function keptMentions(text: string, picked: readonly MemberMention[] | undefined, previous?: readonly MemberMention[]) {
  if (!picked?.length) return undefined;
  const found = new Set(sentMentions(text, picked));
  const kept = picked.filter((person) => found.has(person.userId));
  if (!kept.length) return undefined;
  return previous && kept.length === previous.length && kept.every((person, index) => person === previous[index])
    ? previous as MemberMention[] : kept;
}

export const mentionsReader = (message: Pick<Message, "role" | "author" | "mentions">) =>
  (message.role === "assistant" || message.role === "user" && message.author?.self === false) && !!message.mentions?.some((mention) => mention.self);

export function unreadMention<T extends Pick<Message, "id" | "role" | "author" | "mentions" | "sequence">>(
  messages: readonly T[], lastRead: number | undefined, seen: ReadonlySet<string>,
): T | undefined {
  if (lastRead === undefined) return undefined;
  return messages.find((message) => message.sequence > lastRead && mentionsReader(message) && !seen.has(message.id));
}

export type GroupRowPreview = { kind: "mentioned" } | { kind: "draft"; text: string } | { kind: "message" };

export function draftLine(text: string | undefined) {
  return text?.split("\n").filter((line) => !line.startsWith(">")).map((line) => line.trim()).find(Boolean);
}

export function groupRowPreview(mentioned: boolean, draft: string | undefined): GroupRowPreview {
  if (mentioned) return { kind: "mentioned" };
  const text = draftLine(draft);
  return text ? { kind: "draft", text } : { kind: "message" };
}
