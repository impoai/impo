import { IMPO_AGENT_NAME } from "../../contracts/main-chat-mentions";
import type { StorageLike } from "./api/outbox";
import type { Profile } from "./api/types";
import type { FamilyMember, OwnerContext } from "./family";

// What this browser keeps about the spaces of one signed-in account (contracts/family-everyday.md, The switch's
// look): the space open at the last launch, whether the switch and the app showed then, and the last look of
// each space. A cold start opens that space with its look before any network answer; this launch's reads can then
// only take things away. Signing out drops all of it (clearAccountStorage).

/** One person in a Family's look: their name and picture URL. */
export interface LookPerson {
  name: string;
  imageUrl: string | null;
}
/** Personal's look: its agent's name and picture. */
export interface PersonalLook {
  name?: string;
  avatarIndex?: number;
}
/** A Family's look: its name and up to four people who joined it, the reader first. */
export interface FamilyLook {
  name?: string;
  people: LookPerson[];
  role?: "owner" | "member";
}
export interface KeptSpaces {
  /** The Family open at the last launch (its ownerId, lower case); absent is Personal. */
  owner?: string;
  /** The switch showed at the last launch. */
  switch: boolean;
  /** The app itself (not onboarding or the AI choice) showed at the last launch. */
  ready: boolean;
  /** The person had only a Family at the last launch (joined by code, never set up Impo for themselves). */
  familyOnly: boolean;
  personal?: PersonalLook;
  /** By the Family's ownerId, lower case. */
  families: Record<string, FamilyLook>;
}

export const noSpaces: KeptSpaces = { switch: false, ready: false, familyOnly: false, families: {} };
export const FACES = 4;

export const spacesKey = (account: string) => `impo:spaces:${encodeURIComponent(account)}`;
const id = (owner: string) => owner.toLowerCase();

const text = (value: unknown, limit = 200) =>
  typeof value === "string" && value.length <= limit ? value : undefined;
function person(value: unknown): LookPerson | undefined {
  if (!value || typeof value !== "object") return undefined;
  const v = value as Record<string, unknown>;
  const name = text(v.name);
  if (name === undefined) return undefined;
  const imageUrl = text(v.imageUrl, 2048);
  return { name, imageUrl: imageUrl && /^https?:\/\//.test(imageUrl) ? imageUrl : null };
}
function familyLookOf(value: unknown): FamilyLook | undefined {
  if (!value || typeof value !== "object") return undefined;
  const v = value as Record<string, unknown>;
  const people = Array.isArray(v.people) ? v.people.flatMap((p) => person(p) ?? []).slice(0, FACES) : [];
  const role = v.role === "owner" || v.role === "member" ? v.role : undefined;
  return { ...(text(v.name) ? { name: text(v.name) } : {}), people, ...(role ? { role } : {}) };
}

/** The kept spaces, or none when nothing (or nothing readable) is kept for the account. */
export function readSpaces(account: string, storage: StorageLike | undefined): KeptSpaces {
  let raw: string | null | undefined;
  try {
    raw = storage?.getItem(spacesKey(account));
  } catch {
    return noSpaces;
  }
  if (!raw) return noSpaces;
  try {
    const v = JSON.parse(raw) as Record<string, unknown>;
    if (!v || typeof v !== "object") return noSpaces;
    const owner = text(v.owner, 64);
    const personal = v.personal && typeof v.personal === "object" ? (v.personal as Record<string, unknown>) : undefined;
    const families: Record<string, FamilyLook> = {};
    if (v.families && typeof v.families === "object")
      for (const [key, look] of Object.entries(v.families as Record<string, unknown>)) {
        const read = familyLookOf(look);
        if (read && key.length <= 64) families[id(key)] = read;
      }
    return {
      ...(owner ? { owner: id(owner) } : {}),
      switch: v.switch === true,
      ready: v.ready === true,
      familyOnly: v.familyOnly === true,
      ...(personal
        ? {
            personal: {
              name: IMPO_AGENT_NAME,
              ...(Number.isInteger(personal.avatarIndex) ? { avatarIndex: personal.avatarIndex as number } : {}),
            },
          }
        : {}),
      families,
    };
  } catch {
    return noSpaces;
  }
}

export function writeSpaces(account: string, spaces: KeptSpaces, storage: StorageLike | undefined) {
  try {
    storage?.setItem(spacesKey(account), JSON.stringify(spaces));
  } catch {
    // A per-device convenience: the next launch opens Personal and waits for the reads.
  }
}

// --- Looks ----------------------------------------------------------------------------------------------------

/** Personal's look from a Personal profile read. */
export const personalLook = (profile: Pick<Profile, "assistantName" | "avatarIndex">): PersonalLook => ({
  name: IMPO_AGENT_NAME,
  ...(Number.isInteger(profile.avatarIndex) ? { avatarIndex: profile.avatarIndex } : {}),
});

/** The people a Family's look shows: those who joined, the reader first, at most four. */
export function lookPeople(members: FamilyMember[]): LookPerson[] {
  const joined = members.filter((m) => m.status === "active" && m.person).map((m) => m.person!);
  return [...joined.filter((p) => p.self), ...joined.filter((p) => !p.self)]
    .slice(0, FACES)
    .map((p) => ({ name: p.name, imageUrl: p.imageUrl }));
}

/** The people who joined, the reader first: the people count in the switch and its menu. */
export const joinedCount = (members: FamilyMember[]) => members.filter((m) => m.status === "active").length;

/** What the switch draws for the open space. */
export type DrawnLook =
  | { kind: "personal"; name?: string; avatarIndex?: number; known: boolean }
  | { kind: "family"; name?: string; people: LookPerson[]; known: boolean };

/**
 * The open space's own look: this launch's reads when they answered, else the kept look, else nothing (the
 * picture slot stays empty at its size, `known` false). Never the previous space's look or a stand-in.
 */
export function drawnLook(
  owner: string | undefined,
  kept: KeptSpaces,
  live: { profile?: Pick<Profile, "assistantName" | "avatarIndex">; familyName?: string; members?: FamilyMember[] },
): DrawnLook {
  if (!owner) {
    if (live.profile) return { kind: "personal", ...personalLook(live.profile), known: true };
    return kept.personal ? { kind: "personal", ...kept.personal, name: IMPO_AGENT_NAME, known: true } : { kind: "personal", known: false };
  }
  const look = kept.families[id(owner)];
  const name = live.familyName ?? look?.name;
  if (live.members) return { kind: "family", ...(name ? { name } : {}), people: lookPeople(live.members), known: true };
  return { kind: "family", ...(name ? { name } : {}), people: look?.people ?? [], known: !!look?.people.length };
}

// --- Keeping -------------------------------------------------------------------------------------------------

const same = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b);

