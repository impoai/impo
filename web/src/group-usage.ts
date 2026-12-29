import { t } from "./i18n/runtime";
import { ApiError } from "./api/client";
import type { PendingCommand } from "./api/outbox";
import type { BoostOutlook, Receipt, SpentUsage, Usage } from "./api/types";
import { boostOffer, boostWhen, type MyBoosts } from "./boosts";

const hour = 3_600_000;
export const usageFreshFor = 5 * 60_000;

const ahead = (at: string, now: number) => Date.parse(at) > now;

export const lightMode = (usage: Pick<Usage, "percent" | "resetsAt"> | undefined, now: number) =>
  !!usage && usage.percent >= 100 && ahead(usage.resetsAt, now);

export function receiptCallsForRead(usage: Usage | undefined, spent: SpentUsage | undefined, now: number) {
  if (spent) return !lightMode(usage, now);
  return !!usage?.boostOutlook && lightMode(usage, now);
}

export const usageNoteKey = (account: string, owner: string) => `impo:usage-note:${account}:${owner.toLowerCase()}`;

export const usageNoteDue = (spent: SpentUsage | undefined, shownFor: string | null, now: number) =>
  !!spent && ahead(spent.resetsAt, now) && !(shownFor && Date.parse(shownFor) >= Date.parse(spent.resetsAt));

export interface UsageNote extends SpentUsage {
  submissionId: string;
  askedAt: number;
}

export const usageActionApplies = (spent: SpentUsage, inGroup: boolean) =>
  inGroup ? spent.action === undefined || spent.action === "boost" : spent.action === "upgrade";

export function usageAfterReceipt(
  body: PendingCommand["body"],
  { submissionId, spentUsage: spent }: Pick<Receipt, "submissionId" | "spentUsage">,
  { usage, shownFor, now, inGroup }: { usage: Usage | undefined; shownFor: string | null; now: number; inGroup: boolean },
): { note: UsageNote | undefined; read: boolean } | undefined {
  if (body.gadgetTarget) return undefined;
  return {
    note: spent && usageActionApplies(spent, inGroup) && usageNoteDue(spent, shownFor, now)
      ? { ...spent, submissionId, askedAt: now } : undefined,
    read: inGroup && receiptCallsForRead(usage, spent, now),
  };
}

export const usageNoteShows = (note: { resetsAt: string }, usage: Usage | undefined, readAfter: boolean, now: number) =>
  ahead(note.resetsAt, now) && !(readAfter && !!usage && usage.percent < 100);

export const usageNoteLinks = (mine: MyBoosts | undefined, resetsAt: string, now: number) =>
  !!mine && Date.parse(resetsAt) - now > hour && boostOffer(mine).kind !== "inUse";

export const usageNoteText = (note: SpentUsage, locale?: string, timeZone?: string) =>
  t(note.lighterModel ? "groupUsage.noteLighter" : "groupUsage.noteImages", { when: boostWhen(note.resetsAt, locale, timeZone) });

export type Regained = "both" | "power" | "images";
export type FirstBoost = { times: number; power: "choose" | "chosen" };
export type BoostEffect =
  | ({ kind: "first" } & FirstBoost)
  | { kind: "available"; what: "both" | "images"; left: number }
  | { kind: "soon"; minutes: number }
  | { kind: "one"; what: Regained; left: number; first?: FirstBoost }
  | { kind: "more"; what: Regained; needed: number; powerOnly: boolean };

function firstBoost(boosts: number | undefined, { power, next }: BoostOutlook): FirstBoost | undefined {
  return boosts === 0 && next.times > 1 ? { times: next.times, power: power ? "chosen" : "choose" } : undefined;
}

