import { interfaceLanguage, t } from "./i18n/runtime";
import { ApiError } from "./api/client";
import type { ConversationAccess, Message } from "./api/types";
import type { GroupActivity } from "./group-activity";
import type { LastMessage } from "./space-last-message";
import type { GroupPicture } from "./group-picture";

// Family (contracts/family.md, contracts/family-everyday.md). The rules and copy follow iOS (FamilyText,
// FamilyRules, OwnerSwitchText and SettingsText) and Android.

export type FamilyRole = "owner" | "admin" | "member";
/** A context the person can switch to; `ownerId` is the value for `Impo-Owner`. */
export interface OwnerContext {
  ownerId: string;
  kind: "personal" | "family";
  name: string;
  role: FamilyRole | null;
  lastActivityAt?: string | null;
  lastMessage?: LastMessage | null;
  picture?: GroupPicture | null;
  boosted?: boolean;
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
  role: FamilyRole;
  owner: FamilyPerson;
  members: number;
  memberLimit?: number;
  pending: number;
  createdAt: string;
  /** Whether the reader shares their location with the Family (contracts/family-everyday.md, Map). */
  sharesLocation?: boolean;
  /** How much of the reader's photo library they share with the Family; set on iPhone only (Photos). */
  photoSharing?: "off" | "chosen" | "recent" | "year" | "all";
  muted?: boolean;
  picture?: GroupPicture | null;
  boosted: boolean;
  boosts: number;
}
export interface FamilyMember {
  id: string;
  status: "active" | "pending";
  role: FamilyRole;
  boosts: number;
  person: FamilyPerson | null;
  contact: string | null;
  invitedAt: string | null;
  joinedAt: string | null;
  expiresAt: string | null;
  delivery?: "app" | "email" | "text" | null;
}
export interface FamilyInvite {
  id: string;
  family: { name: string };
  from: FamilyPerson;
  invitedAt: string;
  expiresAt: string;
}
export interface GroupCode {
  value: string;
  link: string;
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

export interface FamilyRead {
  family: Family | null;
  canCreate?: boolean;
}

export function groupInviteRequired(role: Family["role"] | undefined, count: number | undefined) {
  return role === "owner" && count !== undefined && count < 2;
}

export function groupMemberCount(
  kept: number | undefined,
  summary?: { count: number; at: number },
  roster?: { members: FamilyMember[]; at: number },
) {
  if (roster && (!summary || roster.at >= summary.at)) return activeMembers(roster.members).length;
  return summary?.count ?? kept;
}

export const NAME_LIMIT = 60;
export const MEMBER_LIMIT = 100;

/** The Family feature is visible only when the profile says so; without it the app is unchanged. */
export const familyEnabled = (profile: { family?: boolean } | undefined) =>
  profile?.family === true;

export const familyContexts = (contexts: OwnerContext[] | undefined) =>
  (contexts ?? []).filter((c) => c.kind === "family");


export const sameOwner = (a: string | undefined, b: string | undefined) =>
  (a?.toLowerCase() ?? "") === (b?.toLowerCase() ?? "");

export const isOwnerUnavailable = (error: unknown) =>
  error instanceof ApiError &&
  error.status === 403 &&
  error.code === "owner_unavailable";

// --- The switch (contracts/family-everyday.md, One app, one owner at a time) -----------------------------------

export const switchText = {
  get personal() { return t("family.personal"); },
  get family() { return t("settings.group"); },
  get onlyYou() { return t("family.onlyYou"); },
  get setUp() { return t("family.setYourOwnImpo"); },
  get create() { return t("circle.create"); },
  get settings() { return t("spaceMore.groupInfo"); },
};

/** The people count under a Family's name. */
export function peopleLine(count: number) {
  if (count === 0) return t("family.everyone");
  return t("family.people", { count });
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
  groupActivity?: GroupActivity;
  peopleOf?: (family: string) => number | undefined;
  invite: FamilyInvite | undefined;
  canCreate: boolean;
}): SwitchRow[] {
  const rows: SwitchRow[] = [];
  if (!input.familyOnly)
    rows.push({ kind: "personal", title: switchText.personal, detail: switchText.onlyYou, selected: !input.owner });
  const activity = (id: string) => input.groupActivity?.get(id.toLowerCase()) ?? -Infinity;
  const families = [...input.families].sort((a, b) => {
    const first = activity(a.id);
    const second = activity(b.id);
    return first === second ? 0 : second - first;
  });
  for (const family of families) {
    const people = input.peopleOf?.(family.id);
    rows.push({
      kind: "family",
      id: family.id,
      title: family.name,
      detail: people === undefined ? switchText.family : peopleLine(people),
      selected: sameOwner(family.id, input.owner),
    });
  }
  if (input.familyOnly) rows.push({ kind: "setUp", title: switchText.setUp });
  const inFamily = input.families.length > 0;
  const row = familyRow(inFamily, input.invite, input.canCreate);
  if (row) rows.push({ kind: "familyPage", title: row });
  if (input.canCreate && row !== switchText.create) rows.push({ kind: "create", title: switchText.create });
  return rows;
}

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

