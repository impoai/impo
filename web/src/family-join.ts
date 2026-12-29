import { debugFetch } from "./network-debug";
import { interfaceLanguage, t } from "./i18n/runtime";
import { acceptLanguage } from "./i18n/runtime";
import { ApiError, apiErrorMessage, type ImpoClient } from "./api/client";
import type { Family, FamilyPerson } from "./family";

// Joining a Family with an invite code (contracts/family-everyday.md, Invite codes and Invite links). The code is
// only an invitation: it shows who invited the person and to which Family. The person then signs in the way the app
// always signs people in, and whoever is signed in joins. The rules and copy are iOS FamilyEverydayRules and
// FamilyJoinFlow.

/** `POST /family/codes/check`: who invited the person, to which Family, and who is in it. */
export interface CodeInvite {
  family: { name: string; people: { name: string; imageUrl: string | null }[] };
  from: FamilyPerson;
  expiresAt: string;
}

export const CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";

/** The code a person typed or pasted, as `XXXX-XXXX`; undefined until it is 8 letters of the alphabet. */
export function normalizedCode(raw: string): string | undefined {
  const code = raw.toUpperCase().replace(/[\s-]/g, "");
  if (code.length !== 8 || [...code].some((letter) => !CODE_ALPHABET.includes(letter))) return undefined;
  return `${code.slice(0, 4)}-${code.slice(4)}`;
}

/**
 * The invite code in an app address the invite page links to, `/app?join=ABCD-EF23` (contracts/family-everyday.md,
 * Invite links), and the address without it; undefined when the address has no `join`. A malformed code is dropped.
 */
export function joinFromAddress(href: string): { code: string | undefined; address: string } | undefined {
  const url = new URL(href);
  const raw = url.searchParams.get("join");
  if (raw === null) return undefined;
  url.searchParams.delete("join");
  return { code: normalizedCode(raw), address: `${url.pathname}${url.search}${url.hash}` };
}

/** The code in an invite link, `https://impo.ai/join/ABCD-EF23`; undefined for any other address. */
export function inviteCodeIn(href: string): string | undefined {
  let url: URL;
  try {
    url = new URL(href);
  } catch {
    return undefined;
  }
  if (url.protocol !== "https:" || !["impo.ai", "www.impo.ai"].includes(url.hostname)) return undefined;
  const parts = url.pathname.split("/").filter(Boolean);
  return parts.length === 2 && parts[0] === "join" ? normalizedCode(decodeURIComponent(parts[1]!)) : undefined;
}

/** What the field shows while typing: up to 8 letters, the dash after the fourth. */
export function codeFieldText(raw: string): string {
  const letters = [...raw.toUpperCase()].filter((letter) => CODE_ALPHABET.includes(letter)).slice(0, 8).join("");
  return letters.length > 4 ? `${letters.slice(0, 4)}-${letters.slice(4)}` : letters;
}

/** The first code-shaped run in pasted text (an email or message), if any. */
export function codeIn(text: string): string | undefined {
  const found = /\b([A-HJ-KM-NP-Z2-9]{4})[\s-]?([A-HJ-KM-NP-Z2-9]{4})\b/i.exec(text);
  return found ? normalizedCode(found[0]) : undefined;
}

/**
 * The invite in text copied from another app: an invite link, or "Impo" next to a code written `XXXX-XXXX` in
 * capitals. Ordinary words are never taken for a code.
 */
export function copiedInvite(text: string): string | undefined {
  const link = /https:\/\/(www\.)?impo\.ai\/join\/[A-Za-z0-9-]+/i.exec(text);
  const fromLink = link ? inviteCodeIn(link[0]) : undefined;
  if (fromLink) return fromLink;
  if (!/impo/i.test(text)) return undefined;
  const code = /\b[A-HJKMNP-Z2-9]{4}-[A-HJKMNP-Z2-9]{4}\b/.exec(text);
  return code ? normalizedCode(code[0]) : undefined;
}

