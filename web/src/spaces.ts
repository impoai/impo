import type { StorageLike } from "./api/outbox";
import type { Message, Profile } from "./api/types";
import type { Family, FamilyMember, FamilyRole, OwnerContext } from "./family";
import { decodeActivityAt, type GroupActivity } from "./group-activity";
import { decodeSpaceMessageLook, withOwnSpaceMessages, withServerLastMessage, type LastMessage, type SpaceMessageLook } from "./space-last-message";
import type { OutgoingCommand } from "./api/outgoing-commands";
import { parseGroupPicture, type GroupPicture } from "./group-picture";

// What this browser keeps about the spaces of one signed-in account (contracts/family-everyday.md, The switch's
// look): the space open at the last launch, whether the switch and the app showed then, and the last look of
// each space. A cold start opens that space with its look before any network answer; this launch's reads can then
// only take things away. Signing out drops all of it (clearAccountStorage).

/** One person in a Family's look: their name and picture URL. */
export interface LookPerson {
  name: string;
  imageUrl: string | null;
}
export interface PersonalLook {
  browserEnabled?: boolean;
}
export interface FamilyLook {
  name?: string;
  people: LookPerson[];
  count?: number;
  role?: FamilyRole;
  familyChat?: boolean;
  lastActivityAt?: string;
  browserEnabled?: boolean;
  picture?: GroupPicture;
  boosted?: boolean;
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
  canCreate?: boolean;
  membershipsKnown?: boolean;
  recoveryGroups?: Record<string, string>;
  personal?: PersonalLook;
  /** By the Family's ownerId, lower case. */
  families: Record<string, FamilyLook>;
  chatPreviews?: Record<string, SpaceMessageLook>;
  chatReader?: string;
}

export const noSpaces: KeptSpaces = { switch: false, ready: false, familyOnly: false, families: {} };
export const FACES = 9;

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
  const role = v.role === "owner" || v.role === "admin" || v.role === "member" ? v.role : undefined;
  const count = Number.isInteger(v.count) && (v.count as number) >= 0 ? (v.count as number) : undefined;
  const lastActivityAt = decodeActivityAt(v.lastActivityAt);
  const picture = parseGroupPicture(v.picture);
  return {
    ...(text(v.name) ? { name: text(v.name) } : {}),
    people,
    ...(count !== undefined ? { count } : {}),
    ...(role ? { role } : {}),
    ...(typeof v.familyChat === "boolean" ? { familyChat: v.familyChat } : {}),
    ...(lastActivityAt ? { lastActivityAt } : {}),
    ...(typeof v.browserEnabled === "boolean" ? { browserEnabled: v.browserEnabled } : {}),
    ...(picture ? { picture } : {}),
    ...(typeof v.boosted === "boolean" ? { boosted: v.boosted } : {}),
  };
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
    const previews = Object.fromEntries(Object.entries(v.chatPreviews && typeof v.chatPreviews === "object" ? v.chatPreviews : {})
      .filter(([key]) => key === "personal" || Object.hasOwn(families, key))
      .map(([key, value]) => [key, decodeSpaceMessageLook(value)]));
    return {
      ...(owner ? { owner: id(owner) } : {}),
      switch: v.switch === true,
      ready: v.ready === true,
      familyOnly: v.familyOnly === true,
      ...(typeof v.canCreate === "boolean" ? { canCreate: v.canCreate } : {}),
      ...(v.membershipsKnown === true ? { membershipsKnown: true } : {}),
      ...(v.recoveryGroups && typeof v.recoveryGroups === "object" ? {
        recoveryGroups: Object.fromEntries(Object.entries(v.recoveryGroups).flatMap(([key, name]) =>
          isGroupId(key) && text(name) !== undefined ? [[id(key), name]] : [])),
      } : {}),
      ...(personal
        ? {
            personal: {
              ...(typeof personal.browserEnabled === "boolean" ? { browserEnabled: personal.browserEnabled } : {}),
            },
          }
        : {}),
      families,
      ...(Object.keys(previews).length ? { chatPreviews: previews } : {}),
      ...(text(v.chatReader, 256) ? { chatReader: text(v.chatReader, 256) } : {}),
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
  | { kind: "personal"; known: true }
  | { kind: "family"; name?: string; people: LookPerson[]; count?: number; known: boolean; picture?: GroupPicture };

/**
 * The open space's own look: this launch's reads when they answered, else the kept look, else nothing (the
 * picture slot stays empty at its size, `known` false). Never the previous space's look or a stand-in.
 */
export function drawnLook(
  owner: string | undefined,
  kept: KeptSpaces,
  live: { familyName?: string; members?: FamilyMember[] },
): DrawnLook {
  if (!owner) return { kind: "personal", known: true };
  const look = kept.families[id(owner)];
  const name = live.familyName ?? look?.name;
  if (live.members)
    return {
      kind: "family",
      ...(name ? { name } : {}),
      people: lookPeople(live.members),
      count: joinedCount(live.members),
      known: true,
      ...(look?.picture ? { picture: look.picture } : {}),
    };
  return {
    kind: "family",
    ...(name ? { name } : {}),
    people: look?.people ?? [],
    ...(look?.count !== undefined ? { count: look.count } : {}),
    known: !!look?.people.length || !!look?.picture,
    ...(look?.picture ? { picture: look.picture } : {}),
  };
}

// --- Keeping -------------------------------------------------------------------------------------------------

const same = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b);