/** A page that belongs to the other kind of space opens Main Chat instead. */
export function pageAvailable(path: string, inFamily: boolean) {
  if (path === "/rewind/start") return true;
  if (path === "/rewind" || path.startsWith("/rewind/")) return !inFamily;
  if (path === "/location" || path === "/toymix") return inFamily;
  if (path === "/feed") return false;
  return true;
}

// --- Names, people and roles -------------------------------------------------------------------------------------

export const familyText = {
  get personal() { return t("family.personal"); },
  get family() { return t("settings.group"); },
  get invalidName() { return t("family.enterName160Characters"); },
  /** For someone with only a Family: there is no Personal space to be back in. */
  get unavailableWithoutPersonal() { return t("family.thisGroupNoLongerAvailable2"); },
  get dissolveTitle() { return t("family.deleteThisGroup"); },
  get about() { return t("groupRules.sharedChat"); },
  get dissolveWarning() { return t("groupRules.delete"); },
  get leaveWarning() { return t("family.youLoseAccessAtOnce"); },
  get removeWarning() { return t("family.theyLoseAccessAtOnce"); },
  get notInFamily() { return t("family.youReNotGroup"); },
  get noFamilyYet() { return t("family.youReNotGroupWhen"); },
  get seatsFull() { return t("family.thisGroupFullGroupCan"); },
};

/**
 * Whether the person has their own Personal space to go back to: they set up Impo for themselves (`onboarded`).
 * Before this launch's profile answers, the device's kept state says whether they had only a Family (spaces.ts).
 */
export const hasPersonal = (profile: { onboarded: boolean } | undefined, keptFamilyOnly: boolean) =>
  profile ? profile.onboarded : !keptFamilyOnly;

