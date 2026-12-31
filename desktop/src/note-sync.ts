import { randomUUID } from 'node:crypto';
import type { DeviceNote, DeviceNotePart, NoteAccess, NoteAction } from '../../web/src/device-notes';
import { ApiError } from './api';
import { ensure, validId, type DeviceLibrary, type NoteTransfer, type Recording } from './device-library';
import type { RewindContext } from './rewind';
import { digest } from './rewind-store';

const root = '/listening/device-notes';
type Grant = { grantId: string | null; grantedAt: string | null };
type Access = {
  grant?: string;
  enabling?: string;
  revoking?: string;
  decided: boolean;
  deleting: string[];
};
const unfinished = (n: DeviceNote) => ['recording', 'ended', 'summarizing'].includes(n.status);
const terminal = (error: unknown) => error instanceof ApiError && [400, 403, 404, 409, 410, 413, 422].includes(error.status);
const backoff = (delay = 1500) => Math.min(300_000, 2 * delay);

function partId(id: string, sequence: number) {
  const h = digest(id + '/note/' + sequence);
  return [h.slice(0, 8), h.slice(8, 12), '5' + h.slice(13, 16), '8' + h.slice(17, 20), h.slice(20, 32)].join('-');
}

function chunks(text: string) {
  const result: string[] = [];
  let start = 0;
  while (text.length - start > 40_000) {
    let end = start + 40_000;
    if (/[\uD800-\uDBFF]/.test(text[end - 1])) end--;
    result.push(text.slice(start, end));
    start = end;
  }
  result.push(text.slice(start));
  return result;
}

export class NoteSync {
  private access: Access = { decided: false, deleting: [] };
  private availability: NoteAccess['availability'] = 'checking';
  private readonly watches = new Map<string, number>();
  private readonly polls = new Map<string, number>();
  private timer?: NodeJS.Timeout;
  private active?: AbortController;
  private stopped = false;
  private pendingSave = false;
  private refreshAt = 0;
  private retryAt = 0;
  private delay = 0;

  constructor(private readonly library: DeviceLibrary, private readonly account: RewindContext) {
    try {
      const a: Access | undefined = library.readAccess();
      if (a) {
        ensure(typeof a.decided === 'boolean' && Array.isArray(a.deleting) && a.deleting.every(validId));
        const ids = [a.grant, a.enabling, a.revoking].filter(id => id !== undefined);
        ensure(ids.length <= 1 && ids.every(validId));
        this.access = a;
      }
      for (const id of this.access.deleting) this.forget(id);
    } catch {
      this.availability = 'failed';
      this.stopped = true;
      library.damaged = true;
    }
    account.signal.addEventListener('abort', () => this.stop(), { once: true });
  }

  get grant() { return this.stopped ? undefined : this.access.grant; }

  state(): NoteAccess {
    return { enabled: !!this.grant, decided: this.access.decided, pending: !!(this.access.enabling || this.access.revoking),
      enabling: !!this.access.enabling, availability: this.account.offline ? 'offline' : this.availability, deleting: [...this.access.deleting] };
  }

  private save(next: Access) {
    this.library.writeAccess(next);
    this.access = next;
    this.pendingSave = false;
  }

  private suspend(next: Access) {
    this.active?.abort();
    this.access = next;
    this.pendingSave = true;
    this.retryAt = 0;
    this.wake();
    this.save(next);
  }

  private forget(id: string) {
    const r = this.library.items.get(id);
    if (!r?.note || r.note.status === 'deleted') return;
    r.note.status = 'deleted';
    delete r.note.cloud;
    this.library.save(r);
  }

  action(input: NoteAction) {
    ensure(!this.stopped);
    const a = this.access;
    switch (input.action) {
      case 'enable':
        ensure(!a.grant && !a.revoking && !a.enabling && this.availability === 'ready' && !this.account.offline);
        this.save({ ...a, decided: true, enabling: randomUUID() });
        break;
      case 'disable':
        this.suspend({ decided: true, deleting: a.deleting, revoking: a.grant || a.enabling || a.revoking });
        break;
      case 'delete':
        ensure(validId(input.id));
        this.suspend({ ...a, deleting: [...new Set([...a.deleting, input.id])] });
        this.forget(input.id);
        break;
      case 'retry': {
        if (input.id !== undefined) {
          const job = this.library.get(input.id).note;
          if (job) job.next = undefined;
          this.polls.delete(input.id);
        }
        break;
      }
      case 'refresh': break;
      default: ensure(false);
    }
    if (input.action !== 'refresh') this.active?.abort();
    this.retryAt = this.refreshAt = 0;
    this.wake();
    return this.state();
  }

