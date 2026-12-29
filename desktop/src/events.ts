import { debugFetch, desktopNetworkMeter } from "./network-debug";
import { isMeteredResponse } from "../../contracts/network-meter";
import { desktopLanguageHeader } from './language';
/**
 * The main process's own `GET /events` stream (contracts/sync.md), for device tools only: the
 * runner fetches its pending invocations once on each connection and after each
 * `deviceInvocations` notice for this device, instead of polling.
 */

export type Notice =
  | { kind: 'version'; version: number }
  | { kind: 'changed'; version: number; resources: string[]; deviceId?: string };

const MAX_EVENT = 1_048_576;

/** Incremental SSE framing; comment lines (`: keepalive`) are skipped. */
export class SseParser {
  private buffer = ''; private event = ''; private data: string[] = []; private size = 0;
  push(text: string): { event: string; data: string }[] {
    this.buffer += text;
    const events: { event: string; data: string }[] = [];
    let match: RegExpExecArray | null;
    while ((match = /\r\n|\n|\r(?!$)/.exec(this.buffer))) {
      const line = this.buffer.slice(0, match.index);
      this.buffer = this.buffer.slice(match.index + match[0].length);
      if (!line) {
        if (this.data.length) events.push({ event: this.event || 'message', data: this.data.join('\n') });
        this.event = ''; this.data = []; this.size = 0;
        continue;
      }
      if (line.startsWith(':')) continue;
      const colon = line.indexOf(':');
      const field = colon < 0 ? line : line.slice(0, colon), value = colon < 0 ? '' : line.slice(colon + 1).replace(/^ /, '');
      if (field === 'event') this.event = value;
      else if (field === 'data') { this.data.push(value); this.size += value.length; }
      if (this.size > MAX_EVENT) throw new Error('Change event is too large');
    }
    if (this.buffer.length > MAX_EVENT) throw new Error('Change event is too large');
    return events;
  }
}

export function parseNotice(event: { event: string; data: string }): Notice | undefined {
  if (event.event !== 'version' && event.event !== 'changed') return;
  let value: unknown;
  try { value = JSON.parse(event.data); } catch { return; }
  if (!value || typeof value !== 'object') return;
  const v = value as Record<string, unknown>;
  if (!Number.isSafeInteger(v.version) || (v.version as number) < 0) return;
  const version = v.version as number;
  if (event.event === 'version') return { kind: 'version', version };
  if (!Array.isArray(v.resources) || v.resources.some(r => typeof r !== 'string')) return;
  return { kind: 'changed', version, resources: v.resources as string[], ...(typeof v.deviceId === 'string' && v.deviceId ? { deviceId: v.deviceId } : {}) };
}

/** Reconnect after 1, 2, 4 … seconds, at most 30. */
export const backoffDelay = (attempt: number) => Math.min(30_000, 1000 * 2 ** Math.max(0, attempt));

/**
 * Whether a notice asks this device to fetch its pending invocations. Every connection's first
 * `version` does (whatever was announced while disconnected); a newer `changed` does when it names
 * `deviceInvocations` (or everything) and is not limited to another device.
 */
export function wakesDevice(notice: Notice, last: number | undefined, deviceId: string | undefined): boolean {
  if (notice.kind === 'version') return true;
  if (last !== undefined && notice.version <= last) return false;
  if (notice.resources.length && !notice.resources.includes('deviceInvocations')) return false;
  return !notice.deviceId || notice.deviceId === deviceId;
}

export interface ChangeStreamOptions {
  origin: string;
  token: () => string;
  deviceId: () => string | undefined;
  wake: () => void;
  fetcher?: typeof fetch;
  wait?: (ms: number, signal: AbortSignal) => Promise<void>;
}
const waitFor = (ms: number, signal: AbortSignal) => new Promise<void>((resolve, reject) => {
  const timer = setTimeout(resolve, ms);
  signal.addEventListener('abort', () => { clearTimeout(timer); reject(signal.reason); }, { once: true });
});

export class ChangeStream {
  private abort = new AbortController();
  private last?: number;
  constructor(private readonly options: ChangeStreamOptions) { void this.run(); }
  close() { this.abort.abort(); }
  get closed() { return this.abort.signal.aborted; }
  private async run() {
    const signal = this.abort.signal, wait = this.options.wait ?? waitFor;
    let attempt = 0;
    while (!signal.aborted) {
      try { await this.connect(signal, () => { attempt = 0; }); } catch { /* reconnect below */ }
      if (signal.aborted) return;
      try { await wait(backoffDelay(attempt++), signal); } catch { return; }
    }
  }
  private async connect(signal: AbortSignal, connected: () => void) {
    const fetcher = this.options.fetcher ?? fetch;
    const response = await debugFetch(fetcher, `${this.options.origin}/api/v1/events`, {
      headers: { ...desktopLanguageHeader(), Authorization: `Bearer ${this.options.token()}`, Accept: 'text/event-stream' },
      redirect: 'error', credentials: 'omit', cache: 'no-store', signal,
    });
    if (!response.ok || !response.headers.get('content-type')?.includes('text/event-stream') || !response.body) {
      await response.body?.cancel().catch(() => undefined);
      throw new Error(`Impo change stream returned ${response.status}`);
    }
    const reader = response.body.getReader(), decoder = new TextDecoder('utf-8'), parser = new SseParser();
    let first = true;
    try {
      while (!signal.aborted) {
        const chunk = await reader.read();
        if (chunk.value && desktopNetworkMeter.enabled && !isMeteredResponse(response))
          desktopNetworkMeter.streamBytes("/events", chunk.value.byteLength);
        for (const event of parser.push(decoder.decode(chunk.value, { stream: !chunk.done }))) {
          const notice = parseNotice(event);
          if (!notice) continue;
          if (first && notice.kind !== 'version') throw new Error('The change stream did not start with its version');
          if (first) connected();
          first = false;
          const wakes = wakesDevice(notice, this.last, this.options.deviceId());
          if (this.last === undefined || notice.version > this.last) this.last = notice.version;
          if (wakes) this.options.wake();
        }
        if (chunk.done) break;
      }
    } finally {
      await reader.cancel().catch(() => undefined);
      reader.releaseLock();
    }
  }
}
