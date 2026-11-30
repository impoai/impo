import { featureNames } from "./feature-names";
import { ApiError } from "./api/client";
import type { ConversationAccess, Message } from "./api/types";

// Family (contracts/family.md, contracts/family-everyday.md). The rules and copy follow iOS (FamilyText,
// FamilyRules, OwnerSwitchText and SettingsText) and Android.

/** A context the person can switch to; `ownerId` is the value for `Impo-Owner`. */
export interface OwnerContext {
  ownerId: string;
  kind: "personal" | "family";
  name: string;
  role: "owner" | "member" | null;
}
export interface FamilyPerson {
  userId: string;
  name: string;
  imageUrl: string | null;
  self: boolean;
}
export interface Family {
  id: string;
  name: string;
  /** The reader's role: "owner" is the Family owner. */
  role: "owner" | "member";
  owner: FamilyPerson;
  members: number;
  pending: number;
  createdAt: string;
  /** Whether the reader shares their location with the Family (contracts/family-everyday.md, Map). */
  sharesLocation?: boolean;
  /** How much of the reader's photo library they share with the Family; set on iPhone only (Photos). */
  photoSharing?: "off" | "chosen" | "recent" | "year" | "all";
}
export interface FamilyMember {
  id: string;
  status: "active" | "pending";
  role: "owner" | "member";
  person: FamilyPerson | null;
  contact: string | null;
  invitedAt: string | null;
  joinedAt: string | null;
  expiresAt: string | null;
}
export interface FamilyInvite {
  id: string;
  family: { name: string };
  from: FamilyPerson;
  invitedAt: string;
  expiresAt: string;
}
/** A new invite's one-time code (contracts/family-everyday.md, Invite codes). */
export interface InviteCode {
  value: string;
  expiresAt: string;
}
/** Who wrote a message or an item in a Family context; absent in Personal. */
export type Author =
  | {
      kind: "member";
      userId: string | null;
      name: string;
      imageUrl: string | null;
      self: boolean;
    }
  | { kind: "gadget"; pairingId: string; name: string; self: false };

/** `GET /family`: the Family the header names, else the first; `canCreate` is true for a super admin. */
export interface FamilyRead {
  family: Family | null;
  canCreate?: boolean;
  creationRequiresPro?: boolean;
}

export const NAME_LIMIT = 60;
/** contracts/family.md: at most 10 members and pending invites, the Family owner not counted. */
export const MEMBER_LIMIT = 10;

/** The Family feature is visible only when the profile says so; without it the app is unchanged. */
export const familyEnabled = (profile: { family?: boolean } | undefined) =>
  profile?.family === true;

/** "Create a Family" shows when the server says so: a super admin, also while in Families. */
export const canCreateFamily = (read: FamilyRead | undefined) => read?.canCreate === true;

/** Every Family in a context list, oldest first, as the server lists them; more than one only for a super admin. */
export const familyContexts = (contexts: OwnerContext[] | undefined) =>
  (contexts ?? []).filter((c) => c.kind === "family");

/** Whether the person may join a Family now: one each, except a super admin, who may be in several. */
export const mayJoin = (inFamily: boolean, canCreate: boolean) => !inFamily || canCreate;

export const sameOwner = (a: string | undefined, b: string | undefined) =>
  (a?.toLowerCase() ?? "") === (b?.toLowerCase() ?? "");

export const isOwnerUnavailable = (error: unknown) =>
  error instanceof ApiError &&
  error.status === 403 &&
  error.code === "owner_unavailable";

// --- The switch (contracts/family-everyday.md, One app, one owner at a time) -----------------------------------

export const switchText = {
  personal: "Personal",
  family: "Group",
  onlyYou: "Only you",
  setUp: "Set up your own Impo",
  create: "Create a group",
  settings: "Group settings",
};

/** The people count under a Family's name. */
export function peopleLine(count: number) {
  if (count === 0) return "Everyone in it";
  return count === 1 ? "1 person" : `${count} people`;
}

export function familyRow(inFamily: boolean, invite: FamilyInvite | undefined, canCreate: boolean): string | undefined {
  if (inFamily) return undefined;
  if (invite) return invitedBy(invite);
  return canCreate ? switchText.create : undefined;
}

