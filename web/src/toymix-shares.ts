import type { Message } from "./api/types";
import { gameCard, type GameMessage } from "./in-app-links";
import { messageLinks } from "./message-links";

export interface ToymixShare {
  game: string;
  sequence: number;
  id: string;
  kind?: Exclude<GameMessage["kind"], "result">;
  title?: string;
  link?: ToymixLink;
}

export interface ToymixLink {
  game: string;
  url: string;
  scored: boolean;
}

const routes = new Map([
  ["games.toymix.app", "/"],
  ["toymix.app", "/play/"],
  ["impo.ai", "/fiddle/g/"],
]);

export const toymixId = (id: string) => /^[a-z][a-z0-9-]{0,39}$/.test(id) && (!id.startsWith("u-") || /^u-[0-9a-f]{20}$/.test(id));

export function toymixLink(url: string): ToymixLink | undefined {
  const match = /^https:\/\/([a-z.]+)(?::443)?(\/[^?#\s\\]*)(\?[^#\s\\]*)?(?:#[^\s\\]*)?$/i.exec(url);
  if (!match) return;
  const host = match[1].toLowerCase();
  const prefix = host === "toymix.app" && match[2].startsWith("/agents/") ? "/agents/" : routes.get(host);
  if (!prefix || !match[2].startsWith(prefix)) return;
  const game = match[2].slice(prefix.length).replace(/\/$/, "");
  if (toymixId(game)) return { game, url, scored: /[?&]s=[^&]/.test(match[3] ?? "") };
}

export function toymixCaption(text: string, id: string) {
  const lines = text.trim().split(/\r?\n/);
  if (lines.length > 3 || lines[0].startsWith(">")) return;
  const index = lines.findIndex((line) => toymixLink(line.trim())?.game === id);
  if (index < 0) return;
  lines.splice(index, 1);
  const caption = lines.join("\n").trim();
  if (caption.length <= 240 && !messageLinks(caption).length) return caption;
}

const links = /(?<![a-z0-9_@/])https:\/\/[^\s<>"'“”‘’【】（）。，！？、；]+/gi;

export function sharedGames(message: Message): ToymixShare[] {
  const { role, sequence, id, text, parts } = message;
  if (role !== "user" || !Number.isSafeInteger(sequence) || sequence <= 0 || message.status !== "completed" ||
      message.body === "unavailable" || message.sticker || message.author?.kind === "gadget" ||
      parts?.some(({ type }) => type === "data-impo-gadget" || type === "data-impo-call" || type === "data-impo-drive-file")) return [];
  if (parts?.some(({ type }) => type === "data-impo-mini-game")) {
    const card = gameCard(message);
    if (!card || card === "update" || card.kind === "result") return [];
    return [{ game: card.game, kind: card.kind, title: card.title, sequence, id }];
  }
  if (!/toymix\.app|impo\.ai/i.test(text)) return [];
  const games: ToymixShare[] = [];
  for (const match of text.matchAll(links)) {
    const link = toymixLink(match[0].replace(/[.,)!;:\]}]+$/, ""));
    if (link) games.push({ game: link.game, sequence, id, link });
  }
  return games;
}

export function latestGames(games: Iterable<ToymixShare>) {
  const latest = new Map<string, ToymixShare>();
  for (const entry of games) {
    if (entry.sequence > (latest.get(entry.game)?.sequence ?? 0)) latest.set(entry.game, entry);
  }
  return [...latest.values()].sort((a, b) => b.sequence - a.sequence || a.game.localeCompare(b.game));
}
