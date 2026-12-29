import { t } from "./i18n/runtime";
import { ApiError } from "./api/client";
import type {
  ConversationAccess,
  Gadget,
  GadgetInvite,
  GadgetMember,
} from "./api/types";

// Gadget sharing (contracts/gadget-sharing.md). The copy is the same on iOS, Android and Web.

/** A gadget someone else owns and shared with this account. */
export const isGadgetMember = (gadget?: Gadget) =>
  gadget?.share?.role === "member";

/** The list subtitle: who shared a member's gadget, or how many people use an owner's. */
export function gadgetShareLabel(gadget: Gadget): string | undefined {
  const share = gadget.share;
  if (share?.role === "member") return t("gadgetSharing.sharedByName", { name: share.owner.name });
  if (share?.role === "owner" && share.members > 0)
    return t("gadgetSharing.sharedCount", { count: share.members });
  return undefined;
}

export const inviteLine = (invite: GadgetInvite) =>
  `${invite.from.name} shared ${invite.gadget.name} with you`;

/** An active member by name, else the contact; a pending invite by its contact. */
export const memberTitle = (member: GadgetMember) =>
  member.status === "pending"
    ? t("gadgetSharing.invitedContact", { contact: member.contact })
    : member.name?.trim() || member.contact;

export const memberAction = (member: GadgetMember) =>
  member.status === "pending" ? t("gadgetSharing.cancelInvite") : t("familySettings.remove");

export const removeMemberTitle = (member: GadgetMember) =>
  t("gadgetSharing.removeValue", { value: member.name?.trim() || member.contact });

export const removeMemberDescription = (gadgetName: string) =>
  t("gadgetSharing.theyLoseAccessGadgetnameIts", { gadgetName });

export const leaveTitle = (gadgetName: string) => t("gadgetSharing.leaveGadgetname", { gadgetName });

export const leaveDescription = () => t("gadgetSharing.youLoseAccessItsTask");

export const shareTitle = (gadgetName: string) => t("gadgetSharing.shareGadgetname", { gadgetName });

export const shareHelp = (gadgetName: string) =>
  t("gadgetSharing.theyCanTalkGadgetnameUse", { gadgetName });

/** What the invite field sends: an email when it has "@", else a phone number without spaces. */
export function inviteBody(
  input: string,
): { email: string } | { phone: string } | undefined {
  const text = input.trim();
  if (!text) return undefined;
  if (text.includes("@")) return { email: text };
  const phone = text.replace(/\s+/g, "");
  return phone ? { phone } : undefined;
}

const inviteErrors: Record<string, string> = {
  get invalid_contact() { return t("gadgetSharing.enterEmailAddressOrPhone"); },
  get account_not_found() { return t("gadgetSharing.noImpoAccountUsesThis"); },
  get already_member() { return t("gadgetSharing.theyAlreadyUseThisGadget"); },
  get member_limit() { return t("gadgetSharing.gadgetCanBeSharedWith"); },
  get cannot_invite_self() { return t("gadgetSharing.youAlreadyOwnThisGadget"); },
};

/** The invite error by its code; any other error shows the server's message. */
export function inviteErrorMessage(error: unknown): string {
  if (error instanceof ApiError && inviteErrors[error.code])
    return inviteErrors[error.code]!;
  return error instanceof Error ? error.message : String(error);
}

/** A member cannot attach files in a shared gadget's conversation; the owner can. */
export const canAttachIn = (
  access: ConversationAccess | undefined,
  gadget: Gadget | undefined,
) => access?.role !== "member" && !isGadgetMember(gadget);