/** Whether Main Chat's centre is the switch: someone in a Family, or who can start or join one. */
export function switchShown(input: {
  familyEnabled: boolean;
  inFamilyContext: boolean;
  families: number;
  invite: FamilyInvite | undefined;
  canCreate: boolean;
}) {
  if (!input.familyEnabled) return false;
  return input.inFamilyContext || input.families > 0 || familyRow(false, input.invite, input.canCreate) !== undefined;
}

export type SwitchRow =
  | { kind: "personal"; title: string; detail: string; selected: boolean }
  | { kind: "family"; id: string; title: string; detail: string; selected: boolean }
  | { kind: "setUp"; title: string }
  | { kind: "familyPage"; title: string }
  | { kind: "create"; title: string };

export function switchRows(input: {
  owner: string | undefined;
  familyOnly: boolean;
  /** The Families to switch to: the listed contexts, else the Family read, else the open one. */
  families: { id: string; name: string }[];
  /** The Family whose members `people` counts. */
  shownFamily: string | undefined;
  people: number;
  invite: FamilyInvite | undefined;
  canCreate: boolean;
}): SwitchRow[] {
  const rows: SwitchRow[] = [];
  if (!input.familyOnly)
    rows.push({ kind: "personal", title: switchText.personal, detail: switchText.onlyYou, selected: !input.owner });
  for (const family of input.families)
    rows.push({
      kind: "family",
      id: family.id,
      title: family.name,
      detail: sameOwner(family.id, input.shownFamily) ? peopleLine(input.people) : switchText.family,
      selected: sameOwner(family.id, input.owner),
    });
  if (input.familyOnly) rows.push({ kind: "setUp", title: switchText.setUp });
  const inFamily = input.families.length > 0;
  const row = familyRow(inFamily, input.invite, input.canCreate);
  if (row) rows.push({ kind: "familyPage", title: row });
  if (inFamily && input.canCreate) rows.push({ kind: "create", title: switchText.create });
  return rows;
}

export function familySettingsShown(
  owner: string | undefined,
  contexts: OwnerContext[] | undefined,
  kept: Family["role"] | undefined,
  read: Pick<Family, "id" | "role"> | null | undefined,
): boolean {
  if (!owner) return false;
  const listed = contexts ? familyContexts(contexts).find((c) => sameOwner(c.ownerId, owner))?.role : kept;
  const role = listed ?? (read && sameOwner(read.id, owner) ? read.role : undefined);
  return role === "owner";
}

/** A Family's picture in the top bar draws the first three faces of its look (contracts/family-everyday.md). */
export const SWITCH_FACES = 3;
/** The least the switch's name keeps on the bar's centre before the row moves between the buttons instead. */
export const SWITCH_MIN_NAME = 64;
export const SETTINGS_CLEARANCE = 8;

/** Where the switch's row sits: how far from the room's centre, and how wide it may be at most. */
export interface SwitchPlacement {
  offset: number;
  width: number;
}
/**
 * Where the switch's row sits (contracts/family-everyday.md, The switch's layout). It stays on the bar's centre, and
 * its name ends with "…" early enough that it keeps the clearance to the buttons on both sides of the centre. Only
 * when that leaves the name less than 64 px is it centred in the room between the buttons instead, as wide as the
 * room. `room` is the space between the buttons, a bar edge without a button counting as one at the bar's padding;
 * the switch's own 8 px padding is the clearance. `row` is the switch's width with its whole name, and `name` that
 * name's width.
 */
export function switchPlacement(
  bar: { left: number; width: number },
  room: { left: number; width: number },
  row: { width: number; name: number },
  settings = false,
): SwitchPlacement {
  const clearance = settings ? SETTINGS_CLEARANCE : 0;
  const space = { left: room.left + clearance, width: Math.max(0, room.width - 2 * clearance) };
  const offset = bar.left + bar.width / 2 - (space.left + space.width / 2);
  // The widest row the bar's centre holds between the buttons.
  const centred = Math.max(0, space.width - 2 * Math.abs(offset));
  // Half a pixel of slack: measured widths are rounded.
  if (row.width <= centred + 0.5) return { offset, width: centred };
  const name = centred - (row.width - row.name);
  return name >= SWITCH_MIN_NAME ? { offset, width: centred } : { offset: 0, width: space.width };
}

/** The Families the switch lists: the contexts, else the Family read, else the open one by its kept name. */
export function switchFamilies(
  contexts: OwnerContext[] | undefined,
  read: Family | null | undefined,
  owner: string | undefined,
  ownerName: string | undefined,
): { id: string; name: string }[] {
  const listed = familyContexts(contexts).map((c) => ({ id: c.ownerId, name: c.name }));
  if (listed.length) return listed;
  if (read) return [{ id: read.id, name: read.name }];
  if (owner) return [{ id: owner, name: ownerName ?? switchText.family }];
  return [];
}

