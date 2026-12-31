import { randomUUID } from 'node:crypto';
import { setTimeout as wait } from 'node:timers/promises';
import { ApiError } from './api';
import { digest } from './rewind-store';
import { ensure, type Channel, type DeviceLibrary, type Recording, type Transfer, type Volume } from './device-library';
import type { RewindContext } from './rewind';

type Session = { id: string; transcriptionRoute: string; status: string; deviceSummary: boolean; deviceAudio: boolean;
  summary?: string; title?: string; audioAvailable?: boolean; transcriptionIncomplete?: boolean };
type Receipt = { status: string; sequence: number; streamId: string; batchId: string };
type Ticket = { status: string; receipt?: Receipt; url?: string; headers?: Record<string, string> };
type Part = { partId: string; sequence: number; startedAt: string; endedAt: string };

function identity(id: string, sequence: number, kind: string) {
  const hex = digest([id, sequence, kind].join('/'));
  return [hex.slice(0, 8), hex.slice(8, 12), '5' + hex.slice(13, 16), '8' + hex.slice(17, 20), hex.slice(20, 32)].join('-');
}

export class DeviceSync {
  private timer?: NodeJS.Timeout;
  private stopped = false;
  private availableAt = 0;
  private readonly running = new Map<Transfer, AbortController>();
  constructor(private readonly library: DeviceLibrary, private readonly account: RewindContext) {
    account.signal.addEventListener('abort', () => this.stop(), { once: true });
  }

  stop() {
    this.stopped = true;
    clearTimeout(this.timer);
    for (const controller of this.running.values()) controller.abort();
  }

  authorize(r: Recording, channel: Channel) {
    ensure(!r[channel] && !r.deleting && r.endedAt && r.count && r.issue !== 'recovery');
    ensure(channel === 'audio' || r.speech === 'complete');
    const volumes: Volume[] = [];
    let characters = 0;
    for (let index = 0; index < r.count; index++) {
      const n = channel === 'summary' ? this.library.lines(r, index).reduce((sum, line) => sum + line.text.length, 0) : 0;
      if (!volumes.length || volumes.at(-1)!.size === 4000 || characters + n > 990_000) {
        volumes.push({ id: randomUUID(), offset: index, size: 0, sent: 0 });
        characters = 0;
      }
      characters += n;
      volumes.at(-1)!.size++;
    }
    const job: Transfer = { state: this.account.offline ? 'waiting' : 'pending', volumes };
    this.library.save({ ...r, [channel]: job });
    r[channel] = job;
    this.wake();
  }

  audioRemoved(id: string) {
    for (const r of this.library.items.values()) {
      const job = r.audio;
      if (!job || job.revoke || !job.volumes.some(volume => volume.id === id)) continue;
      this.running.get(job)?.abort();
      const remaining = job.volumes.filter(volume => volume.id !== id);
      r.audio = remaining.length ? { volumes: remaining, state: 'failed' } : undefined;
      this.library.save(r);
      return;
    }
  }

  remove(r: Recording, kind: Channel | 'delete') {
    const next = { ...r };
    for (const channel of ['audio', 'summary'] as const) {
      const job = r[channel];
      if (!job || (kind !== 'delete' && channel !== kind)) continue;
      this.running.get(job)?.abort();
      const volumes = job.volumes.filter(v => !v.cleaned && (v.attempted || v.registered)).map(v => ({ ...v, result: undefined }));
      next[channel] = volumes.length ? { volumes, revoke: true, state: 'removing' } : undefined;
    }
    if (kind === 'delete') next.deleting = true;
    this.library.save(next);
    Object.assign(r, next);
    this.wake();
    if (r.deleting) this.library.purge(r);
  }

