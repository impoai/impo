import { debugFetch } from "./network-debug";
import { t, acceptLanguage } from "./i18n/runtime";
import { apiErrorMessage } from "./api/client";
export const isChinaMobile = (phone: string) => /^\+861[3-9]\d{9}$/.test(phone);

export class ChinaSmsUnavailable extends Error {}

export class ChinaSmsError extends Error {
  constructor(message: string, readonly code: string) {
    super(message);
  }
}

async function post<T>(path: string, body: Record<string, string>, token?: string, fetcher: typeof fetch = (...args) => fetch(...args)): Promise<T> {
  let response: Response;
  try {
    response = await debugFetch(`/api/v1${path}`, {
      method: "POST",
      headers: { ...acceptLanguage(), "Content-Type": "application/json", ...(token ? { Authorization: `Bearer ${token}` } : {}) },
      body: JSON.stringify(body),
      credentials: "omit",
      cache: "no-store",
      redirect: "error",
    }, fetcher);
  } catch {
    throw new ChinaSmsError(t("client.couldNotReachImpoCheck"), "network");
  }
  const answer = await response.json().catch(() => null);
  if (response.ok) return answer as T;
  const code: string = answer?.error?.code ?? "http_error";
  if (response.status === 404 || code === "china_sms_unavailable") throw new ChinaSmsUnavailable();
  throw new ChinaSmsError(apiErrorMessage(response.status, answer?.error?.message), code);
}

export const sendChinaSignInCode = (phone: string, fetcher?: typeof fetch) =>
  post<{ expiresAt: string; resendAfter: number }>("/sign-in/china-sms/codes", { phone }, undefined, fetcher);

export const chinaSignInTicket = (phone: string, code: string, fetcher?: typeof fetch) =>
  post<{ ticket: string; created: boolean }>("/sign-in/china-sms/tickets", { phone, code }, undefined, fetcher).then((answer) => answer.ticket);

export const sendChinaPhoneCode = (phone: string, token: string, fetcher?: typeof fetch) =>
  post<{ expiresAt: string; resendAfter: number }>("/account/china-phone/codes", { phone }, token, fetcher);

export const addChinaPhone = (phone: string, code: string, token: string, fetcher?: typeof fetch) =>
  post<{ phone: string }>("/account/china-phone", { phone, code }, token, fetcher);