// --- Navigation per owner -------------------------------------------------------------------------------------

export function spaceNavigation(inFamily: boolean) {
  return {
    main: inFamily ? ["/", "/gadgets", "/location", "/feed"] : ["/", "/gadgets", "/rewind", "/feed"],
    group: inFamily ? "Group space" : "Your space",
    space: ["/triggers", "/connections", "/photos"],
    photos: featureNames.photoRecap,
    dock: inFamily ? ["/", "/location", "/feed"] : ["/", "/rewind", "/feed"],
    rewind: !inFamily,
  };
}

/** A page that belongs to the other kind of space opens Main Chat instead. */
export function pageAvailable(path: string, inFamily: boolean) {
  if (path === "/rewind" || path.startsWith("/rewind/")) return !inFamily;
  if (path === "/location") return inFamily;
  return true;
}

// --- Names, people and roles -------------------------------------------------------------------------------------

export const familyText = {
  personal: "Personal",
  family: "Group",
  invalidName: "Enter a name of 1 to 60 characters.",
  codeInvite: "Invite with a code",
  inviteHint:
    "You get a code to send to one person, any way you like. They enter it in Impo and join, however they sign in. A code works once and lasts 14 days.",
  codeShownOnce:
    "This code is shown only now. If it gets lost, open Options beside the invite and choose New code.",
  unavailable: "This group is no longer available. You're back in Personal.",
  /** For someone with only a Family: there is no Personal space to be back in. */
  unavailableWithoutPersonal: "This group is no longer available.",
  familyLeft: "You're back in Personal.",
  dissolveTitle: "Delete this group?",
  deleteHint: "Deletes everything in the group for everyone in it.",
  about:
    "Everyone here shares one chat, Moments, gadgets and connections, and each message shows who sent it. Rewind and your Personal space stay only yours.",
  createIntro:
    "A group is an invite-only space with shared chat, Moments, gadgets and connections. Start one for your family. Your Personal space and Rewind stay yours.",
  sharedBilling:
    "Your Personal space and every group you own share the same subscription and weekly usage allowance.",
  /** Joining or creating a Family turns location sharing on (contracts/family-everyday.md, Map); the same copy as iOS and Android. */
  locationTitle: "Your location:",
  locationDetail: (family: string) =>
    `everyone in ${family} sees where you are when you open ${family} on your phone, and where you went while its Home is open. You can turn off Share my location in Group settings.`,
  dissolveWarning:
    "All Group Main Chat messages, Conversations, Memories, Rewinds, Gadgets, Connections and files will be deleted for every member. This cannot be undone.",
  leaveWarning: "You lose access at once. Everything you wrote stays in the group.",
  removeWarning: "They lose access at once. Everything they wrote stays in the group.",
  notInFamily: "You're not in a group.",
  noFamilyYet: "You're not in a group. When someone invites you, the invite shows here.",
  seatsFull: "A group can have up to 10 members and invites.",
  oneFamily: "Leave your current group before you join another.",
};

/**
 * Whether the person has their own Personal space to go back to: they set up Impo for themselves (`onboarded`).
 * Before this launch's profile answers, the device's kept state says whether they had only a Family (spaces.ts).
 */
export const hasPersonal = (profile: { onboarded: boolean } | undefined, keptFamilyOnly: boolean) =>
  profile ? profile.onboarded : !keptFamilyOnly;

/**
 * What the person is told when the open Family goes (contracts/family.md, Active context; iOS
 * AppModel.lostFamilyNotice): it is no longer available (403 `owner_unavailable`, the gate closed, or it is no longer
 * listed), or they left or deleted it. Someone with only a Family has no Personal space to go back to, so their
 * notice never says they are back in it; after leaving they get none.
 */
export function lostFamilyNotice(reason: "unavailable", personal: boolean): string;
export function lostFamilyNotice(reason: "left", personal: boolean): string | undefined;
export function lostFamilyNotice(reason: "unavailable" | "left", personal: boolean): string | undefined {
  if (reason === "left") return personal ? familyText.familyLeft : undefined;
  return personal ? familyText.unavailable : familyText.unavailableWithoutPersonal;
}

