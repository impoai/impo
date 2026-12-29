import type { FeedCard, FeedMedia } from "./api/types";
import { isDeliveredImage } from "./delivered-images";
import { interfaceLanguage, t } from "./i18n/runtime";

export const MOMENTS_CARD_VERSION = 6;
const MEDIA_LIMIT = 9;

export function momentGame(card: Pick<FeedCard, "action">): string | undefined {
  const target = card.action?.kind === "open_game" ? card.action.target : undefined;
  return target && /^[a-z][a-z0-9-]{0,39}$/.test(target) && !target.startsWith("u-") ? target : undefined;
}

export function briefListPath(options: {
  limit: number;
  cursor?: string;
  date?: string;
}): string {
  const query = new URLSearchParams({
    limit: String(options.limit),
    cardVersion: String(MOMENTS_CARD_VERSION),
  });
  if (options.cursor) query.set("cursor", options.cursor);
  if (options.date) query.set("date", options.date);
  return `/today/briefs?${query}`;
}

export function printMomentPost(feed: HTMLElement, postIds: string | readonly string[]) {
  const view = feed.ownerDocument.defaultView;
  const wanted = new Set(typeof postIds === "string" ? [postIds] : postIds);
  const children = Array.from(feed.children);
  const posts = children.filter((child) => wanted.has(child.getAttribute("data-moment-post-id") ?? ""));
  if (!view || !posts.length) return;

  for (const child of children) child.toggleAttribute("data-print-excluded", !posts.includes(child));
  for (const post of posts) post.setAttribute("data-print-selected-post", "");
  view.addEventListener("afterprint", () => {
    for (const child of children) child.removeAttribute("data-print-excluded");
    for (const post of posts) post.removeAttribute("data-print-selected-post");
  }, { once: true });
  view.print();
}

const positive = (value: unknown): value is number =>
  typeof value === "number" && Number.isFinite(value) && value > 0;

export function cardMedia(
  card: Pick<FeedCard, "media" | "title">,
): FeedMedia[] {
  if (!Array.isArray(card.media)) return [];
  const seen = new Set<string>();
  const fallback = card.title?.trim() || "Picture";
  return card.media
    .flatMap((item): FeedMedia[] => {
      if (!item || typeof item !== "object") return [];
      const { fileId, mediaType, alt, width, height } =
        item as Partial<FeedMedia>;
      if (typeof fileId !== "string" || !/^[A-Za-z0-9_-]{1,256}$/.test(fileId))
        return [];
      if (
        typeof mediaType !== "string" ||
        !isDeliveredImage({ mediaType, name: "" })
      )
        return [];
      if (seen.has(fileId)) return [];
      seen.add(fileId);
      return [
        {
          fileId,
          mediaType,
          alt: (typeof alt === "string" && alt.trim()) || fallback,
          ...(positive(width) && positive(height) ? { width, height } : {}),
        },
      ];
    })
    .slice(0, MEDIA_LIMIT);
}

export function mediaRatio(
  media: Pick<FeedMedia, "width" | "height">,
): number | undefined {
  return positive(media.width) && positive(media.height)
    ? media.width / media.height
    : undefined;
}

export function mediaDownloadName(
  media: Pick<FeedMedia, "fileId" | "mediaType">,
): string {
  const subtype =
    media.mediaType.split(";")[0]!.trim().toLowerCase().split("/")[1] ?? "";
  const kind = subtype.split("+")[0]!;
  const extension =
    kind === "jpeg" ? "jpg" : /^[a-z0-9]{1,8}$/.test(kind) ? kind : "img";
  const tail = media.fileId
    .replace(/[^0-9a-f]/gi, "")
    .slice(-8)
    .toLowerCase();
  return `image-${tail || "picture"}.${extension}`;
}

export function momentTimeZone(timeZone?: string): string | undefined {
  if (!timeZone) return undefined;
  try {
    new Intl.DateTimeFormat("en-US", { timeZone });
    return timeZone;
  } catch {
    return undefined;
  }
}

function zonedDay(date: Date, timeZone?: string) {
  const parts = new Intl.DateTimeFormat("en-US", {
    timeZone,
    year: "numeric",
    month: "numeric",
    day: "numeric",
  }).formatToParts(date);
  const part = (type: Intl.DateTimeFormatPartTypes) =>
    Number(parts.find((item) => item.type === type)?.value);
  return { year: part("year"), month: part("month"), day: part("day") };
}

export function momentTimeLabel(
  value: string,
  now: number | Date = Date.now(),
  locale: string = interfaceLanguage(),
  timeZone?: string,
): string {
  const at = new Date(value);
  if (Number.isNaN(at.getTime())) return "";
  const zone = momentTimeZone(timeZone);
  const today = new Date(now);
  const posted = zonedDay(at, zone);
  const current = zonedDay(today, zone);
  const before = new Date(
    Date.UTC(current.year, current.month - 1, current.day - 1),
  );
  const yesterday = {
    year: before.getUTCFullYear(),
    month: before.getUTCMonth() + 1,
    day: before.getUTCDate(),
  };
  const same = (a: typeof posted, b: typeof posted) =>
    a.year === b.year && a.month === b.month && a.day === b.day;
  if (same(posted, current) || at > today)
    return at.toLocaleTimeString(locale, {
      hour: "numeric",
      minute: "2-digit",
      timeZone: zone,
    });
  if (same(posted, yesterday)) return t("messageTime.yesterday");
  return at.toLocaleDateString(locale, {
    month: "short",
    day: "numeric",
    timeZone: zone,
    ...(posted.year === current.year ? {} : { year: "numeric" }),
  });
}

export const namesOrigin = (origin?: string) => (origin ?? "impo") !== "impo";