export function boostEffect(usage: Usage | undefined, now: number): BoostEffect | undefined {
  const outlook = usage?.boostOutlook;
  if (!usage || !outlook || !ahead(usage.resetsAt, now)) return undefined;
  const first = firstBoost(usage.boosts, outlook);
  const left = 100 - outlook.next.percent;
  const power = outlook.power && !outlook.now.power && !!usage.boosts;
  const images = !outlook.now.images;
  if (!power && !images)
    return first ? { kind: "first", ...first } : { kind: "available", what: outlook.now.power ? "both" : "images", left };
  const wait = Date.parse(usage.resetsAt) - now;
  if (wait <= hour) return { kind: "soon", minutes: Math.max(1, Math.ceil(wait / 60_000)) };
  const what = power && images ? "both" : power ? "power" : "images";
  return outlook.needed <= 1
    ? { kind: "one", what, left, ...(first ? { first } : {}) }
    : { kind: "more", what, needed: outlook.needed, powerOnly: outlook.next.power && !outlook.next.images };
}

export const boostIsMain = (effect: BoostEffect | undefined) => effect?.kind !== "available" && effect?.kind !== "soon";

export function boostEffectText(effect: BoostEffect): { title: string; details: string[] } {
  const usageAfterBoost = (left: number) => t("groupUsage.usageAfterBoost", { percent: (100 - left) / 100 });
  const what = "what" in effect
    ? t(effect.what === "both" ? "groupUsage.both" : effect.what === "power" ? "groupUsage.power" : "groupUsage.images") : "";
  const firstLines = (power: FirstBoost["power"]) =>
    [t("groupUsage.firstOwn"), t(power === "chosen" ? "groupUsage.firstPowerChosen" : "groupUsage.firstPower")];
  switch (effect.kind) {
    case "first":
      return { title: t("groupUsage.firstTitle", { times: effect.times }), details: firstLines(effect.power) };
    case "available":
      return {
        title: t(effect.what === "both" ? "groupUsage.availableBoth" : "groupUsage.availableImages"),
        details: [usageAfterBoost(effect.left)],
      };
    case "soon":
      return { title: t("groupUsage.soonTitle", { minutes: effect.minutes }), details: [t("groupUsage.soonDetail")] };
    case "one":
      return {
        title: effect.first ? t("groupUsage.firstImages") : t("groupUsage.oneTitle", { what }),
        details: effect.first
          ? [t("groupUsage.firstTotal", { times: effect.first.times }), ...firstLines(effect.first.power)]
          : [usageAfterBoost(effect.left)],
      };
    case "more":
      return {
        title: t("groupUsage.moreTitle", { count: effect.needed, what }),
        details: [t(effect.powerOnly ? "groupUsage.morePower" : "groupUsage.moreDetail")],
      };
  }
}

export type UsageWhy = "lighter" | "images" | "noRoom";
export function usageWhy(usage: Usage, now: number): UsageWhy | undefined {
  if (!ahead(usage.resetsAt, now)) return undefined;
  const outlook = usage.boostOutlook;
  if (usage.percent < 100) return outlook && !outlook.now.images ? "noRoom" : undefined;
  return outlook && !(outlook.power && usage.boosts) ? "images" : "lighter";
}

export function usageWhyText(usage: Usage, now: number) {
  const why = usageWhy(usage, now);
  return why && t(why === "lighter" ? "usageSettings.groupSpent" : why === "images" ? "usageSettings.groupSpentImages"
    : "usageSettings.groupNoImage");
}

export const noAnswer = (cause: unknown) => !(cause instanceof ApiError) || cause.status === 0 || cause.status >= 500;
export const boostChanged = (cause: unknown) =>
  cause instanceof ApiError && cause.status === 409 && cause.code === "boost_changed";

export type BoostAnswer = "placed" | "changed" | "error";
export function boostAnswer(cause: unknown, ownBefore: number, ownAfter: number | undefined): BoostAnswer {
  const changed = boostChanged(cause);
  if ((changed || noAnswer(cause)) && ownAfter !== undefined && ownAfter > ownBefore) return "placed";
  return changed ? "changed" : "error";
}