/**
 * The Families that refused this person during this launch (403 `owner_unavailable`), by ownerId in lower case
 * (contracts/family.md, Active context). Kept in memory only: a new launch or a sign-out forgets them.
 */
export type RefusedFamilies = ReadonlySet<string>;
export const noRefusals: RefusedFamilies = new Set();

/** After a 403 from `owner`: it is not entered by itself again in this launch. */
export function refuse(refused: RefusedFamilies, owner: string): RefusedFamilies {
  const id = owner.toLowerCase();
  return refused.has(id) ? refused : new Set([...refused, id]);
}

/** An explicit way in (the person's own switch, a join, an offer) takes the refusal away; a new 403 records it again. */
export function allow(refused: RefusedFamilies, owner: string): RefusedFamilies {
  const id = owner.toLowerCase();
  if (!refused.has(id)) return refused;
  const next = new Set(refused);
  next.delete(id);
  return next;
}

/**
 * The Family that someone with only a Family is put into by itself: the first listed, else the one read, never one
 * that refused during this launch, even while `/contexts` still lists it. Without this, such a Family would be left
 * and entered again without end. Undefined when there is none to enter.
 */
export function autoEnterFamily(
  contexts: OwnerContext[] | undefined,
  family: Pick<Family, "id"> | null | undefined,
  refused: RefusedFamilies,
): string | undefined {
  const open = (owner: string) => !refused.has(owner.toLowerCase());
  return familyContexts(contexts).find((c) => open(c.ownerId))?.ownerId ?? (family && open(family.id) ? family.id : undefined);
}

export const expires = (date: string) => `Expires ${date}`;
export const open = (name: string) => `Open ${name}`;
export const joinedOffer = (name: string) => `You're in ${name}. Open it now, or later from the top of Main Chat.`;
/** The member list's heading: the people who joined, without invites that still wait. */
export const people = (count: number) => (count === 1 ? "1 person" : `${count} people`);
export const invitedBy = (invite: FamilyInvite) => `${invite.from.name} invited you to ${invite.family.name}`;

// What a page says while a Family is open, where the person could otherwise share something without knowing.
export const connectionsNote = (family: string) =>
  `Connections made here belong to ${family}. Everyone in it can ask the agent to use them, also an account you connect yourself.`;
export const loginsNote = (family: string) =>
  `These logins belong to ${family}. Its agent can sign in with them for anyone in the group.`;
export const photosNote = (family: string) => `Only you see your photos. ${family} and its agent never do.`;
export const agentNote = (family: string) =>
  `This agent belongs to ${family}. Everyone in the group talks to it, and a change here changes it for all of you.`;
export const aboutNote = (family: string) =>
  `What the agent knows about ${family}. Everyone in the group can read and correct it. Your name, languages and city under Profile stay your own.`;

/** Settings rows that follow the open space (iOS SettingsText). */
export const settingsText = {
  about: (family?: string) => (family ? `About ${family}` : "About you"),
  aboutDetail: (agent: string, family?: string) =>
    family
      ? `What ${agent} knows about the group, shared with everyone in it, and your own name and languages`
      : `What ${agent} knows about you, your languages and your saved logins`,
  linksDetail: (family?: string) =>
    family ? "Public links to the group's replies, Rewinds and posts" : "Replies, Rewinds and posts you made public",
  agent: (family?: string) => (family ? "Group agent" : "Your agent"),
  agentNameQuestion: (family?: string) =>
    family ? "What should the group call its agent?" : "What should I call your agent?",
  aboutIntro: (agent: string, family?: string) =>
    family ? aboutNote(family) : `What ${agent} understands about you. Correct anything that is wrong.`,
  /** "The Smiths · 3 people", or what the person can do without a Family. */
  familyDetail: (family: Family | null | undefined, invites: number, canCreate: boolean) =>
    family
      ? `${family.name} · ${people(family.members)}`
      : invites
        ? "You have a group invite"
        : canCreate
          ? "Create a group to share a chat, Moments and gadgets"
          : "Join a group with an invite code",
};

/** The server's rule (contracts/family.md): 1–60 characters after trimming, no NUL. */
export function validName(raw: string): string | undefined {
  const name = raw.trim();
  return name && [...name].length <= NAME_LIMIT && !name.includes("\0") ? name : undefined;
}

