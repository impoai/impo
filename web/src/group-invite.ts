import { t } from "./i18n/runtime";
import { shortDate, type GroupCode } from "./family";
import { shareOrCopy } from "./share-or-copy";
import { ApiError } from "./api/client";
import { e164, type CountryCode } from "./phone-number";

export function inviteContact(value: string, country: CountryCode): { email: string } | { phone: string } | undefined {
  const text = value.trim();
  if (/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(text)) return { email: text };
  const phone = /^\+?[\d().\-\s]+$/.test(text) ? e164(country, text) : null;
  if (phone) return { phone };
}

const keptCodeKey = (account: string, group: string) =>
  "impo:invite-code:" + encodeURIComponent(`${account}~${group.toLowerCase()}`);

export function keptGroupCode(account: string, group: string, now = Date.now()): GroupCode | undefined {
  try {
    const raw = localStorage.getItem(keptCodeKey(account, group));
    const code: unknown = raw ? JSON.parse(raw) : undefined;
    if (!code || typeof code !== "object") return;
    const { value, link, expiresAt } = code as Partial<GroupCode>;
    if (typeof value !== "string" || typeof link !== "string" || typeof expiresAt !== "string") return;
    return usableGroupCode({ value, link, expiresAt }, undefined, now);
  } catch { return undefined; }
}

export function keepGroupCode(account: string, group: string, code: GroupCode | undefined) {
  try {
    if (code) localStorage.setItem(keptCodeKey(account, group), JSON.stringify(code));
    else localStorage.removeItem(keptCodeKey(account, group));
  } catch {}
}

export function usableGroupCode(code: GroupCode | undefined, error: unknown, now = Date.now()) {
  if (error instanceof ApiError && [401, 403, 404].includes(error.status)) return;
  if (code && /^[A-HJKMNP-Z2-9]{4}-[A-HJKMNP-Z2-9]{4}$/.test(code.value) &&
      code.link === "https://impo.ai/join/" + code.value && Date.parse(code.expiresAt) > now) return code;
}

export function groupInviteCopy(group: string, code: GroupCode) {
  return {
    detail: t("groupInvite.people", { date: shortDate(code.expiresAt) }),
    text: t("smartGroup.sharedInvite", { group, link: code.link, code: code.value }),
  };
}

export function smsInviteURL(userAgent: string, text: string, phone?: string) {
  if (phone !== undefined && !/^\+[1-9]\d{6,14}$/.test(phone)) throw new Error(t("groupInvite.couldnTShareInviteTry"));
  const separator = /iPhone|iPad|iPod/i.test(userAgent) ? "&" : "?";
  return "sms:" + (phone ?? "") + separator + "body=" + encodeURIComponent(text);
}

export function inviteDelivery() {
  if (typeof window === "undefined") return "copy";
  if (!window.impoDesktop && /Android|iPhone|iPad|iPod/i.test(navigator.userAgent)) return "sms";
  return window.impoDesktop?.shareGroupInvite || typeof navigator.share === "function" ? "share" : "copy";
}

export function inviteActionLabel() {
  switch (inviteDelivery()) {
    case "sms": return t("groupInvite.text");
    case "share": return t("groupInvite.share");
    case "copy": return t("groupInvite.copy");
  }
}

export async function deliverInvite(group: string, code: GroupCode, phone?: string, copy = false) {
  if (!usableGroupCode(code, undefined)) throw new Error(t("groupInvite.noActiveCode"));
  const { text } = groupInviteCopy(group, code);
  const method = copy ? "copy" : inviteDelivery();
  if (method === "copy") {
    await navigator.clipboard.writeText(text);
    return "copied";
  }
  if (method === "sms") {
    window.location.assign(smsInviteURL(navigator.userAgent, text, phone));
    return "opened";
  }
  if (window.impoDesktop?.shareGroupInvite) {
    await window.impoDesktop.shareGroupInvite(text);
    return "opened";
  }
  return shareOrCopy(navigator, { text });
}

const invitePhones = new WeakMap<AbortSignal, Map<string, string>>();

export function invitePhone(signal: AbortSignal, group: string, member: string, phone?: string) {
  if (signal.aborted) return;
  const key = group.toLowerCase() + "/" + member;
  if (phone && /^\+[1-9]\d{6,14}$/.test(phone)) {
    const numbers = invitePhones.get(signal) ?? new Map<string, string>();
    numbers.set(key, phone);
    invitePhones.set(signal, numbers);
  }
  return invitePhones.get(signal)?.get(key);
}
