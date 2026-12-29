import { STICKER_MARKER, stickerLinks } from "./sticker-rules";

const MAP_MARKER = "](ai.impo://map)";
const mapLine = /^(?:[-*] )?\[([^\[\]\x00-\x1f\x7f-\x9f|:<>\\`\u200b-\u200f\u202a-\u202e\u2060-\u206f]{1,160})\]\(ai\.impo:\/\/map\)$/;

function mapPlace(line: string): string | undefined {
  const label = mapLine.exec(line)?.[1]?.trim();
  return label && /\p{L}/u.test(label) ? label : undefined;
}

export function googleMapsSearch(place: string): string {
  return `https://www.google.com/maps/search/?api=1&query=${encodeURIComponent(place)}`;
}

export type ReplyCardPiece = { kind: "text"; text: string }
  | { kind: "sticker"; label: string; id: string }
  | { kind: "map"; places: string[] };

export function replyCardPieces(markdown: string): ReplyCardPiece[] {
  if (!markdown.includes(STICKER_MARKER) && !markdown.includes(MAP_MARKER)) return markdown.trim() ? [{ kind: "text", text: markdown }] : [];
  const pieces: ReplyCardPiece[] = [];
  let lines: string[] = [];
  const flush = () => {
    const joined = lines.join("\n").replace(/^\n+|\n+$/g, "");
    if (joined.trim()) pieces.push({ kind: "text", text: joined });
    lines = [];
  };
  const shown = new Set<string>();
  let fence: string | undefined;
  const source = markdown.split("\n");
  for (let i = 0; i < source.length; i++) {
    const line = source[i];
    const trimmed = line.trim();
    if (fence) {
      if (trimmed.startsWith(fence) && [...trimmed].every((char) => char === fence![0])) fence = undefined;
    } else {
      const first = shown.has(MAP_MARKER) ? undefined : mapPlace(trimmed);
      if (first) {
        shown.add(MAP_MARKER);
        flush();
        const places = [first];
        while (places.length < 6 && i + 1 < source.length) {
          const next = mapPlace(source[i + 1].trim());
          if (!next) break;
          places.push(next);
          i++;
        }
        pieces.push({ kind: "map", places });
        continue;
      }
      const found = stickerLinks(line);
      if (found) {
        if (found.text !== undefined) lines.push(found.text);
        flush();
        for (const link of found.links) {
          if (shown.has(link.id)) continue;
          shown.add(link.id);
          pieces.push({ kind: "sticker", label: link.label, id: link.id });
        }
        continue;
      }
      if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) fence = trimmed.slice(0, 3);
    }
    lines.push(line);
  }
  flush();
  return pieces;
}