  view(r: Recording) {
    if (!r.note?.registered || r.note.status === 'deleted') return;
    const until = this.watches.get(r.id) ?? 0;
    this.watches.set(r.id, Date.now() + 15_000);
    if (until < Date.now()) {
      this.polls.delete(r.id);
      this.wake();
    }
  }

  stop() {
    this.stopped = true;
    clearTimeout(this.timer);
    this.active?.abort();
  }

  wake() {
    if (this.active || this.stopped || this.account.offline) return;
    this.schedule(0);
  }

  private schedule(ms: number) {
    clearTimeout(this.timer);
    this.timer = setTimeout(() => void this.run(), Math.max(0, ms));
    this.timer.unref();
  }

  private async run() {
    if (this.stopped || this.active || this.account.offline) return;
    if (this.retryAt > Date.now()) return this.schedule(this.retryAt - Date.now());
    const controller = this.active = new AbortController();
    let next = 0;
    try {
      next = await this.drive(controller.signal);
      this.delay = this.retryAt = 0;
    } catch (error) {
      if (!controller.signal.aborted) {
        this.availability = terminal(error) ? 'failed' : 'offline';
        this.delay = backoff(this.delay || undefined);
        this.retryAt = Date.now() + this.delay;
        this.refreshAt = 0;
        next = this.delay;
      }
    } finally {
      this.active = undefined;
      if (!this.stopped) this.schedule(controller.signal.aborted ? 0 : next);
    }
  }

  private async request<T>(signal: AbortSignal, path: string, body?: unknown, method?: string) {
    signal.throwIfAborted();
    const response = await this.account.api.request<T>(path, body, signal, undefined, method);
    signal.throwIfAborted();
    if (method === 'DELETE') ensure(response === undefined);
    return response;
  }

  private async refresh(signal: AbortSignal) {
    const profile = await this.request<{deviceNotes?: boolean; aiConsent?: boolean}>(signal, '/profile');
    signal.throwIfAborted();
    this.refreshAt = Date.now() + 60_000;
    if (profile.aiConsent === false) {
      const a = this.access;
      if (a.grant || a.enabling) this.save({ decided: true, deleting: a.deleting, revoking: a.grant || a.enabling });
      this.availability = 'ai';
      return;
    }
    if (profile.deviceNotes !== true || profile.aiConsent !== true) {
      this.availability = 'unsupported';
      return;
    }
    const enabling = this.access.enabling;
    let grant: Grant;
    try {
      grant = await this.request<Grant>(signal, root + '/consent', enabling ? { grantId: enabling } : undefined);
      if (enabling) ensure(grant.grantId === enabling);
    } catch (e) {
      signal.throwIfAborted();
      if (!enabling || !(e instanceof ApiError) || ![403, 409, 410].includes(e.status)) throw e;
      this.save({ ...this.access, enabling: undefined });
      grant = await this.request<Grant>(signal, root + '/consent');
    }
    signal.throwIfAborted();
    ensure(grant.grantId === null || (validId(grant.grantId) && Number.isFinite(Date.parse(grant.grantedAt!))));
    if (this.grant !== (grant.grantId ?? undefined) || enabling) {
      this.save({ decided: true, deleting: this.access.deleting, grant: grant.grantId ?? undefined });
    }
    this.availability = 'ready';
  }

  private async drive(signal: AbortSignal) {
    const a = this.access;
    if (this.pendingSave) this.save(a);
    if (a.revoking) {
      await this.request(signal, root + '/consent/' + a.revoking, undefined, 'DELETE');
      signal.throwIfAborted();
      this.save({ ...a, revoking: undefined });
      this.refreshAt = 0;
      return 0;
    }
    if (a.deleting.length) {
      const [id, ...rest] = a.deleting;
      await this.request(signal, root + '/' + id, undefined, 'DELETE');
      signal.throwIfAborted();
      this.forget(id);
      this.save({ ...a, deleting: rest });
      return 0;
    }
    if (Date.now() >= this.refreshAt) {
      await this.refresh(signal);
      return 0;
    }
    let wait = Math.max(1, this.refreshAt - Date.now());
    const now = Date.now();
    for (const r of this.library.items.values()) {
      const n = r.note;
      if (!n || r.deleting || n.status === 'deleted') continue;
      if (n.grant !== this.grant && !['stopped', 'synced'].includes(n.status)) {
        n.status = 'stopped';
        this.library.save(r);
      }
      const pending = r.completed > n.sent;
      const finished = !!r.endedAt && r.issue !== 'recovery' && r.completed === r.count;
      const sending = n.status === 'queued' || n.status === 'waiting';
      if (this.availability === 'ready' && sending && (pending || finished)) {
        const due = n.batch || r.endedAt || r.characters - n.characters >= 500 ? 0 : (n.queuedAt ?? 0) + 60_000;
        const at = Math.max(n.next ?? 0, due);
        if (at <= now) {
          try {
            await this.send(signal, r, n);
          } catch (error) {
            signal.throwIfAborted();
            if (terminal(error)) {
              n.status = error instanceof ApiError && [403, 410].includes(error.status) ? 'stopped' : 'failed';
              this.refreshAt = 0;
            } else {
              n.status = 'waiting';
              n.delay = backoff(n.delay);
              n.next = Date.now() + n.delay;
            }
            this.library.save(r);
          }
          return 200;
        }
        wait = Math.min(wait, at - now);
      }
      const watching = (this.watches.get(r.id) ?? 0) > now;
      if (n.registered && (watching || (n.status === 'synced' && (!n.cloud || unfinished(n.cloud))))) {
        const at = this.polls.get(r.id) ?? 0;
        if (at > now) { wait = Math.min(wait, at - now); continue; }
        try {
          const { session } = await this.request<{session: DeviceNote}>(signal, root + '/' + r.id);
          signal.throwIfAborted();
          ensure(session.sessionId === r.id);
          if (session.updatedAt !== n.cloud?.updatedAt || session.status !== n.cloud?.status) {
            n.cloud = session;
            this.library.save(r);
          }
          this.polls.set(r.id, now + (watching ? 7000 : 30_000));
        } catch (e) {
          signal.throwIfAborted();
          if (e instanceof ApiError && [404, 410].includes(e.status)) {
            if (this.availability === 'ready' || this.availability === 'ai' || e.status === 410) this.forget(r.id);
            else this.polls.set(r.id, now + 60_000);
          }
          else throw e;
        }
        return 200;
      }
    }
    return wait;
  }