export function lostFamilyNotice(reason: "unavailable"): string;
export function lostFamilyNotice(reason: "left"): undefined;
export function lostFamilyNotice(reason: "unavailable" | "left"): string | undefined {
  return reason === "left" ? undefined : familyText.unavailableWithoutPersonal;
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

export function autoEnterFamily(
  contexts: OwnerContext[] | undefined,
  family: Pick<Family, "id"> | null | undefined,
  refused: RefusedFamilies,
): string | undefined {
  const open = (owner: string) => !refused.has(owner.toLowerCase());
  if (contexts) return familyContexts(contexts).find((c) => open(c.ownerId))?.ownerId;
  return family && open(family.id) ? family.id : undefined;
}

export const expires = (date: string) => t("family.expiresDate", { date });
export const open = (name: string) => t("family.openName", { name });
export const joinedOffer = (name: string) => t("family.youReNameOpenNow", { name });
/** The member list's heading: the people who joined, without invites that still wait. */
export const people = (count: number) => t("family.people", { count });
export const invitedBy = (invite: FamilyInvite) => t("family.invitedBy", { person: invite.from.name, group: invite.family.name });

// What a page says while a Family is open, where the person could otherwise share something without knowing.
export const connectionsNote = () => t("groupRules.connections");
export const loginsNote = () => t("groupRules.logins");
export const photosNote = (family: string) => t("family.onlyYouSeeYourPhotos", { family });
export const aboutNote = () => t("groupRules.knowledge");

/** Settings rows that follow the open space (iOS SettingsText). */
export const settingsText = {
  about: (family?: string) => (family ? t("family.aboutFamily", { family }) : t("family.aboutYou")),
  aboutDetail: (agent: string, family?: string) =>
    family
      ? t("groupRules.knowledge")
      : t("family.whatAgentKnowsAboutYou", { agent }),
  linksDetail: (family?: string) =>
    family ? t("family.publicLinksGroupSReplies") : t("family.repliesRewindsPostsYouMade"),
  agent: (family?: string) => (family ? t("family.groupAgent") : t("family.yourAgent")),
  aboutIntro: (agent: string, family?: string) =>
    family ? aboutNote() : t("family.whatAgentUnderstandsAboutYou", { agent }),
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
export const isManager = (role: FamilyRole | null | undefined) => role === "owner" || role === "admin";
export const canInvite = (family: Family | null | undefined) => isManager(family?.role);
const isOtherMember = (member: FamilyMember) =>
  member.status === "active" && !isOwnerRow(member) && member.person?.self !== true;
export const canRemove = (member: FamilyMember, family: Family | null | undefined) =>
  isManager(family?.role) && isOtherMember(member);
export const canChangeRole = canRemove;
export const canTransferTo = (member: FamilyMember, family: Family | null | undefined) =>
  family?.role === "owner" && isOtherMember(member);
export const canDissolve = (family: Family | null | undefined) => family?.role === "owner";

export const activeMembers = (members: FamilyMember[]) => members.filter((member) => member.status === "active");
export const pendingMembers = (members: FamilyMember[]) => members.filter((member) => member.status === "pending")
  .sort((a, b) => (b.invitedAt ?? "").localeCompare(a.invitedAt ?? ""));

export const memberTitle = (member: FamilyMember) => member.person?.name || t("family.impoUser");
export const pendingTitle = (member: FamilyMember) => member.person?.name || member.contact || t("family.impoUser");
export const memberDetail = (member: FamilyMember) =>
  member.status === "pending" ? t("family.invited") : isOwnerRow(member) ? t("family.groupOwner")
    : member.role === "admin" ? t("family.admin") : t("family.member");

export function withMemberRole(members: FamilyMember[], changed: FamilyMember) {
  return members.map((member) => member.id === changed.id ? { ...member, ...changed } : member);
}
export function shortDate(iso: string) {
  const at = Date.parse(iso);
  return Number.isFinite(at) ? new Date(at).toLocaleDateString(interfaceLanguage(), { month: "short", day: "numeric", year: "numeric" }) : "";
}

const familyErrors: Record<string, string> = {
  get invalid_name() { return familyText.invalidName; },
  // Only what is true for everyone: the notice that comes with the switch says where the person is now.
  get owner_unavailable() { return familyText.unavailableWithoutPersonal; },
  get not_found() { return t("family.thisNoLongerAvailable"); },
  get family_exists() { return t("family.youReAlreadyGroup"); },
  get already_member() { return t("family.thatPersonAlreadyGroupOr"); },
  get already_in_family() { return t("familyJoin.youReAlreadyGroupLeave"); },
  get family_creation_limit() { return t("family.youCanOwn5Groups"); },
  member_limit: familyText.seatsFull,
  get family_owner() { return t("family.youOwnGroupDeleteSettings"); },
  get already_family_gadget() { return t("family.thisGadgetAlreadyBelongsGroup"); },
  get family_gadget() { return t("family.groupGadgetsCanTBe"); },
  get family_unavailable() { return t("family.groupUnavailableRightNowPlease"); },
  get family_required() { return t("family.openGroupFirstThenTry"); },
};

/** The message for a Family error by its code; any other error shows the server's message. */
export function familyErrorMessage(error: unknown, fallback = t("family.somethingWentWrongPleaseTry")): string {
  if (error instanceof ApiError) {
    if (error.code === "family_owner_only")
      return error.message && error.message !== t("client.requestCouldNotComplete") ? error.message : t("family.onlyManagerCanDo");
    if (familyErrors[error.code]) return familyErrors[error.code]!;
    if (!error.status) return t("family.couldnTReachImpoCheck");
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
  return name ? t("family.startedByName", { name }) : undefined;
};

/**
 * "Recorded by Alice": who recorded someone else's Family Rewind, in its list row and its detail header alike.
 * The same copy as iOS and Android (contracts/family.md, Authorship).
 */
export const recordedBy = (author: AuthorLike | undefined | null) => {
  const name = authorLabel(author);
  return name ? t("family.recordedByName", { name }) : undefined;
};

// --- Gadgets ------------------------------------------------------------------------------

const moveErrors: Record<string, string> = {
  get not_found() { return t("family.onlyPersonWhoPairedThis"); },
  get owner_unavailable() { return t("family.youAreNoLongerThis"); },
  get already_family_gadget() { return t("family.thisGadgetAlreadyGroup"); },
};
export function moveGadgetError(error: unknown): string {
  if (error instanceof ApiError && moveErrors[error.code])
    return moveErrors[error.code]!;
  return familyErrorMessage(error);
}

// --- Call -------------------------------------------------------------------------------------------------------

/** v1: a Call writes to the person's own Main Chat, so it is offered only in Personal (the server answers 404 in a Family). */
export const callAvailable = (owner: string | undefined) => !owner;
