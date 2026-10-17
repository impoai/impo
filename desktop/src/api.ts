import { createHash, randomUUID } from 'node:crypto';

export class ApiError extends Error {
  /** The server's error code (`subscription_required`, `session_unknown`), "" when the body carried none. */
  constructor(readonly status: number, message: string, readonly code = '') { super(message); }
}
export class DesktopApi {
  constructor(readonly origin: string, private readonly token: () => string, private readonly fetcher: typeof fetch = fetch) {}
  async request<T>(path: string, body?: unknown, signal?: AbortSignal): Promise<T> {
    if (!/^\/[a-z0-9/-]+(?:\?status=pending)?$/i.test(path)) throw new Error('Invalid API path');
    const response = await this.fetcher(`${this.origin}/api/v1${path}`, {
      method: body === undefined ? 'GET' : 'POST', headers: { Authorization: `Bearer ${this.token()}`, 'Content-Type': 'application/json' },
      body: body === undefined ? undefined : JSON.stringify(body), redirect: 'error', credentials: 'omit',
      signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(20000)]) : AbortSignal.timeout(20000),
    });
    if (!response.ok) {
      const body = await response.json().catch(() => null) as { error?: { code?: unknown; message?: unknown } } | null;
      const code = typeof body?.error?.code === 'string' ? body.error.code : '';
      const message = typeof body?.error?.message === 'string' && body.error.message ? body.error.message : `Impo API returned ${response.status}`;
      throw new ApiError(response.status, message, code);
    }
    return await response.json() as T;
  }
  async uploadScreen(bytes: Buffer, signal: AbortSignal) {
    if (!bytes.length || bytes.length > 10 * 1024 * 1024) throw new Error('Screenshot exceeds upload limit');
    const id = randomUUID(), name = `desktop-${id}.png`;
    const ticket = await this.request<{ status: string; url?: string; headers?: Record<string, string> }>('/attachments/prepare', {
      id, name, mediaType: 'image/png', sizeBytes: bytes.length, sha256: createHash('sha256').update(bytes).digest('hex'),
    }, signal);
    if (ticket.status === 'upload') {
      const url = new URL(ticket.url || '');
      const local = new URL(this.origin).protocol === 'http:' && url.origin === this.origin;
      if ((!local && (url.protocol !== 'https:' || !url.hostname.endsWith('.amazonaws.com'))) || url.username || url.password) throw new Error('Invalid upload destination');
      const headers = new Headers(ticket.headers);
      for (const key of headers.keys()) if (['authorization', 'cookie', 'host'].includes(key.toLowerCase())) throw new Error('Invalid upload header');
      const response = await this.fetcher(url, { method: 'PUT', headers, body: new Uint8Array(bytes), signal, redirect: 'error', credentials: 'omit' });
      if (!response.ok) throw new Error('Screenshot upload failed');
    } else if (!['ready', 'uploaded'].includes(ticket.status)) throw new Error('Invalid upload ticket');
    if (ticket.status !== 'ready') await this.request(`/attachments/${id}/complete`, {}, signal);
    return { attachmentId: id, path: `/workspace/attachments/${id}/${name}`, mediaType: 'image/png' };
  }
}