/** "Ada Lovelace" → "AL"; one word → its first letter; nothing → "?". */
export function initials(name: string) {
  const words = name.split(/\s+/).filter((word) => /^[\p{L}\p{N}]/u.test(word));
  const letters = words.slice(0, 2).map((word) => [...word][0]!.toUpperCase());
  return letters.length ? letters.join("") : "?";
}

const isOwnerRow = (member: FamilyMember) => member.role === "owner";
/** Only the Family owner invites. */
export const canInvite = (family: Family | null | undefined) => family?.role === "owner";
/** The Family owner removes members and cancels invites; nobody removes the Family owner or themselves. */
export const canRemove = (member: FamilyMember, family: Family | null | undefined) =>
  family?.role === "owner" && !isOwnerRow(member) && member.person?.self !== true;
export const canLeave = (family: Family | null | undefined) => !!family && family.role !== "owner";
export const canDissolve = (family: Family | null | undefined) => family?.role === "owner";
/** Members and pending invites the Family owner may still add. */
export const seatsLeft = (members: FamilyMember[]) =>
  Math.max(0, MEMBER_LIMIT - members.filter((m) => !isOwnerRow(m)).length);

/** A member row's name: the person, the contact an invite went to, else a code invite. */
export function memberTitle(member: FamilyMember): string {
  if (member.person) return member.person.name;
  return member.contact ?? familyText.codeInvite;
}
export function memberDetail(member: FamilyMember, formatDate = shortDate) {
  if (member.status === "pending" && member.expiresAt) {
    const date = formatDate(member.expiresAt);
    if (date) return expires(date);
  }
  if (isOwnerRow(member)) return "Group owner";
  return member.status === "pending" ? "Invited" : "Member";
}
export function shortDate(iso: string) {
  const at = Date.parse(iso);
  return Number.isFinite(at) ? new Date(at).toLocaleDateString(undefined, { month: "short", day: "numeric", year: "numeric" }) : "";
}

/**
 * What the Family owner sends to the person they invite, in any app. It has to make sense on its own to someone
 * who has never heard of Impo.
 */
export function inviteMessage(from: string, family: string, code: string, expiresOn?: string) {
  const who = from.trim();
  return [
    `${who ? `${who} invited you` : "You're invited"} to join “${family}” on Impo. Your group has a shared chat, Moments and an agent.`,
    "",
    `Tap to join: ${inviteLink(code)}`,
    "",
    `No Impo yet? The link shows how to get it. Then open Impo: it finds this invite, or tap “I have an invite code” and type ${code}.`,
    "Sign in any way: phone number, Apple, Google or email.",
    "",
    `The code works once${expiresOn ? ` and is good until ${expiresOn}` : ""}.`,
  ].join("\n");
}
/** Every code also has a link (contracts/family-everyday.md, Invite links). */
export const inviteLink = (code: string) => `https://impo.ai/join/${code}`;

const familyErrors: Record<string, string> = {
  invalid_name: familyText.invalidName,
  family_owner_only: "Only the group owner can do that.",
  // Only what is true for everyone: the notice that comes with the switch says where the person is now.
  owner_unavailable: familyText.unavailableWithoutPersonal,
  not_found: "This is no longer available.",
  family_exists: "You're already in a group.",
  already_member: "That person is already in the group or has an invite.",
  already_in_family: "You're already in a group. Leave it before you join another.",
  member_limit: familyText.seatsFull,
  family_owner_cannot_leave: "The group owner can't leave. Delete the group instead.",
  family_owner: "You own a group. Delete it in Settings > Group before you delete your account.",
  already_family_gadget: "This gadget already belongs to the group.",
  family_gadget: "Group gadgets can't be shared person to person.",
  family_unavailable: "Group is unavailable right now. Please try again.",
  family_required: "Open the group first, then try again.",
};

/** The message for a Family error by its code; any other error shows the server's message. */
export function familyErrorMessage(error: unknown, fallback = "Something went wrong. Please try again."): string {
  if (error instanceof ApiError) {
    if (familyErrors[error.code]) return familyErrors[error.code]!;
    if (!error.status) return "Couldn't reach Impo. Check your connection and try again.";
    return error.message || fallback;
  }
  return error instanceof Error ? error.message : fallback;
}

/**
 * Whether the Family page waits for the profile instead of showing a failed Family read. Every Family route answers
 * 404 outside the gate, so a 404 means the gate may have closed: a leave, a removal, a declined, cancelled or expired
 * invite, a dissolve. The page re-reads the profile (`family`) and waits until a read newer than the 404 has finished;
 * a closed gate then hides the page, and an open one shows the error with Try again (contracts/family.md, Feature gate).
 */