  private async send(signal: AbortSignal, r: Recording, n: NoteTransfer) {
    const grantId = n.grant;
    const sessionId = r.id;
    const path = root + '/' + sessionId;
    const send = async (url: string, body: unknown) => {
      signal.throwIfAborted();
      ensure(grantId === this.grant && r.note === n && !r.deleting && !this.access.deleting.includes(r.id));
      const result = await this.request<{ sessionId: string; accepted?: string[] }>(signal, url, body);
      signal.throwIfAborted();
      ensure(result.sessionId === sessionId);
      return result;
    };
    if (!n.registered) {
      n.attempted = true;
      this.library.save(r);
      await send(root, { sessionId, grantId, startedAt: new Date(r.startedAt).toISOString(), timeZone: r.timeZone, source: 'desktop' });
      signal.throwIfAborted();
      n.registered = true;
      this.library.save(r);
    }
    if (n.sent < r.completed) {
      const parts: DeviceNotePart[] = [];
      let characters = 0;
      const limit = n.batch?.through ?? Math.min(r.completed, n.sent + 64);
      ensure(limit > n.sent && limit <= Math.min(r.completed, n.sent + 64));
      const audio = this.library.parts(r);
      let bytes = 128;
      let through = n.sent;
      const previous = n.sequence ?? n.sent;
      for (let index = n.sent; index < limit; index++) {
        const { startedAt, endedAt } = audio[index];
        const failed = n.failed?.includes(index);
        const lines = failed ? [] : this.library.lines(r, index).map(line => line.text);
        const group = chunks(lines.join('\n')).map((text, i) => {
          const sequence = previous + parts.length + i + 1;
          return { sequence, partId: partId(sessionId, sequence), startedAt, endedAt, text, failed: failed || undefined };
        });
        bytes += Buffer.byteLength(JSON.stringify(group));
        if (parts.length + group.length > 64 || bytes > 1_048_576) break;
        parts.push(...group);
        through++;
        characters += lines.reduce((sum, text) => sum + text.length, 0);
      }
      ensure(parts.length);
      const body = { grantId, parts };
      const hash = digest(JSON.stringify(body));
      ensure(!n.batch || n.batch.hash === hash);
      if (through < r.completed) n.tailAt ??= n.queuedAt;
      n.batch = { through, hash };
      this.library.save(r);
      const { accepted } = await send(path + '/parts', body);
      signal.throwIfAborted();
      ensure(accepted?.length === parts.length && parts.every((part, i) => part.partId === accepted[i]));
      n.sent = through;
      n.sequence = previous + parts.length;
      n.characters += characters;
      n.batch = undefined;
      n.queuedAt = n.sent === r.completed ? undefined : n.tailAt ?? n.queuedAt;
      n.tailAt = undefined;
    }
    n.status = 'queued';
    n.next = n.delay = undefined;
    this.library.save(r);
    if (r.endedAt && r.issue !== 'recovery' && n.sent === r.count) {
      await send(path + '/end', { grantId, endedAt: new Date(r.endedAt).toISOString(), lastSequence: n.sequence ?? n.sent });
      signal.throwIfAborted();
      n.status = 'synced';
      this.polls.delete(sessionId);
      this.library.save(r);
    }
  }
}