/** Spaces with a Family's name and people; either may be left out to keep what was there. */
export function keepFamily(
  spaces: KeptSpaces,
  owner: string,
  change: Partial<Omit<FamilyLook, "people" | "picture">> & { members?: FamilyMember[]; picture?: GroupPicture | null },
): KeptSpaces {
  const key = id(owner);
  const was = spaces.families[key];
  const role = change.role ?? was?.role;
  const count = change.members ? joinedCount(change.members) : change.count ?? was?.count;
  const familyChat = change.familyChat ?? was?.familyChat;
  const browserEnabled = change.browserEnabled ?? was?.browserEnabled;
  const boosted = change.boosted ?? was?.boosted;
  const picture = change.picture === undefined ? was?.picture : change.picture ?? undefined;
  const activity = change.lastActivityAt;
  const lastActivityAt = activity && (!was?.lastActivityAt || Date.parse(activity) > Date.parse(was.lastActivityAt))
    ? activity
    : was?.lastActivityAt;
  const look: FamilyLook = {
    ...((change.name ?? was?.name) ? { name: change.name ?? was?.name } : {}),
    people: change.members ? lookPeople(change.members) : (was?.people ?? []),
    ...(count !== undefined ? { count } : {}),
    ...(role ? { role } : {}),
    ...(familyChat !== undefined ? { familyChat } : {}),
    ...(lastActivityAt ? { lastActivityAt } : {}),
    ...(browserEnabled === undefined ? {} : { browserEnabled }),
    ...(picture ? { picture } : {}),
    ...(boosted === undefined ? {} : { boosted }),
  };
  return same(was, look) ? spaces : { ...spaces, families: { ...spaces.families, [key]: look } };
}

export function keepBrowserAvailability(spaces: KeptSpaces, owner: string | undefined, enabled: boolean) {
  if (owner) return keepFamily(spaces, owner, { browserEnabled: enabled });
  return spaces.personal?.browserEnabled === enabled ? spaces :
    { ...spaces, personal: { ...spaces.personal, browserEnabled: enabled } };
}

export function keepMembers(
  spaces: KeptSpaces,
  owner: string | undefined,
  read: string | undefined,
  members: FamilyMember[],
): KeptSpaces {
  const family = owner ?? read;
  return family ? keepFamily(spaces, family, { members }) : spaces;
}

/** The names of every listed Family, and the looks of Families no longer listed dropped. */
export function keepContexts(spaces: KeptSpaces, contexts: OwnerContext[]): KeptSpaces {
  const listed = contexts.filter((context) => context.kind === "family");
  const next = listed.reduce((kept, context) => keepFamily(kept, context.ownerId, {
    name: context.name,
    role: context.role ?? undefined,
    lastActivityAt: decodeActivityAt(context.lastActivityAt) ?? undefined,
    picture: parseGroupPicture(context.picture),
    ...(typeof context.boosted === "boolean" ? { boosted: context.boosted } : {}),
  }), spaces);
  const families = Object.fromEntries(listed.map(({ ownerId }) => [id(ownerId), next.families[id(ownerId)]!]));
  const chatPreviews = spaces.chatPreviews && Object.fromEntries(
    Object.entries(spaces.chatPreviews).filter(([key]) => key === "personal" || Object.hasOwn(families, key)));
  return same(spaces.families, families) && same(spaces.chatPreviews, chatPreviews) ? spaces :
    { ...next, families, ...(chatPreviews ? { chatPreviews } : {}) };
}