export function confirmingFamilyGate(
  error: unknown,
  errorAt: number,
  profile: { dataUpdatedAt: number; errorUpdatedAt: number; isFetching: boolean },
): boolean {
  if (!(error instanceof ApiError && error.status === 404 && error.code === "not_found")) return false;
  return profile.isFetching || Math.max(profile.dataUpdatedAt, profile.errorUpdatedAt) < errorAt;
}

/** A repeated dissolve answers 404 once the first one finished, which is the outcome the person asked for. */
export const isDissolveFinished = (error: unknown) =>
  error instanceof ApiError && error.status === 404 && error.code === "not_found";

/** Account deletion by a Family owner (contracts/family.md, Account deletion). */
export const isFamilyOwnerDeletion = (error: unknown) =>
  error instanceof ApiError && error.status === 409 && error.code === "family_owner";

// --- Authorship ---------------------------------------------------------------------------

/** Any author on the wire; older shapes (gadget sharing) carry only the name and `self`. */
type AuthorLike = { name: string; self: boolean };

/**
 * The label beside content someone else wrote: the member's name or the gadget's. The reader's
 * own content, agent replies and everything in Personal have no author and so no label.
 */
export function authorLabel(author: AuthorLike | undefined | null): string | undefined {
  if (!author || author.self !== false || typeof author.name !== "string")
    return undefined;
  return author.name.trim() || undefined;
}

/** Someone else's message, drawn on the left with this picture and name. */
export type OthersAuthor = {
  kind: "member" | "gadget";
  name: string;
  /** A member's picture; null shows their initials. */
  imageUrl: string | null;
};

/**
 * Which side a typed message is on (contracts/family.md, Others' messages on the left): someone else's
 * message, a member's or a gadget's, answers its author and goes on the left with their picture and name;
 * the reader's own messages, agent replies and everything in Personal answer undefined and keep their
 * side. Gadget sharing's author carries only the name and `self`, so it counts only while the gadget's
 * conversation is shared (`access`); a member there shows their initials.
 */
export function othersAuthor(
  message: Message,
  access: ConversationAccess | undefined,
): OthersAuthor | undefined {
  const author = message.author;
  if (message.role !== "user" || !author || (!access && !author.kind)) return undefined;
  const name = authorLabel(author);
  if (!name) return undefined;
  return author.kind === "gadget"
    ? { kind: "gadget", name, imageUrl: null }
    : { kind: "member", name, imageUrl: author.imageUrl ?? null };
}

/** "Started by Alice", for a list row someone else started. */
export const startedBy = (author: AuthorLike | undefined | null) => {
  const name = authorLabel(author);
  return name ? `Started by ${name}` : undefined;
};

/**
 * "Recorded by Alice": who recorded someone else's Family Rewind, in its list row and its detail header alike.
 * The same copy as iOS and Android (contracts/family.md, Authorship).
 */
export const recordedBy = (author: AuthorLike | undefined | null) => {
  const name = authorLabel(author);
  return name ? `Recorded by ${name}` : undefined;
};

// --- Gadgets ------------------------------------------------------------------------------

export const moveGadgetLabel = (family: Pick<Family, "name">) =>
  `Move to ${family.name}`;
export const moveGadgetTitle = (
  gadget: { name: string },
  family: Pick<Family, "name">,
) => `Move ${gadget.name} to ${family.name}?`;
export const moveGadgetDescription = (
  gadget: { name: string },
  family: Pick<Family, "name">,
) =>
  `Everyone in ${family.name} can use and manage ${gadget.name}, and its agent knows the group's context. It stays paired. People you shared it with lose access, its earlier conversation stays in Personal, and you cannot move it back.`;

const moveErrors: Record<string, string> = {
  not_found: "Only the person who paired this gadget can move it.",
  owner_unavailable: "You are no longer in this group.",
  already_family_gadget: "This gadget is already in the group.",
};
export function moveGadgetError(error: unknown): string {
  if (error instanceof ApiError && moveErrors[error.code])
    return moveErrors[error.code]!;
  return familyErrorMessage(error);
}

// --- Call -------------------------------------------------------------------------------------------------------

/** v1: a Call writes to the person's own Main Chat, so it is offered only in Personal (the server answers 404 in a Family). */
export const callAvailable = (owner: string | undefined) => !owner;