  wake() {
    if (this.stopped || this.account.signal.aborted) return;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => this.drive(), 0);
    this.timer.unref();
  }

  private drive() {
    if (this.stopped || this.account.signal.aborted) return;
    let next = Infinity;
    const tasks: { r: Recording; channel: Channel; job: Transfer }[] = [];
    for (const r of this.library.items.values()) {
      if (r.deleting) {
        try { this.library.purge(r); } catch { next = 30_000; }
      }
      if (this.account.offline) continue;
      for (const channel of ['summary', 'audio'] as const) {
        const job = r[channel];
        if (!job || this.running.has(job) || ['complete', 'failed', 'consent'].includes(job.state)) continue;
        const wait = (job.next ?? 0) - Date.now();
        if (wait > 0) next = Math.min(next, wait);
        else tasks.push({ r, channel, job });
      }
    }
    tasks.sort((a, b) => Number(!!b.job.revoke) - Number(!!a.job.revoke));
    for (const { r, channel, job } of tasks) {
      if (this.running.size >= 3) break;
      const controller = new AbortController();
      this.running.set(job, controller);
      const signal = AbortSignal.any([controller.signal, this.account.signal]);
      void this.deliver(r, channel, job, signal).catch(error => {
        if (signal.aborted || r[channel] !== job) return;
        const terminal = error instanceof ApiError && error.status >= 400 && error.status < 500 &&
          ![401, 408, 429].includes(error.status) && error.code !== 'upload_incomplete';
        if (job.revoke || job.state === 'removing') this.backoff(job, true);
        else if (terminal) job.state = error.code === 'ai_consent_required' ? 'consent' : 'failed';
        else this.backoff(job, false);
      }).finally(() => {
        this.running.delete(job);
        if (!signal.aborted && this.library.items.get(r.id) === r) {
          try { this.library.save(r); } catch { this.backoff(job, !!job.revoke); }
        }
        this.wake();
      });
    }
    if (Number.isFinite(next)) {
      this.timer = setTimeout(() => this.drive(), Math.min(next, 60_000));
      this.timer.unref();
    }
  }

  private backoff(job: Transfer, removing: boolean) {
    job.state = removing ? 'removing' : 'waiting';
    job.delay = Math.min((job.delay ?? 1500) * 2, 60_000);
    job.next = Date.now() + job.delay;
  }

  private async deliver(r: Recording, channel: Channel, job: Transfer, signal: AbortSignal) {
    const api = this.account.api;
    const summary = channel === 'summary';
    const request = async <T>(path: string, body?: unknown, method?: string) => {
      signal.throwIfAborted();
      if (method !== 'DELETE') {
        const at = Math.max(this.availableAt, Date.now());
        this.availableAt = at + 200;
        if (at > Date.now()) await wait(at - Date.now(), undefined, { signal });
        signal.throwIfAborted();
      }
      const value = await api.request<T>(path, body, signal, undefined, method);
      signal.throwIfAborted();
      return value;
    };
    this.library.save(r);
    if (!job.revoke && !job.volumes.some(v => v.result !== undefined && !v.cleaned)) {
      const profile = await request<{ deviceTranscription?: boolean; aiConsent?: boolean }>('/profile');
      if (profile.deviceTranscription !== true) return this.backoff(job, false);
      if (summary && profile.aiConsent !== true) { job.state = 'consent'; return; }
    }
    for (const v of job.volumes) {
      if (v.cleaned) continue;
      const path = '/listening/sessions/' + v.id;
      const remove = async () => {
        this.library.save(r);
        await request(path + '/device-' + channel, undefined, 'DELETE');
        signal.throwIfAborted();
        v.cleaned = true;
        this.library.save(r);
      };
      if (job.revoke || v.result !== undefined) {
        await remove();
        signal.throwIfAborted();
        if (!job.revoke) {
          job.state = 'pending';
          job.next = undefined;
          return;
        }
        continue;
      }
      if (!summary && v.sent === v.size) continue;
      const parts = this.library.parts(r).slice(v.offset, v.offset + v.size)
        .map(({ startedAt, endedAt }, i) => ({ sequence: i + 1, partId: identity(v.id, i + 1, 'part'), startedAt, endedAt }));
      ensure(parts.length === v.size);
      const session = async (route: string, body?: unknown) => {
        const { session } = await request<{ session: Session }>(route, body);
        if (session?.id !== v.id || session.transcriptionRoute !== 'device' || session.deviceAudio !== !summary || session.deviceSummary !== summary)
          throw new ApiError(409, 'Unexpected authorization');
        return session;
      };
      if (!v.registered) {
        v.attempted = true;
        this.library.save(r);
        const endedAt = parts.at(-1)!.endedAt;
        await session('/listening/sessions', { sessionId: v.id, startedAt: parts[0].startedAt, plannedEndAt: endedAt,
          timeZone: r.timeZone, source: 'desktop', transcriptionRoute: 'device', deviceAudio: !summary, deviceSummary: summary });
        await session(path + '/end', { endedAt, reason: r.reason ?? 'manual', parts });
        signal.throwIfAborted();
        v.registered = true;
        this.library.save(r);
      }
      while (v.sent < v.size) {
        signal.throwIfAborted();
        const part = parts[v.sent];
        const segment = { segmentId: identity(v.id, part.sequence, 'segment'), startedAt: part.startedAt, endedAt: part.endedAt };
        const index = v.offset + v.sent;
        if (summary) {
          const body = { ...part, status: 'transcribed', locale: r.locale, segments: [segment], utterances: this.library.lines(r, index) };
          this.pin(r, v, digest(JSON.stringify(body)));
          const received = await request<Part & { status: string }>(path + '/transcripts', body);
          ensure(received.partId === part.partId && received.sequence === part.sequence && received.status === 'transcribed');
        } else {
          const audio = this.library.bytes(r, index);
          const batch = { batchId: part.partId, streamId: v.id, sessionId: v.id, sequence: part.sequence };
          const item = { ...segment, mimeType: 'audio/mp4' };
          const bytes = Buffer.from(JSON.stringify({ ...batch, items: [{ ...item, audio: audio.toString('base64') }] }));
          const sha256 = digest(bytes);
          this.pin(r, v, sha256);
          const ticket = await request<Ticket>('/listening/device-audio', {
            batch: { ...batch, items: [{ ...item, audioBytes: audio.length }] }, byteLength: bytes.length, sha256,
          });
          ensure(['accepted', 'uploaded', 'upload'].includes(ticket.status));
          if (ticket.status === 'upload') await api.putDeviceAudio(ticket, bytes, signal);
          const receipt = ticket.status === 'accepted' ? ticket.receipt :
            await request<Receipt>('/listening/device-audio/' + part.partId + '/complete', {});
          ensure(receipt?.status === 'accepted' && receipt.batchId === part.partId && receipt.streamId === v.id && receipt.sequence === part.sequence);
        }
        signal.throwIfAborted();
        v.sent++;
        v.fingerprint = undefined;
        job.next = job.delay = undefined;
        job.state = 'pending';
        this.library.save(r);
      }
      if (!summary) continue;
      const result = await session(path);
      signal.throwIfAborted();
      if (result.status === 'failed' || result.transcriptionIncomplete) { job.state = 'failed'; return; }
      if (result.status !== 'summarized' && result.status !== 'empty') return this.backoff(job, false);
      if (result.status === 'summarized') ensure(typeof result.summary === 'string' && result.summary.trim());
      v.result = [result.title, result.summary].filter(Boolean).join('\n\n');
      job.state = 'removing';
      this.library.save(r);
      await remove();
      signal.throwIfAborted();
      job.state = 'pending';
    }
    if (job.revoke) delete r[channel];
    else if (summary && !job.volumes.some(v => v.result)) job.state = 'failed';
    else job.state = 'complete';
  }

  private pin(r: Recording, v: Volume, hash: string) {
    if (v.fingerprint && v.fingerprint !== hash) throw new ApiError(409, 'Changed content');
    v.fingerprint = hash;
    this.library.save(r);
  }
}
