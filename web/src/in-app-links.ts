import type { Root, RootContent } from "hast";
import { t } from "./i18n/runtime";
import { record, type Message } from "./api/types";

const route = /^ai\.impo:\/\/([a-z][a-z0-9._-]*)(?:[/?#]|$)/i;
const known = new Set([
  "rewind", "files", "sticker", "photos", "phone",
  "join", "callback", "share", "triggers", "listening",
]);

export function linkNeedsUpdate(address: string): boolean {
  const host = route.exec(address)?.[1].toLowerCase();
  if (!host || known.has(host)) return false;
  if (host === "reply") return address.toLowerCase() !== "ai.impo://reply";
  if (host !== "family") return true;
  const section = /^ai\.impo:\/\/family\/+([^/?#]+)/i.exec(address)?.[1].toLowerCase();
  return !!section && section !== "trail" && section !== "photos";
}

export function rehypeLinkNotice() {
  function unsupported(node: RootContent): boolean {
    if (node.type !== "element") return false;
    if (node.tagName === "a" && typeof node.properties.href === "string")
      return linkNeedsUpdate(node.properties.href);
    return node.children.some(unsupported);
  }
  return (tree: Root) => {
    if (tree.children.some(unsupported)) tree.children.push({
      type: "element", tagName: "small", properties: { className: ["muted"] },
      children: [{ type: "text", value: t("content.linkNeedsUpdate") }],
    });
  };
}

const uuid = /^[a-f\d]{8}-(?:[a-f\d]{4}-){3}[a-f\d]{12}$/i;

export interface GameMessage {
  game: string;
  kind: "invite" | "score" | "result" | "replay";
}

export function gameMessage(message: Message): GameMessage | "update" | undefined {
  const link = gameCard(message);
  return !link || link === "update" ? link : { game: link.game, kind: link.kind };
}

export function gameCard(message: Message): (GameMessage & { title?: string }) | "update" | undefined {
  if (message.role !== "user" || message.author?.kind !== "member" ||
      message.status !== "completed" || !message.text || message.body === "unavailable" ||
      message.sticker || message.addressedTo || !uuid.test(message.id)) return;
  const parts = message.parts?.filter(part => part.type === "data-impo-mini-game");
  const data = parts?.length === 1 ? record(parts[0].data) : undefined;
  if (!data || typeof data.game !== "string" || !/^[a-z][a-z0-9-]{0,39}$/.test(data.game) || data.game.startsWith("u-") ||
      typeof data.kind !== "string" || !data.kind.trim() ||
      typeof data.version !== "number" || !Number.isSafeInteger(data.version) || data.version < 1) return;
  const { game, kind } = data;
  if (data.version > 1) return kind === "result" ? undefined : "update";
  const room = game === "five" || game === "sketch";
  const fields = Object.keys(data).length;
  if (kind === "invite") {
    if (fields !== 4 || typeof data.round !== "string" || !uuid.test(data.round)) return;
    return room ? { game, kind } : "update";
  }
  if (kind === "score") {
    if (!room && fields === 5 && typeof data.title === "string" && data.title.trim() && data.title.length <= 60 &&
        !/[\p{Cc}\p{Cf}]/u.test(data.title) && typeof data.score === "number" && Number.isInteger(data.score) &&
        data.score >= 0 && data.score <= 999_999_999) return { game, kind, title: data.title };
    return;
  }
  if (kind === "result" || kind === "replay") {
    if (!room || !Array.isArray(data.scores) || data.scores.length !== 2 || !data.scores.every(n => n === 0 || n === 1)) return;
    const [left, right] = data.scores;
    if (game === "sketch" ? left !== right : left + right > 1) return;
    if (kind === "result" ? fields !== 5 || typeof data.round !== "string" || !uuid.test(data.round) : fields !== 4) return;
    return { game, kind };
  }
  return "update";
}

export function forwardableResult(message: Message): boolean {
  const link = gameMessage(message);
  return !!link && link !== "update" && link.kind !== "invite";
}

export function gameLinkNeedsUpdate(message: Message): boolean {
  return gameMessage(message) === "update";
}
