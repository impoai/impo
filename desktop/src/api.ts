import { debugFetch } from "./network-debug";
import { t } from "./language";
import { desktopLanguageHeader } from './language';
import { createHash, randomUUID } from 'node:crypto';

export class ApiError extends Error {
  /** The server's error code (`subscription_required`, `session_unknown`), "" when the body carried none. */
  constructor(readonly status: number, message: string, readonly code = '') { super(message); }
}
export const ownerPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
export class DesktopApi {
  constructor(readonly origin: string, private readonly token: () => string, private readonly fetcher: typeof fetch = fetch) {}
  /** `owner` is a Family's ownerId, sent as `Impo-Owner` (contracts/family.md); absent acts in Personal. */
  async request<T>(path: string, body?: unknown, signal?: AbortSignal, owner?: string, method = body === undefined ? 'GET' : 'POST'): Promise<T> {
    if (!/^\/[a-z0-9/-]+(?:\?status=pending)?$/i.test(path)) throw new Error(t("desktop.api.invalidApiPath"));
    if (owner !== undefined && !ownerPattern.test(owner)) throw new Error(t("desktop.api.invalidOwner"));
    const response = await debugFetch(this.fetcher, `${this.origin}/api/v1${path}`, {
      method, headers: { ...desktopLanguageHeader(), Authorization: `Bearer ${this.token()}`, 'Content-Type': 'application/json', ...(owner ? { 'Impo-Owner': owner } : {}) },
      body: body === undefined ? undefined : JSON.stringify(body), redirect: 'error', credentials: 'omit',
      signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(20000)]) : AbortSignal.timeout(20000),
    });
    if (!response.ok) {
      const body = await response.json().catch(() => null) as { error?: { code?: unknown; message?: unknown } } | null;
      const code = typeof body?.error?.code === 'string' ? body.error.code : '';
      const message = body?.error?.message;
      if (typeof message === 'string' && message.trim()) throw new ApiError(response.status, message, code);
      console.warn('Impo API response error', { status: response.status });
      throw new ApiError(response.status, t('client.requestCouldNotComplete'), code);
    }
    if (response.status === 204) return undefined as T;
    return await response.json() as T;
  }
  async putDeviceAudio(ticket: { url?: string; headers?: Record<string, string> }, body: Buffer, signal: AbortSignal) {
    const url = new URL(ticket.url || '');
    if (url.protocol !== 'https:' || !url.hostname.endsWith('.amazonaws.com') || url.username || url.password || url.port)
      throw new ApiError(400, t('desktop.api.invalidUploadDestination'));
    const headers = new Headers(ticket.headers);
    for (const key of headers.keys()) if (['authorization', 'cookie', 'host', 'proxy-authorization'].includes(key.toLowerCase()))
      throw new ApiError(400, t('desktop.api.invalidUploadHeader'));
    const response = await this.fetcher(url, { method: 'PUT', body: new Uint8Array(body), headers, redirect: 'error',
      credentials: 'omit', signal: AbortSignal.any([signal, AbortSignal.timeout(60_000)]) });
    if (!response.ok) throw new ApiError(503, t('desktop.api.invalidUploadTicket'));
  }
  /** `owner` is the invocation's owner, so the file belongs to the context whose turn asked for it. */
  async uploadScreen(bytes: Buffer, signal: AbortSignal, owner?: string) {
    if (!bytes.length || bytes.length > 10 * 1024 * 1024) throw new Error(t("desktop.api.screenshotExceedsUploadLimit"));
    const id = randomUUID(), name = `desktop-${id}.png`;
    const ticket = await this.request<{ status: string; url?: string; headers?: Record<string, string> }>('/attachments/prepare', {
      id, name, mediaType: 'image/png', sizeBytes: bytes.length, sha256: createHash('sha256').update(bytes).digest('hex'),
    }, signal, owner);
    if (ticket.status === 'upload') {
      const url = new URL(ticket.url || '');
      const local = new URL(this.origin).protocol === 'http:' && url.origin === this.origin;
      if ((!local && (url.protocol !== 'https:' || !url.hostname.endsWith('.amazonaws.com'))) || url.username || url.password) throw new Error(t("desktop.api.invalidUploadDestination"));
      const headers = new Headers(ticket.headers);
      for (const key of headers.keys()) if (['authorization', 'cookie', 'host'].includes(key.toLowerCase())) throw new Error(t("desktop.api.invalidUploadHeader"));
      const response = await debugFetch(this.fetcher, url, { method: 'PUT', headers, body: new Uint8Array(bytes), signal, redirect: 'error', credentials: 'omit' }, '/attachments/{id}/upload');
      if (!response.ok) throw new Error(t("desktop.api.screenshotUploadFailed"));
    } else if (!['ready', 'uploaded'].includes(ticket.status)) throw new Error(t("desktop.api.invalidUploadTicket"));
    if (ticket.status !== 'ready') await this.request(`/attachments/${id}/complete`, {}, signal, owner);
    return { attachmentId: id, path: `/workspace/attachments/${id}/${name}`, mediaType: 'image/png' };
  }
}
