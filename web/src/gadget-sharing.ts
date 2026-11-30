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
  if (share?.role === "member") return `Shared by ${share.owner.name}`;
  if (share?.role === "owner" && share.members > 0)
    return share.members === 1
      ? "Shared with 1 person"
      : `Shared with ${share.members} people`;
  return undefined;
}

export const inviteLine = (invite: GadgetInvite) =>
  `${invite.from.name} shared ${invite.gadget.name} with you`;

/** An active member by name, else the contact; a pending invite by its contact. */
export const memberTitle = (member: GadgetMember) =>
  member.status === "pending"
    ? `Invited · ${member.contact}`
    : member.name?.trim() || member.contact;

export const memberAction = (member: GadgetMember) =>
  member.status === "pending" ? "Cancel invite" : "Remove";

export const removeMemberTitle = (member: GadgetMember) =>
  `Remove ${member.name?.trim() || member.contact}?`;

export const removeMemberDescription = (gadgetName: string) =>
  `They lose access to ${gadgetName} and its conversation.`;

export const leaveTitle = (gadgetName: string) => `Leave ${gadgetName}?`;

export const leaveDescription = "You lose access to it and its conversation.";

export const shareTitle = (gadgetName: string) => `Share ${gadgetName}`;

export const shareHelp = (gadgetName: string) =>
  `They can talk to ${gadgetName}, use Live and control it. Only you can rename, share or remove it.`;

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
  invalid_contact:
    "Enter an email address or a phone number with its country code.",
  account_not_found: "No Impo account uses this phone number yet.",
  already_member: "They already use this gadget or have an invite.",
  member_limit: "A gadget can be shared with at most 10 people.",
  cannot_invite_self: "You already own this gadget.",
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
