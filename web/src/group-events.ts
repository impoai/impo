import { t } from "./i18n/runtime";
import type { Message, MessageAuthor, Part } from "./api/types";

export const groupEventPartType = "data-impo-group-event";

export type GroupEvent =
  | { kind: "joined" | "ownerChanged" | "boosted"; userId: string }
  | { kind: "renamed"; userId?: string; name: string };

export function groupEventOf(parts: readonly Part[] | undefined): GroupEvent | undefined {
  const part = parts?.find((item) => item.type === groupEventPartType);
  const data = part?.data;
  if (!data || typeof data !== "object") return undefined;
  const { kind, userId, name } = data as Record<string, unknown>;
  const person = typeof userId === "string" && userId ? userId : undefined;
  if (kind === "renamed" && typeof name === "string" && name) return { kind, name, ...(person ? { userId: person } : {}) };
  if ((kind === "joined" || kind === "ownerChanged" || kind === "boosted") && person) return { kind, userId: person };
  return undefined;
}

export const groupEventMessage = (message: Pick<Message, "role" | "parts">): GroupEvent | undefined =>
  message.role === "system" ? groupEventOf(message.parts) : undefined;

export function groupEventText(event: GroupEvent, author: Pick<MessageAuthor, "name" | "self"> | undefined, agent: string): string {
  const you = author?.self === true;
  const name = author?.name || t("groupEvent.formerMember");
  switch (event.kind) {
    case "joined":
      return you ? t("groupEvent.youJoined") : t("groupEvent.joined", { name });
    case "ownerChanged":
      return you ? t("groupEvent.youOwner") : t("groupEvent.owner", { name });
    case "boosted":
      return you ? t("groupEvent.youBoosted") : t("groupEvent.boosted", { name });
    case "renamed":
      if (you) return t("groupEvent.youRenamed", { group: event.name });
      return t("groupEvent.renamed", { name: event.userId ? name : agent, group: event.name });
  }
}
