import { interfaceDate, t } from "./i18n/runtime";
import { ApiError } from "./api/client";
import { sameOwner, type Family, type FamilyMember, type FamilyPerson, type OwnerContext } from "./family";
import type { GroupPicture } from "./group-picture";
import type { KeptSpaces } from "./spaces";
import { weekdayTime } from "./settings-logic";

export interface Boost {
  id: string;
  person: FamilyPerson;
  since: string;
  endsAt: string | null;
}
export interface PlacedBoost {
  id: string;
  ownerId: string;
  name: string | null;
  picture: GroupPicture | null;
  since: string;
  endsAt: string | null;
  next?: { id: string; ownerId: string; name: string | null } | null;
}
export interface MyBoosts {
  total: number;
  free: number;
  placed: PlacedBoost[];
}
export interface GroupBoosts {
  boosts: Boost[];
  mine: MyBoosts;
}

export function groupBoosted(
  owner: string | undefined,
  contexts: readonly OwnerContext[] | undefined,
  read: Pick<Family, "id" | "boosted"> | null | undefined,
  kept: KeptSpaces,
): boolean | undefined {
  if (!owner) return undefined;
  const listed = contexts?.find((context) => context.kind === "family" && sameOwner(context.ownerId, owner))?.boosted;
  if (typeof listed === "boolean") return listed;
  if (read && sameOwner(read.id, owner) && typeof read.boosted === "boolean") return read.boosted;
  return kept.families[owner.toLowerCase()]?.boosted;
}

export const boostStateText = (boosted: boolean, count = 0) =>
  !boosted ? t("boost.notBoosted") : count > 0 ? t("boost.boostedCount", { count }) : t("boost.boosted");

export interface Booster {
  person: FamilyPerson;
  count: number;
  endsAt: string | null;
}

export function boosters(boosts: readonly Boost[]): Booster[] {
  const rows = new Map<string, Booster>();
  for (const boost of boosts) {
    const known = rows.get(boost.person.userId);
    rows.set(boost.person.userId, known
      ? { ...known, count: known.count + 1, endsAt: known.endsAt && boost.endsAt ? later(known.endsAt, boost.endsAt) : null }
      : { person: boost.person, count: 1, endsAt: boost.endsAt });
  }
  return [...rows.values()];
}
const later = (a: string, b: string) => Date.parse(a) >= Date.parse(b) ? a : b;

export function boostWhen(at: string, locale?: string, timeZone?: string) {
  const { weekday, time } = weekdayTime(at, locale, timeZone);
  return `${weekday} ${time}`;
}

export const boostEnds = (at: string, locale?: string, timeZone?: string) =>
  t("boost.ends", { when: boostWhen(at, locale, timeZone) });

export function boostTime(boost: Pick<PlacedBoost, "since" | "endsAt" | "next">, locale?: string, timeZone?: string) {
  if (boost.endsAt && boost.next?.name)
    return t("boost.movesTo", { group: boost.next.name, when: boostWhen(boost.endsAt, locale, timeZone) });
  return boost.endsAt
    ? boostEnds(boost.endsAt, locale, timeZone)
    : t("boost.since", { date: interfaceDate(new Date(boost.since), { dateStyle: "medium", timeZone }) });
}

export const boosterDetail = (booster: Booster) =>
  [booster.count > 1 ? t("boost.count", { count: booster.count }) : undefined, booster.endsAt ? boostEnds(booster.endsAt) : undefined]
    .filter(Boolean).join(" · ");

export const placedGroupName = (boost: Pick<PlacedBoost, "name">) => boost.name ?? t("boost.deletedGroup");

export type BoostOffer =
  | { kind: "paywall" }
  | { kind: "boost"; free: number; total: number }
  | { kind: "inUse" };

export function boostOffer(mine: MyBoosts): BoostOffer {
  if (mine.total <= 0) return { kind: "paywall" };
  return mine.free > 0 ? { kind: "boost", free: mine.free, total: mine.total } : { kind: "inUse" };
}

export const ownBoostsOn = (mine: MyBoosts, owner: string) => mine.placed.filter((boost) => sameOwner(boost.ownerId, owner));

export const movableBoosts = (mine: MyBoosts, owner: string) => mine.placed.filter((boost) => !sameOwner(boost.ownerId, owner));

export const comingBoost = (mine: MyBoosts, owner: string) =>
  mine.placed.find((boost) => boost.next && sameOwner(boost.next.ownerId, owner));

export const stoppable = (boost: Pick<PlacedBoost, "endsAt">) => boost.endsAt === null;

export type BoostFailure = "paywall" | "inUse" | "other";
export function boostFailure(cause: unknown): BoostFailure {
  if (!(cause instanceof ApiError)) return "other";
  if (cause.status === 402 && cause.code === "subscription_required") return "paywall";
  if (cause.status === 409 && cause.code === "no_free_boost") return "inUse";
  return "other";
}

export const boostsOf = (member: Pick<FamilyMember, "boosts" | "status">) =>
  member.status === "active" && member.boosts > 0 ? member.boosts : 0;

export function leaveBoostLine(members: readonly FamilyMember[] | undefined, leaving: FamilyMember | "self") {
  const member = leaving === "self" ? members?.find((row) => row.person?.self) : leaving;
  if (!member || boostsOf(member) === 0) return undefined;
  return leaving === "self" || member.person?.self ? t("boost.leaveYours") : t("boost.leaveTheirs");
}

export const boostIntroKey = (account: string) => `impo:boost-intro:${account}`;

export const showsBoostIntro = (owner: string | undefined, account: string, seen: boolean, busy: boolean) =>
  !!owner && !!account && !seen && !busy;
