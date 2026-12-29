import { inviteCodeIn, normalizedCode } from "./family-join";

export type ImageCodeAction = { kind: "invite"; code: string } | { kind: "link"; url: string } | { kind: "text"; text: string };
export type FoundImageCode = { payload: string; top: number; left: number };

function parsed(payload: string): URL | undefined {
  try {
    return new URL(payload);
  } catch {
    return undefined;
  }
}

export function imageCodeInvite(payload: string): string | undefined {
  let link: string | undefined;
  try {
    link = inviteCodeIn(payload);
  } catch {
    return undefined;
  }
  if (link) return link;
  const url = parsed(payload);
  if (url?.protocol.toLowerCase() !== "ai.impo:" || url.hostname.toLowerCase() !== "join") return undefined;
  const code = url.searchParams.get("code");
  return code ? normalizedCode(code) : undefined;
}

export function imageCodeLink(payload: string): string | undefined {
  const url = parsed(payload);
  return url && (url.protocol === "http:" || url.protocol === "https:") && url.hostname ? payload : undefined;
}

export function imageCodeAction(payloads: readonly string[]): ImageCodeAction | undefined {
  const codes = payloads.map((payload) => payload.trim()).filter(Boolean);
  for (const payload of codes) {
    const code = imageCodeInvite(payload);
    if (code) return { kind: "invite", code };
  }
  const first = codes[0];
  if (first === undefined) return undefined;
  const url = imageCodeLink(first);
  return url ? { kind: "link", url } : { kind: "text", text: first };
}

export const inReadingOrder = (codes: readonly FoundImageCode[]): string[] =>
  [...codes].sort((a, b) => Math.abs(a.top - b.top) > 0.02 ? a.top - b.top : a.left - b.left).map((code) => code.payload);

export function addressParts(address: string): { before: string; host: string; after: string } {
  const host = parsed(address)?.hostname;
  const at = host ? address.toLowerCase().indexOf(host.toLowerCase()) : -1;
  if (!host || at < 0) return { before: address, host: "", after: "" };
  return { before: address.slice(0, at), host: address.slice(at, at + host.length), after: address.slice(at + host.length) };
}