/** Spaces with Personal's look from a Personal profile read; the same object when nothing changed. */
export function keepPersonal(spaces: KeptSpaces, profile: Pick<Profile, "assistantName" | "avatarIndex">): KeptSpaces {
  const look = personalLook(profile);
  return same(spaces.personal, look) ? spaces : { ...spaces, personal: look };
}

/** Spaces with a Family's name and people; either may be left out to keep what was there. */
export function keepFamily(
  spaces: KeptSpaces,
  owner: string,
  change: { name?: string; members?: FamilyMember[]; role?: FamilyLook["role"] },
): KeptSpaces {
  const key = id(owner);
  const was = spaces.families[key];
  const role = change.role ?? was?.role;
  const look: FamilyLook = {
    ...((change.name ?? was?.name) ? { name: change.name ?? was?.name } : {}),
    people: change.members ? lookPeople(change.members) : (was?.people ?? []),
    ...(role ? { role } : {}),
  };
  return same(was, look) ? spaces : { ...spaces, families: { ...spaces.families, [key]: look } };
}

/** The names of every listed Family, and the looks of Families no longer listed dropped. */
export function keepContexts(spaces: KeptSpaces, contexts: OwnerContext[]): KeptSpaces {
  let next = spaces;
  const listed = new Set(contexts.filter((c) => c.kind === "family").map((c) => id(c.ownerId)));
  for (const context of contexts)
    if (context.kind === "family") next = keepFamily(next, context.ownerId, { name: context.name, role: context.role ?? undefined });
  const kept = Object.keys(next.families).filter((key) => listed.has(key));
  if (kept.length !== Object.keys(next.families).length)
    next = { ...next, families: Object.fromEntries(kept.map((key) => [key, next.families[key]!])) };
  return next;
}

export const keptRole = (spaces: KeptSpaces, owner: string | undefined) =>
  owner ? spaces.families[id(owner)]?.role : undefined;

export function keepFlags(spaces: KeptSpaces, flags: Partial<Pick<KeptSpaces, "switch" | "ready" | "familyOnly">>): KeptSpaces {
  const next = { ...spaces, ...flags };
  return same(next, spaces) ? spaces : next;
}

export function keepOwner(spaces: KeptSpaces, owner: string | undefined): KeptSpaces {
  const value = owner ? id(owner) : undefined;
  if (value === spaces.owner) return spaces;
  const { owner: _, ...rest } = spaces;
  return value ? { ...rest, owner: value } : rest;
}

// --- Launch -------------------------------------------------------------------------------------------------

/** The space a cold start opens at once: the last one, before any read. */
export const launchOwner = (spaces: KeptSpaces) => spaces.owner;

/**
 * What this launch's `GET /profile` leaves of a kept Family: the gate closed (`family` absent) takes the Family,
 * the switch and the Family-only mode away. It never adds any of them by itself.
 */
export function takenByProfile(spaces: KeptSpaces, profile: Pick<Profile, "family">): KeptSpaces {
  if (profile.family === true) return spaces;
  return keepFlags(keepOwner(spaces, undefined), { switch: false, familyOnly: false });
}

/** Whether `GET /contexts` still lists the open Family; Personal is always listed. */
export const stillListed = (owner: string | undefined, contexts: OwnerContext[]) =>
  !owner || contexts.some((c) => c.kind === "family" && id(c.ownerId) === id(owner));

/** Joined only for a Family: the gate admits the person and they never set up Impo for themselves. */
export const familyOnlyProfile = (profile: Pick<Profile, "family" | "onboarded">) =>
  profile.family === true && profile.onboarded === false;
