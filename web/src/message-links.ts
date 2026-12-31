export type MessageLinkKind = "url" | "email" | "phone";
export interface MessageLink {
  start: number;
  end: number;
  text: string;
  kind: MessageLinkKind;
  href: string;
}

const URL_CHARS = "A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%";
const LABEL = "[A-Za-z0-9](?:[A-Za-z0-9\\-]*[A-Za-z0-9])?";
const CANDIDATE = new RegExp(
  `([Hh][Tt][Tt][Pp][Ss]?://[${URL_CHARS}]+)` +
    `|([A-Za-z0-9._%+\\-]+@${LABEL}(?:\\.${LABEL}){0,20}\\.[A-Za-z]{2,})` +
    `|((?:${LABEL}\\.){1,20}[A-Za-z]{2,}(?::[0-9]{1,5})?(?:[/?#][${URL_CHARS}]*)?)` +
    `|((?:\\+[0-9]{1,3}[ -]?)?\\([0-9]{2,4}\\)[ -]?[0-9](?:[ -]?[0-9]){1,29}|\\+?[0-9](?:[ -]?[0-9]){1,29})`,
  "y",
);

export const MESSAGE_LINK_TLDS = new Set(
  ("com net org edu gov mil info biz io ai app dev co me cn hk tw mo jp kr sg my th vn ph in au nz uk us ca de fr it es nl " +
    "se fi dk ch ru br mx eu asia xyz top site online store shop tech cloud link live news blog wiki page art vip club " +
    "ink work design email fm tv cc ly gg so to im la").split(" "),
);

const BEFORE = new Set([..."@._-/+%&=~#$\\¥￥€£"]);
const TRAILING = new Set([...".,;:!?'\"*"]);
const isAlnum = (c: string | undefined) => !!c && /^[A-Za-z0-9]$/.test(c);
const isDigit = (c: string | undefined) => !!c && c >= "0" && c <= "9";
const joins = (c: string | undefined) => isAlnum(c) || (!!c && BEFORE.has(c));
const count = (text: string, c: string) => text.split(c).length - 1;
const plainPhone = /^(?:1[3-9][0-9]{9}|[48]00[0-9]{7}|0[0-9]{9,11})$/;

function trimmedEnd(text: string, start: number, end: number): number {
  while (end > start) {
    const c = text[end - 1];
    const part = text.slice(start, end);
    if (TRAILING.has(c) || (c === ")" && count(part, "(") < count(part, ")")) || (c === "]" && count(part, "[") < count(part, "]"))) end--;
    else break;
  }
  return end;
}

function accept(text: string, start: number, end: number, kind: MessageLinkKind, scheme: boolean): MessageLink | null {
  const value = text.slice(start, end);
  const next = text[end];
  if (kind === "phone") {
    if (isAlnum(next) || ((next === "." || next === ",") && isDigit(text[end + 1]))) return null;
    const plus = value.startsWith("+");
    const digits = value.replace(/[^0-9]/g, "");
    if (digits.length < 7 || digits.length > 15) return null;
    const areaEnd = value.indexOf(")");
    const groups = value.slice(areaEnd >= 0 ? areaEnd + 1 : Number(plus)).replace(/^[ -]/, "").split(/[ -]/);
    if (groups.slice(areaEnd >= 0 ? 0 : 1).some((group) => group.length < (plus ? 2 : 3))) return null;
    if (value === digits && !plainPhone.test(digits)) return null;
    return { start, end, text: value, kind, href: `tel:${plus ? "+" : ""}${digits}` };
  }
  if (isAlnum(next) || next === "@") return null;
  if (kind === "email") return { start, end, text: value, kind, href: `mailto:${value}` };
  if (scheme) {
    const at = value.indexOf("://") + 3;
    if (!isAlnum(value[at])) return null;
    return { start, end, text: value, kind, href: value.slice(0, at).toLowerCase() + value.slice(at) };
  }
  const host = value.split(/[:/?#]/)[0];
  const tld = host.slice(host.lastIndexOf(".") + 1).toLowerCase();
  if (!/^www\./i.test(host) && !MESSAGE_LINK_TLDS.has(tld)) return null;
  return { start, end, text: value, kind, href: `https://${value}` };
}

export function messageLinks(text: string): MessageLink[] {
  const links: MessageLink[] = [];
  let start = 0;
  while (start < text.length) {
    const first = text[start];
    if (joins(text[start - 1]) || !(isAlnum(first) || first === "+" || first === "(")) { start++; continue; }
    CANDIDATE.lastIndex = start;
    const match = CANDIDATE.exec(text);
    const kind: MessageLinkKind = match?.[2] ? "email" : match?.[4] ? "phone" : "url";
    const link = match && accept(text, start, kind === "url" ? trimmedEnd(text, start, start + match[0].length) : start + match[0].length, kind, !!match[1]);
    if (link) links.push(link);
    start = link ? link.end : start + 1;
  }
  return links;
}

const REPLY_ADDRESS = /^https?:\/\/(?:[\w-]+\.)+([\w-]+)(?::[0-9]{1,5})?([/?#].*)?$/i;

export function replyAddresses(text: string): MessageLink[] {
  if (!text.includes("://")) return [];
  return messageLinks(text).filter((link) => {
    const address = link.kind === "url" ? REPLY_ADDRESS.exec(link.text) : null;
    if (!address) return false;
    const next = text[link.end];
    if (next === undefined) return true;
    if (next === "\\" || next === "{") return false;
    if (next <= "\x7f" || !/[\p{L}\p{N}]/u.test(next)) return true;
    return next >= "\u2e80" && isAlnum(text[link.end - 1]) && (!!address[2] || MESSAGE_LINK_TLDS.has(address[1].toLowerCase()));
  });
}

export function safeMessageHref(href: string): string | undefined {
  return /^(https?:\/\/|mailto:|tel:)/.test(href) && !/[\s\\]/.test(href) ? href : undefined;
}