/** What a Paste of the clipboard finds: a copied invite, any code-shaped run, else the text as a code. */
export const pastedCode = (text: string) => copiedInvite(text) ?? codeIn(text) ?? normalizedCode(text);

export const joinText = {
  get title() { return t("app.joinGroup"); },
  get intro() { return t("familyJoin.gotInvitePasteCodeFrom"); },
  get codePreview() { return t("familyJoin.codeShowsWhoInvitedYou"); },
  get notACode() { return t("familyJoin.whatYouCopiedIsnT"); },
  get codeShape() { return t("familyJoin.inviteCodeHas8Letters"); },
  get consentTitle() { return t("familyJoin.impoUsesAi"); },
  consentSummary: (family: string) =>
    t("familyJoin.whenYouAllowAiWhat", { family }),
  get consentRecipients() { return t("familyJoin.theyGoServicesThatRun"); },
  get consentWithdraw() { return t("familyJoin.thisAppliesYourImpoAccount"); },
  allowed: (family: string) =>
    t("familyJoin.youAllowedAiProcessingFamily", { family }),
};

const messages: Record<string, string> = {
  get invalid_code() { return t("familyJoin.thatIsnTInviteCode"); },
  get code_not_found() { return t("familyJoin.thatCodeDoesnTMatch"); },
  get code_expired() { return t("familyJoin.thisCodeHasExpiredAsk"); },
  get already_in_this_family() { return t("familyJoin.youReAlreadyThisGroup"); },
  get already_in_family() { return t("familyJoin.youReAlreadyGroupLeave"); },
  get rate_limited() { return t("familyJoin.tooManyTriesWaitFew"); },
  get ai_consent_required() { return t("familyJoin.allowAiProcessingJoinGroup"); },
};
export function joinMessage(error: unknown, invite?: CodeInvite): string {
  if (error instanceof ApiError && error.code === "member_limit")
    return invite ? t("familyJoin.nameFullAskName2Make", { name: invite.family.name, name2: invite.from.name }) : t("familyJoin.thisGroupFullAskOwner");
  if (error instanceof ApiError && messages[error.code]) return messages[error.code]!;
  if (error instanceof ApiError && !error.status) return t("familyJoin.couldnTCheckCodeCheck");
  return error instanceof Error ? error.message : String(error);
}

/** "Mei, Lin and David" from a list of names. */
export function names(list: string[]): string {
  return new Intl.ListFormat(interfaceLanguage()).format(list);
}
/** "Mei and David are in The Lins." */
export const inLine = (list: string[], family: string) =>
  list.length ? t("familyJoin.peopleIn", { count: list.length, names: names(list), group: family }) : "";

export async function redeemCode(api: ImpoClient, code: string, signal?: AbortSignal): Promise<Family> {
  const { family } = await api.mutate<{ family: Family }>("/family/codes/redeem", { code }, "POST", signal);
  return family;
}

/** Checks a code before anyone signs in: no account and no token are sent. */
export async function checkCode(
  code: string,
  fetcher: typeof fetch = (...args) => fetch(...args),
  base = "/api/v1",
): Promise<CodeInvite> {
  let response: Response;
  try {
    response = await debugFetch(`${base}/family/codes/check`, {
      method: "POST",
      headers: { ...acceptLanguage(), "Content-Type": "application/json" },
      body: JSON.stringify({ code }),
      credentials: "omit",
      cache: "no-store",
      redirect: "error",
    }, fetcher);
  } catch {
    throw new ApiError(t("familyJoin.couldnTCheckCodeCheck"));
  }
  const body = await response.json().catch(() => null);
  if (!response.ok)
    throw new ApiError(
      apiErrorMessage(response.status, body?.error?.message),
      response.status,
      body?.error?.code ?? "http_error",
      body?.error?.retryable ?? response.status >= 500,
    );
  return body.invite as CodeInvite;
}
