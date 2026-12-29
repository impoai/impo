import { parseTime, queryValues } from "./family-places";

export interface RewindLink {
  noteId: string;
  at: string;
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const REWIND_LINK = /^ai\.impo:\/\/rewind\/([^/?#]+)\/?(?:\?([^#]*))?(?:#.*)?$/i;

export const isRewindLinkAddress = (url: unknown) =>
  typeof url === "string" && /^ai\.impo:\/\/rewind\//i.test(url.trim());

export function parseRewindLink(address: unknown): RewindLink | undefined {
  if (typeof address !== "string") return undefined;
  const match = REWIND_LINK.exec(address.trim());
  if (!match || !UUID.test(match[1]!) || match[2] === undefined) return undefined;
  const at = parseTime(queryValues(match[2]).get("at"));
  if (at === undefined) return undefined;
  return { noteId: match[1]!.toLowerCase(), at: new Date(at).toISOString() };
}

export const rewindLinkPath = (link: RewindLink) =>
  `/rewind?note=${link.noteId}&at=${encodeURIComponent(link.at)}`;

export function rewindCueTime(value: string | null | undefined): number | undefined {
  return value ? parseTime(value.trim().replace(/ /g, "+")) : undefined;
}