export function keptGroupContexts(spaces: KeptSpaces): OwnerContext[] {
  return Object.entries(spaces.families).map(([ownerId, look]) => ({
    ownerId, kind: "family", name: look.name ?? "", role: look.role ?? null, lastActivityAt: look.lastActivityAt,
    ...(look.boosted === undefined ? {} : { boosted: look.boosted }),
  }));
}

export function keepGroupActivity(spaces: KeptSpaces, activity: GroupActivity | undefined) {
  if (!activity) return spaces;
  let next = spaces;
  for (const owner of Object.keys(spaces.families)) {
    const at = activity.get(owner);
    if (at !== undefined) next = keepFamily(next, owner, { lastActivityAt: new Date(at).toISOString() });
  }
  return next;
}

export function keepSpaceLastMessages(spaces: KeptSpaces, messages: ReadonlyMap<string, LastMessage | null>, reader?: string): KeptSpaces {
  const chatPreviews = { ...spaces.chatPreviews };
  for (const [key, message] of messages) {
    if (key === "personal" || Object.hasOwn(spaces.families, key))
      chatPreviews[key] = withServerLastMessage(chatPreviews[key] ?? {}, message);
  }
  const chatReader = reader ?? spaces.chatReader;
  return same(spaces.chatPreviews ?? {}, chatPreviews) && spaces.chatReader === chatReader ? spaces :
    { ...spaces, chatPreviews, ...(chatReader ? { chatReader } : {}) };
}

export function keepOwnSpaceMessages(spaces: KeptSpaces, owner: string | undefined, rows: readonly OutgoingCommand[], messages: readonly Message[]): KeptSpaces {
  const key = owner ? id(owner) : "personal";
  if (owner && !Object.hasOwn(spaces.families, key)) return spaces;
  const previous = spaces.chatPreviews?.[key] ?? {};
  const preview = withOwnSpaceMessages(previous, rows, messages);
  return same(previous, preview) ? spaces : { ...spaces, chatPreviews: { ...spaces.chatPreviews, [key]: preview } };
}

export const keptRole = (spaces: KeptSpaces, owner: string | undefined) =>
  owner ? spaces.families[id(owner)]?.role : undefined;

export function forgetFamily(spaces: KeptSpaces, owner: string): KeptSpaces {
  const { [id(owner)]: removed, ...families } = spaces.families;
  if (!removed) return spaces;
  const chatPreviews = { ...spaces.chatPreviews };
  delete chatPreviews[id(owner)];
  return { ...spaces, families, ...(spaces.chatPreviews ? { chatPreviews } : {}) };
}

export const isGroupId = (value: string) => /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value);

export function rememberGroupRecovery(spaces: KeptSpaces, owner: string): KeptSpaces {
  const key = id(owner);
  if (!isGroupId(key) || Object.hasOwn(spaces.recoveryGroups ?? {}, key)) return spaces;
  return { ...spaces, recoveryGroups: { ...spaces.recoveryGroups, [key]: spaces.families[key]?.name ?? "" } };
}

export function forgetGroupRecovery(spaces: KeptSpaces, owner: string): KeptSpaces {
  const { [id(owner)]: name, ...recoveryGroups } = spaces.recoveryGroups ?? {};
  return name === undefined ? spaces : { ...spaces, recoveryGroups };
}

export function keepJoinedFamily(spaces: KeptSpaces, family: Family): KeptSpaces {
  const joined = keepFamily(spaces, family.id, {
    name: family.name, role: family.role, count: family.members, picture: parseGroupPicture(family.picture),
    ...(typeof family.boosted === "boolean" ? { boosted: family.boosted } : {}),
  });
  return keepOwner(keepFlags(joined, { ready: true, switch: true }), family.id);
}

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
