import { hostVersion } from "../mini-game-host";
import { debugFetch } from "../network-debug";
import { fetchPublicMedia } from "./public-media";
import { t } from "../i18n/runtime";
import { acceptLanguage } from "../i18n/runtime";
import { debugMode } from "../debug-mode";
import { PAGE_SIZE } from "./conversation-cache";
import type { FamilyMember, GroupCode } from "../family";
import type {
  Conversation,
  FeedbackRating,
  MessageFeedback,
  MessageSpeech,
  RewindAudioPlaylist,
} from "./types";

export class ApiError extends Error {
  constructor(
    message: string,
    public status = 0,
    public code = "network_error",
    public retryable = true,
  ) {
    super(message);
  }
}

export function apiErrorMessage(status: number, message: unknown): string {
  if (typeof message === "string" && message.trim()) return message;
  console.warn("Impo API response error", { status });
  return t("client.requestCouldNotComplete");
}

export class ImpoClient {
  readonly controller = new AbortController();
  private refresh?: Promise<string | null>;
  /** The lowest `Impo-Data-Version` read since the change stream last asked (contracts/sync.md). */
  private lowestVersion?: number;
  /** Called when a request is refused for want of AI consent (contracts/client-protocol.md, AI data consent). */
  onAiConsentRequired?: () => void;
  /** Called when the server refuses the active Family (contracts/family.md, 403 `owner_unavailable`). */
  onOwnerUnavailable?: () => void;
  constructor(
    readonly account: string,
    private token: (refresh: boolean) => Promise<string | null>,
    private fetcher: typeof fetch = (...args) => fetch(...args),
    readonly base = "/api/v1",
    /** The active Family's ownerId, sent as `Impo-Owner`; absent in Personal, which sends no header. */
    readonly owner?: string,
  ) {}
  /**
   * The key for everything this client stores on the device (drafts, the outbox, cached
   * conversations): the account in Personal, the account and the Family otherwise, so one
   * owner's local data never shows in another (contracts/family.md, Active context).
   */
  get scope() {
    return ownerScope(this.account, this.owner);
  }
  /** The same account in another context, sharing this client's sign-in. */
  forOwner(owner: string | undefined) {
    return new ImpoClient(this.account, this.token, this.fetcher, this.base, owner);
  }
  async desktopToken() {
    this.controller.signal.throwIfAborted();
    return this.token(false);
  }
  close() {
    this.controller.abort();
  }
  /** The oldest data version any answer was read at since the last call; the stream's first event compares it. */
  takeLowestVersion() {
    const value = this.lowestVersion;
    this.lowestVersion = undefined;
    return value;
  }
  async response(path: string, init: RequestInit = {}): Promise<Response> {
    if (!path.startsWith("/") || path.startsWith("//"))
      throw new Error(t("client.invalidApiPath"));
    const signal = init.signal
      ? AbortSignal.any([init.signal, this.controller.signal])
      : this.controller.signal;
    for (let attempt = 0; attempt < 2; attempt++) {
      signal.throwIfAborted();
      const token = attempt
        ? await (this.refresh ??= this.token(true).finally(() => {
            this.refresh = undefined;
          }))
        : await this.token(false);
      signal.throwIfAborted();
      if (!token && attempt === 0) continue;
      if (!token)
        throw new ApiError(t("client.pleaseSignAgain"), 401, "unauthorized", false);
      const headers = new Headers(init.headers);
      headers.set("Accept-Language", acceptLanguage()["Accept-Language"]);
      headers.set("Authorization", `Bearer ${token}`);
      headers.set("Impo-Group-Chat", "1");
      headers.set("Impo-AI-Disclosure", "2");
      if (/^\/mini-games\/(?:games(?:[/?]|$)|(?:ai|agent|resolve)$|(?:message|moment)-pack$)/.test(path)) {
        headers.set("X-Toymix-SDK", hostVersion);
      }
      if (this.owner && !personalOnly(path)) headers.set("Impo-Owner", this.owner);
      if (init.body) headers.set("Content-Type", "application/json");
      let response: Response;
      try {
        response = await debugFetch(this.base + path, {
          ...init,
          headers,
          signal,
          credentials: "omit",
          cache: "no-store",
          redirect: "error",
        }, this.fetcher);
      } catch (error) {
        if (signal.aborted) throw error;
        throw new ApiError(
          t("client.couldNotReachImpoCheck"),
        );
      }
      if (response.status === 401 && attempt === 0) {
        await response.body?.cancel();
        continue;
      }
      if (!response.ok) {
        const body = await response.json().catch(() => null);
        signal.throwIfAborted();
        if (body?.error?.code === "ai_consent_required") this.onAiConsentRequired?.();
        if (
          this.owner &&
          response.status === 403 &&
          body?.error?.code === "owner_unavailable"
        )
          this.onOwnerUnavailable?.();
        throw new ApiError(
          apiErrorMessage(response.status, body?.error?.message),
          response.status,
          body?.error?.code,
          body?.error?.retryable ?? response.status >= 500,
        );
      }
      const version = Number(response.headers.get("Impo-Data-Version") ?? NaN);
      if (Number.isSafeInteger(version) && version >= 0)
        this.lowestVersion = Math.min(this.lowestVersion ?? version, version);
      return response;
    }
    throw new ApiError(t("client.pleaseSignAgain"), 401, "unauthorized", false);
  }
  async get<T>(path: string, signal?: AbortSignal): Promise<T> {
    return (await this.response(path, { signal })).json();
  }
  async mutate<T>(
    path: string,
    body: unknown = {},
    method = "POST",
    signal?: AbortSignal,
  ): Promise<T> {
    return (
      await this.response(path, { method, body: JSON.stringify(body), signal })
    ).json();
  }
  async groupCode(signal?: AbortSignal): Promise<GroupCode | null> {
    const { code } = await this.get<{ code: GroupCode | null }>("/family/code", signal);
    return code;
  }
  async ensureGroupCode(signal?: AbortSignal): Promise<GroupCode> {
    const { code } = await this.mutate<{ code: GroupCode }>("/family/code", {}, "POST", signal);
    return code;
  }
  async resetGroupCode(signal?: AbortSignal): Promise<GroupCode> {
    const { code } = await this.mutate<{ code: GroupCode }>("/family/code/reset", {}, "POST", signal);
    return code;
  }
  async setMemberRole(memberId: string, role: "admin" | "member", signal?: AbortSignal): Promise<FamilyMember> {
    const { member } = await this.mutate<{ member: FamilyMember }>(`/family/members/${encodeURIComponent(memberId)}`, { role }, "PATCH", signal);
    return member;
  }
  history(
    path: string,
    signal?: AbortSignal,
    window:
      | { beforeSequence: number; afterSequence?: never }
      | { afterSequence: number; beforeSequence?: never } = {
      beforeSequence: Number.MAX_SAFE_INTEGER,
    },
  ): Promise<Conversation> {
    const cursor =
      window.beforeSequence !== undefined
        ? `beforeSequence=${window.beforeSequence}`
        : `afterSequence=${window.afterSequence}`;
    // Debug mode asks for each reply's usage (contracts/message-actions.md).
    const usage = debugMode.enabled() ? "&usage=true" : "";
    return this.get<Conversation>(`${path}?${cursor}&limit=${window.afterSequence === undefined ? PAGE_SIZE : 100}${usage}`, signal);
  }
  async feedback(messageId: string, signal?: AbortSignal) {
    const { feedback } = await this.get<{ feedback: MessageFeedback | null }>(
      `/messages/${encodeURIComponent(messageId)}/feedback`,
      signal,
    );
    return feedback;
  }
  /** Reuse `clientRequestId` when retrying the same choice. */
  async sendFeedback(
    messageId: string,
    rating: FeedbackRating,
    clientRequestId: string,
  ) {
    const { feedback } = await this.mutate<{ feedback: MessageFeedback }>(
      `/messages/${encodeURIComponent(messageId)}/feedback`,
      { clientRequestId, rating },
    );
    return feedback;
  }
  /** A new conversation from a finished Main Chat reply (contracts/branches.md). A retry of one tap reuses its `clientRequestId`. */
  async branch(messageId: string, clientRequestId: string) {
    return this.mutate<{ taskId: string }>(
      `/conversation/messages/${encodeURIComponent(messageId)}/branch`,
      { clientRequestId },
    );
  }
  async replyMap(messageID: string, places: string[], signal: AbortSignal, appearance: "dark" | "light" = "light") {
    const response = await this.response(`/messages/${encodeURIComponent(messageID)}/map`, {
      method: "POST",
      headers: { "Impo-Map-Appearance": appearance },
      body: JSON.stringify({ places }),
      signal,
    });
    const image = await response.blob();
    if (image.type !== "image/png" || !image.size || image.size > 2 * 1024 * 1024)
      throw new Error(t("replyMap.unavailable"));
    return image;
  }
  /** A ten-minute audio link that a plain `<audio>` element can open. */
  async speech(messageId: string, signal?: AbortSignal) {
    const speech = (await (
      await this.response(`/messages/${encodeURIComponent(messageId)}/speech`, {
        method: "POST",
        signal,
      })
    ).json()) as MessageSpeech;
    // The link is relative to the API origin, which is this page's origin.
    if (!speech.url.startsWith(this.base + "/"))
      throw new ApiError(t("client.invalidSpeechLink"), 0, "invalid_response", false);
    return speech.url;
  }
  media(url: string, signal: AbortSignal) {
    return fetchPublicMedia(url, AbortSignal.any([signal, this.controller.signal]), this.fetcher);
  }
  async rewindAudio(sessionId: string, signal?: AbortSignal): Promise<RewindAudioPlaylist> {
    const playlist = await this.get<RewindAudioPlaylist>(
      `/listening/sessions/${encodeURIComponent(sessionId)}/audio`,
      signal,
    );
    const origin = globalThis.location?.origin ?? "http://localhost";
    const segments = (Array.isArray(playlist.segments) ? playlist.segments : []).map((segment) => {
      const url = apiLink(this.base, segment.url, origin);
      if (!url) throw new ApiError(t("client.invalidAudioLink"), 0, "invalid_response", false);
      return { ...segment, url };
    });
    return { ...playlist, segments };
  }
}
export function apiLink(base: string, path: unknown, origin: string): string | undefined {
  if (typeof path !== "string" || !path.startsWith("/") || path.startsWith("//") || /[\s\\]/.test(path))
    return undefined;
  try {
    const api = new URL(base, origin);
    const url = new URL(path, api);
    return url.origin === api.origin ? url.href : undefined;
  } catch {
    return undefined;
  }
}
/** See `ImpoClient.scope`. Account ids never contain `~`, so no two scopes collide. */
/**
 * Routes that always act on the person, never a Family (contracts/family.md): a subscription
 * belongs to the person who pays, so a purchase can never bind to a Family.
 */
export const personalOnly = (path: string) => /^\/subscription(?:[/?]|$)|^\/mini-games\/resolve$/.test(path);

export function ownerScope(account: string, owner?: string) {
  return owner ? `${account}~${owner}` : account;
}
export function clientContext() {
  const language = navigator.language || "en";
  let country: string | undefined;
  try {
    country = new Intl.Locale(language).region;
  } catch {}
  return {
    timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
    currentDate: new Date().toISOString(),
    language,
    ...(country ? { country } : {}),
  };
}
export function safeHTTPS(value: unknown): string | undefined {
  if (typeof value !== "string" || value.length > 4096 || /[\s\\]/.test(value))
    return;
  try {
    const u = new URL(value);
    if (u.protocol === "https:" && !u.username && !u.password) return u.href;
  } catch {}
}

/** Personal identity requests omit the active Family and end with their parent session. */
export function personalClient(api: ImpoClient): ImpoClient {
  if (!api.owner) return api;
  const personal = api.forOwner(undefined);
  if (api.controller.signal.aborted) personal.close();
  else api.controller.signal.addEventListener("abort", () => personal.close(), { once: true });
  return personal;
}
