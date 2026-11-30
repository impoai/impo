import type { ImpoClient } from "./api/client";

/**
 * A person's photo life (contracts/photo-life.md): the profile Impo wrote from the photos they indexed in Impo on
 * iPhone. This client holds no photo index: it shows the stored statements with their evidence as text, says when
 * each iPhone last synced, and can delete the profile. It never claims the profile is current.
 */
export interface PhotoLifeCoverage {
  indexed: number; total: number | null; photos: number; videos: number; screenshots: number;
  oldest: string | null; newest: string | null; scope: "recent" | "all"; access: "limited" | "full";
  people: boolean; places: boolean; complete: boolean;
}
export interface PhotoLifeSource {
  id: string; deviceId: string; status: "open" | "withdrawn"; epoch: number; sequence: number;
  revision: string | null; coverage: PhotoLifeCoverage | null; syncedAt: string | null;
}
export interface PhotoLifeStatement { text: string; evidence: Array<{ source: string; item: string; hash: string }> }
export interface PhotoLife {
  sources: PhotoLifeSource[];
  profile: {
    status: "none" | "pending" | "running" | "ready" | "failed"; stale: boolean; generatedAt: string | null;
    summary: PhotoLifeStatement | null; fields: Record<string, PhotoLifeStatement[] | null>; hidden: number;
  };
  evidence: Record<string, Record<string, { kind: string; title: string; text: string; photos: number; hash: string }>>;
}

/** The fields in the order every client shows them, with their headings. */
export const photoLifeFields: ReadonlyArray<readonly [key: string, title: string]> = [
  ["home", "Home"], ["places", "Places"], ["travel", "Travel"], ["interests", "Interests"], ["food", "Food"],
  ["routines", "Routines"], ["pets", "Pets"], ["social", "Company"], ["recent", "Lately"],
];

export const photoLifeView = (api: ImpoClient, signal?: AbortSignal) => api.get<PhotoLife>("/photo-life", signal);

/** Delete profile: withdraws each source that is still open in the epoch this client saw; its repeat changes nothing. */
export const erasePhotoLife = (api: ImpoClient, view: PhotoLife) =>
  api.mutate<PhotoLife>("/photo-life/erase", { epochs: Object.fromEntries(view.sources.filter((source) => source.status === "open").map((source) => [source.id, source.epoch])) });

export interface PhotoLifeSection { key: string; title: string; statements: Array<{ text: string; evidence: string[] }> }
export interface PhotoLifeShown {
  /** Nothing was ever contributed, or everything was withdrawn. */
  empty: boolean;
  summary: { text: string; evidence: string[] } | null;
  sections: PhotoLifeSection[];
  /** One line about where the profile is: being written, older than the photos, failed. */
  state: string | null;
  /** One line per iPhone that contributes: what it covers and when it last synced. */
  sources: string[];
  /** Statements in all, for "Show all N". */
  count: number;
}

const day = (iso: string | null, locale?: string) =>
  iso ? new Date(iso).toLocaleDateString(locale, { year: "numeric", month: "short", day: "numeric" }) : null;
const plural = (n: number, one: string, many: string) => `${n.toLocaleString("en-US")} ${n === 1 ? one : many}`;

/** What the page shows, in words. Pure, so every line has a test. */
export function shownPhotoLife(view: PhotoLife, locale?: string): PhotoLifeShown {
  const text = (ref: { source: string; item: string }) => view.evidence[ref.source]?.[ref.item]?.text;
  const statement = (s: PhotoLifeStatement) => ({ text: s.text, evidence: s.evidence.flatMap((ref) => { const line = text(ref); return line ? [line] : []; }) });
  const sections = photoLifeFields.flatMap(([key, title]) => {
    const list = view.profile.fields[key];
    return list?.length ? [{ key, title, statements: list.map(statement) }] : [];
  });
  const open = view.sources.filter((source) => source.status === "open");
  const count = sections.reduce((sum, section) => sum + section.statements.length, 0);
  const has = !!view.profile.summary || count > 0;
  const { status, stale, hidden } = view.profile;
  const state = status === "pending" || status === "running" ? (has ? "Impo is updating this with newer photos." : "Impo is writing your profile.")
    : status === "failed" ? (has ? "The last update failed. What you see is from before." : "Impo couldn't write your profile. Try again in Impo on iPhone.")
    : stale ? "Your photos changed since this was written. An update is on its way."
    : hidden > 0 ? `${plural(hidden, "statement is", "statements are")} hidden because the photos behind ${hidden === 1 ? "it" : "them"} changed.`
    : null;
  const sources = open.map((source, index) => {
    const coverage = source.coverage;
    const parts = [open.length > 1 ? `iPhone ${index + 1}` : "Your iPhone"];
    if (coverage) {
      parts.push(`${plural(coverage.indexed, "photo", "photos")} indexed`);
      if (coverage.scope === "recent") parts.push("recent photos only");
      if (coverage.access === "limited") parts.push("only the photos you selected");
      if (!coverage.complete) parts.push("indexing is not finished");
    } else parts.push("no photos sent yet");
    const synced = day(source.syncedAt, locale);
    // Changes on the iPhone reach Impo only when it is online: say when it last was, never that this is current.
    parts.push(synced ? `last synced ${synced}` : "not synced yet");
    return parts.join(" · ");
  });
  return { empty: open.length === 0, summary: view.profile.summary ? statement(view.profile.summary) : null, sections, state, sources, count };
}
