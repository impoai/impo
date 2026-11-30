import { ApiError, type ImpoClient } from "./api/client";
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
  title: "Join a group",
  intro: "Got an invite? Paste the code from it, or type it.",
  oneFamily:
    "Each person can be in one group. The code shows who invited you; next you sign in, with your phone number or any other way.",
  notACode: "What you copied isn't an invite code. Copy the code from your invite, then choose Paste.",
  codeShape: "An invite code has 8 letters and numbers, like ABCD-EF23.",
  shared: (family: string) => `Shared with everyone in ${family}:`,
  sharedDetail: "one chat, Moments and gadgets. Each message shows who sent it. Rewind stays only yours.",
  signIn: "Next, sign in.",
  signInDetail:
    "Your phone number is enough; Apple, Google or email work too. If you already use Impo, sign in the way you always do.",
  added: "Added:",
  addedDetail: (family: string) => `${family}, with its own chat, Moments and gadgets. Switch to it at the top of the app.`,
  yours: "Still just yours:",
  yoursDetail:
    "your recordings, the photos on your phone and your chats with your agent. Nothing is moved, shared or deleted.",
  seen: (family: string) => `Seen by everyone in ${family}:`,
  seenDetail: "what is said, recorded and set up there.",
  consentTitle: "Impo uses AI",
  consentSummary: (family: string) =>
    `When you allow AI, what you write, record and set up in ${family}, your shared location and the photos you share there are sent to AI services, so the group's agent can answer and help.`,
  consentRecipients:
    "They go to the services that run Impo's agent: Rebyte, with DeepSeek, Anthropic (Claude) and Google (Gemini).",
  consentWithdraw:
    "This applies to your Impo account. You can withdraw in Settings at any time; Impo then stops sending data.",
  allowed: (family: string) =>
    `You allowed AI processing. In ${family}, the group's agent uses only what's shared in the group.`,
  alreadyThis: (family: string) => `This code is for ${family}, so there's nothing more to do.`,
  alreadyOther: (from: string, other: string, mine: string) =>
    `${from} invited you to ${other}. Each person can be in one group, so to join it you would first leave ${mine} in Group settings. Leaving doesn't move or delete your own photos, recordings or chats.`,
};

const messages: Record<string, string> = {
  invalid_code: "That isn't an invite code. It has 8 letters and numbers, like ABCD-EF23.",
  code_not_found: "That code doesn't match an invite. Check it against your invite.",
  code_expired: "This code has expired. Ask the person who invited you for a new one.",
  code_used: "This code was already used. Ask the person who invited you for a new one.",
  already_in_this_family: "You're already in this group.",
  already_in_family: "You're already in a group. Leave it before you join another.",
  rate_limited: "Too many tries. Wait a few minutes, then try again.",
  ai_consent_required: "Allow AI processing to join the group.",
};
export function joinMessage(error: unknown): string {
  if (error instanceof ApiError && messages[error.code]) return messages[error.code]!;
  if (error instanceof ApiError && !error.status) return "Couldn't check the code. Check your connection and try again.";
  return error instanceof Error ? error.message : String(error);
}

/** "Mei, Lin and David" from a list of names. */
export function names(list: string[]): string {
  if (list.length <= 1) return list[0] ?? "";
  return `${list.slice(0, -1).join(", ")} and ${list.at(-1)}`;
}
/** "Mei and David are in The Lins." */
export const inLine = (list: string[], family: string) =>
  list.length ? `${names(list)} ${list.length === 1 ? "is" : "are"} in ${family}.` : "";

/** Redeems a code as the signed-in account. A retry after a lost answer returns the same Family. */
export const redeemCode = (api: ImpoClient, code: string) =>
  api.mutate<{ family: Family }>("/family/codes/redeem", { code }).then((answer) => answer.family);

/** Checks a code before anyone signs in: no account and no token are sent. */
export async function checkCode(
  code: string,
  fetcher: typeof fetch = (...args) => fetch(...args),
  base = "/api/v1",
): Promise<CodeInvite> {
  let response: Response;
  try {
    response = await fetcher(`${base}/family/codes/check`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ code }),
      credentials: "omit",
      cache: "no-store",
      redirect: "error",
    });
  } catch {
    throw new ApiError("Couldn't check the code. Check your connection and try again.");
  }
  const body = await response.json().catch(() => null);
  if (!response.ok)
    throw new ApiError(
      body?.error?.message || `Request failed (${response.status}).`,
      response.status,
      body?.error?.code ?? "http_error",
      body?.error?.retryable ?? response.status >= 500,
    );
  return body.invite as CodeInvite;
}
