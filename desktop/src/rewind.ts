// Rewind on this Mac (contracts/echo-sessions.md, Sources: `desktop`). The helper records what
// plays on the machine mixed with the microphone into numbered AAC parts (mac/computer-use/
// Sources/AudioCapture.swift); this class is the device: it registers the session, uploads each
// finished part as one batch, keeps the same batch id for a part until the server has it, stops
// at the planned end, and ends the session once every part has its receipt. The server's
// abandonment timer covers a shell that dies mid-session; the parts left on disk go up when the
// next session starts on this machine (`recoverLeftovers`), as late batches of their session.
//
// Nothing here needs Electron: main.ts passes the helper, the API and the directory in, and the
// tests drive it with fakes and a clock of their own.
import { randomUUID } from 'node:crypto';
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync } from 'node:fs';
import { join } from 'node:path';
import type { DesktopRewindState } from '../../contracts/desktop';
import { ApiError, type DesktopApi } from './api';
import type { HelperAudioStatus, HelperStatus } from './native/mac-helper';

/** The slice of MacHelper the recorder uses (mac-helper.ts); tests put a fake here. */
export interface RewindHelper {
  ready(): Promise<boolean>;
  failure(): string;
  status(): Promise<HelperStatus>;
  request(what: 'screen' | 'accessibility' | 'microphone', pane?: boolean): Promise<HelperStatus>;
  audioStart(directory: string, partSeconds: number, microphone: boolean): Promise<HelperAudioStatus>;
  audioStatus(): Promise<HelperAudioStatus>;
  audioStop(): Promise<HelperAudioStatus>;
}

export interface RewindOptions {
  /** Undefined when this build cannot record (no macOS helper). */
  helper: RewindHelper | undefined;
  /** The signed-in API, or undefined when nobody is signed in. */
  api: () => DesktopApi | undefined;
  /** Where the session directories live (one per session, parts inside). */
  directory: string;
  log?: (line: string) => void;
  now?: () => number;
  /** Seconds of audio per part (the batch limit allows up to 300; 60 keeps the live notes close behind). */
  partSeconds?: number;
  /** How long to wait for the person to answer the microphone dialog. */
  microphoneWaitMs?: number;
  /** Where the time zone comes from (the session's `timeZone`). */
  timeZone?: () => string;
  sleep?: (ms: number) => Promise<void>;
}

/** A finished part on disk: `part-<sequence>-<startMs>-<endMs>.m4a`, as the helper names it. */
export function parsePartName(name: string): { sequence: number; startedAt: string; endedAt: string } | undefined {
  const match = /^part-(\d+)-(\d+)-(\d+)\.m4a$/.exec(name);
  if (!match) return undefined;
  const sequence = Number(match[1]), start = Number(match[2]), end = Number(match[3]);
  if (!Number.isSafeInteger(sequence) || sequence < 1 || !Number.isSafeInteger(start) || !Number.isSafeInteger(end) || end <= start) return undefined;
  return { sequence, startedAt: new Date(start).toISOString(), endedAt: new Date(end).toISOString() };
}

/** The server's own limit on one batch's audio (listening/batch-contract.ts): base64 bytes. */
const maxBatchAudioBase64 = 1_048_576;
const sleepDefault = (ms: number) => new Promise<void>(resolve => setTimeout(resolve, ms));

interface Session {
  id: string;
  streamId: string;
  startedAt: number;
  plannedEndAt: number;
  directory: string;
  /** The batch id of each part, stable across retries. */
  batchIds: Map<number, string>;
  uploaded: number;
  /** Parts refused for good (invalid or too large): not retried, counted out of `pending`. */
  dropped: Set<number>;
}

export class DesktopRewind {
  private status: DesktopRewindState['status'] = 'idle';
  private session: Session | undefined;
  private sources: DesktopRewindState['sources'];
  private level = 0;
  private error: string | undefined;
  private activity = '';
  private permissions = { screen: 'unknown', microphone: 'unknown' };
  private ticking: Promise<void> | undefined;
  private timer: NodeJS.Timeout | undefined;
  private stopRequested: 'manual' | 'duration' | undefined;

  constructor(private readonly options: RewindOptions) {}

  private log(line: string) { this.options.log?.(`rewind: ${line}`); }
  private now() { return this.options.now?.() ?? Date.now(); }

  state(): DesktopRewindState {
    const session = this.session;
    const pending = session ? this.partsOnDisk(session.directory).filter(part => !session.dropped.has(part.sequence)).length : 0;
    return {
      status: this.status,
      available: !!this.options.helper,
      ...(session ? { sessionId: session.id, startedAt: new Date(session.startedAt).toISOString(), plannedEndAt: new Date(session.plannedEndAt).toISOString() } : {}),
      ...(this.sources ? { sources: this.sources } : {}),
      uploaded: session?.uploaded ?? 0,
      pending,
      level: this.level,
      permissions: { ...this.permissions },
      activity: this.activity,
      ...(this.error ? { error: this.error } : {}),
    };
  }

  /** Refreshes the permission words from the helper when it is running (cheap: its cached status). */
  async refresh(): Promise<DesktopRewindState> {
    const helper = this.options.helper;
    if (helper && this.status === 'idle') {
      try {
        if (await helper.ready()) {
          const status = await helper.status();
          this.permissions = { screen: status.screen, microphone: status.microphone };
        }
      } catch { /* the helper is between processes; the words stay */ }
    }
    return this.state();
  }

  /** Starts a session of `hours`; resolves once the helper records and the server knows the session. */
  async start(hours: number): Promise<DesktopRewindState> {
    const helper = this.options.helper;
    if (!helper) throw new Error('Rewind on this computer needs the macOS helper, which this build does not carry');
    if (![1, 2, 3, 8].includes(hours)) throw new Error('Choose 1, 2, 3 or 8 hours');
    if (this.status !== 'idle') throw new Error('A Rewind is already running on this Mac');
    const api = this.options.api();
    if (!api) throw new Error('Sign in first');
    this.status = 'starting'; this.error = undefined; this.activity = 'Starting…';
    try {
      if (!await helper.ready()) throw new Error(helper.failure() || 'the helper did not start');
      let status = await helper.status();
      if (status.microphone === 'unknown') {
        this.activity = 'Allow the microphone to record your own voice…';
        await helper.request('microphone');
        const deadline = this.now() + (this.options.microphoneWaitMs ?? 120_000);
        while (status.microphone === 'unknown' && this.now() < deadline) {
          await (this.options.sleep ?? sleepDefault)(500);
          status = await helper.status();
        }
      }
      this.permissions = { screen: status.screen, microphone: status.microphone };
      if (status.screen !== 'granted' && status.microphone !== 'granted')
        throw new Error('Screen Recording is off for Impo Computer Use, so this Mac’s audio cannot be recorded; switch it on under System Settings → Privacy & Security → Screen Recording');
      const id = randomUUID(), startedAt = this.now(), plannedEndAt = startedAt + hours * 3_600_000;
      const directory = join(this.options.directory, id);
      mkdirSync(directory, { recursive: true, mode: 0o700 });
      const session: Session = { id, streamId: randomUUID(), startedAt, plannedEndAt, directory, batchIds: new Map(), uploaded: 0, dropped: new Set() };
      // the registration first, and its 200: a batch for an unregistered session is refused
      await api.request('/listening/sessions', this.registration(session));
      let audio: HelperAudioStatus;
      try {
        audio = await helper.audioStart(directory, this.options.partSeconds ?? 60, status.microphone === 'granted');
      } catch (exc) {
        // registered and nothing to record: end it now rather than leave it to the abandonment timer
        await api.request(`/listening/sessions/${id}/end`, { endedAt: new Date(this.now()).toISOString(), reason: 'manual' }).catch(() => undefined);
        rmSync(directory, { recursive: true, force: true });
        throw exc;
      }
      this.session = session;
      this.sources = { systemAudio: audio.system_audio, microphone: audio.microphone };
      this.status = 'recording';
      this.stopRequested = undefined;
      this.activity = `Recording · ends at ${this.clock(plannedEndAt)}`;
      this.log(`session ${id} started for ${hours} h: system audio ${audio.system_audio}, microphone ${audio.microphone}`);
      this.timer = setInterval(() => void this.tick(), 2000);
      this.timer.unref?.();
      void this.recoverLeftovers(api, id);
      return this.state();
    } catch (exc) {
      this.status = 'idle';
      this.error = this.describe(exc);
      this.activity = '';
      this.log(`did not start: ${this.error}`);
      throw new Error(this.error);
    }
  }

  /** The person's stop (or the planned end): the recorder stops now; the end call follows the last receipt. */
  async stop(reason: 'manual' | 'duration' = 'manual'): Promise<DesktopRewindState> {
    if (this.status !== 'recording') return this.state();
    this.stopRequested = reason;
    this.status = 'ending';
    this.activity = 'Finishing the last part…';
    try { await this.options.helper?.audioStop(); } catch (exc) { this.log(`audio stop: ${this.describe(exc)}`); }
    await this.tick();
    return this.state();
  }

  /**
   * Sign-out or quit: the recorder stops and the session is left to the server's abandonment timer
   * (its parts so far are in; the ones still on disk go up as late batches with the next start here).
   */
  async abandon(): Promise<void> {
    if (!this.session) return;
    this.log(`session ${this.session.id} abandoned with ${this.session.uploaded} parts up`);
    if (this.timer) clearInterval(this.timer);
    this.timer = undefined;
    this.session = undefined;
    this.sources = undefined;
    this.level = 0;
    this.status = 'idle';
    this.activity = '';
    try { await this.options.helper?.audioStop(); } catch { /* gone already */ }
  }

  /** Every two seconds while a session runs: health, the planned end, then the parts on disk. */
  async tick(): Promise<void> {
    if (this.ticking) return this.ticking;
    this.ticking = this.step().catch(exc => this.log(`tick: ${this.describe(exc)}`)).finally(() => { this.ticking = undefined; });
    return this.ticking;
  }

  private async step(): Promise<void> {
    const session = this.session, helper = this.options.helper, api = this.options.api();
    if (!session || !helper) return;
    if (this.status === 'recording') {
      try {
        const audio = await helper.audioStatus();
        this.level = audio.level;
        this.sources = { systemAudio: audio.system_audio, microphone: audio.microphone };
        if (!audio.recording) {
          // the recorder stopped on its own (a device gone, a write error): end the session with what there is
          this.error = audio.error || 'the recorder stopped';
          this.log(`recorder stopped: ${this.error}`);
          this.stopRequested = 'manual';
          this.status = 'ending';
        }
      } catch (exc) {
        // the helper is gone: nothing records any more; end with the parts on disk
        this.error = `the helper stopped answering (${this.describe(exc)})`;
        this.stopRequested = 'manual';
        this.status = 'ending';
      }
      if (this.status === 'recording' && this.now() >= session.plannedEndAt) {
        this.log('planned end reached');
        this.stopRequested = 'duration';
        this.status = 'ending';
        this.activity = 'Finishing the last part…';
        try { await helper.audioStop(); } catch (exc) { this.log(`audio stop: ${this.describe(exc)}`); }
      }
    }
    if (!api) return;
    await this.upload(api, session);
    const left = this.partsOnDisk(session.directory).filter(part => !session.dropped.has(part.sequence)).length;
    if (this.status === 'recording') {
      this.activity = `Recording · ends at ${this.clock(session.plannedEndAt)}${left ? ` · ${left} part${left === 1 ? '' : 's'} uploading` : ''}`;
      return;
    }
    if (this.status === 'ending') {
      if (left) { this.activity = `Uploading the last ${left} part${left === 1 ? '' : 's'}…`; return; }
      const endedAt = Math.min(this.now(), session.plannedEndAt);
      await api.request(`/listening/sessions/${session.id}/end`, { endedAt: new Date(endedAt).toISOString(), reason: this.stopRequested ?? 'manual' });
      this.log(`session ${session.id} ended (${this.stopRequested}); ${session.uploaded} parts`);
      if (this.timer) clearInterval(this.timer);
      this.timer = undefined;
      rmSync(session.directory, { recursive: true, force: true });
      this.session = undefined;
      this.sources = undefined;
      this.level = 0;
      this.status = 'idle';
      this.activity = session.uploaded ? 'The Rewind is being written. Open it under Notes once it is ready.' : 'Nothing was recorded.';
    }
  }

  private registration(session: Session) {
    return { sessionId: session.id, startedAt: new Date(session.startedAt).toISOString(), plannedEndAt: new Date(session.plannedEndAt).toISOString(), timeZone: this.options.timeZone?.() ?? 'UTC', source: 'desktop' };
  }

  /** Every finished part on disk, in sequence order; the recorder's `pending/` directory is not a part. */
  private partsOnDisk(directory: string) {
    if (!existsSync(directory)) return [];
    return readdirSync(directory).map(name => ({ name, ...parsePartName(name) })).filter((part): part is { name: string; sequence: number; startedAt: string; endedAt: string } => part.sequence !== undefined).sort((a, b) => a.sequence - b.sequence);
  }

  /** Each part on disk goes up as one batch; the same ids every time until the receipt, then the file goes. */
  private async upload(api: DesktopApi, session: Session): Promise<void> {
    for (const part of this.partsOnDisk(session.directory)) {
      if (session.dropped.has(part.sequence)) continue;
      const path = join(session.directory, part.name);
      let batchId = session.batchIds.get(part.sequence);
      if (!batchId) { batchId = randomUUID(); session.batchIds.set(part.sequence, batchId); }
      const audio = readFileSync(path).toString('base64');
      if (!audio.length || audio.length > maxBatchAudioBase64) {
        this.log(`part ${part.sequence} is ${audio.length ? 'over the batch limit' : 'empty'}; dropped`);
        session.dropped.add(part.sequence);
        continue;
      }
      const body = { batchId, streamId: session.streamId, sequence: part.sequence, sessionId: session.id, items: [{ segmentId: batchId, startedAt: part.startedAt, endedAt: part.endedAt, mimeType: 'audio/mp4', audio }] };
      try {
        await api.request('/listening/batches', body);
      } catch (exc) {
        if (exc instanceof ApiError && exc.code === 'session_unknown') {
          // the registration did not survive (a server reset): register again and let the next tick retry
          this.log(`session ${session.id} unknown to the server; registering again`);
          await api.request('/listening/sessions', this.registration(session)).catch(e => this.log(`registration: ${this.describe(e)}`));
          return;
        }
        if (exc instanceof ApiError && exc.status >= 400 && exc.status < 500 && exc.status !== 401 && exc.status !== 408 && exc.status !== 429) {
          this.log(`part ${part.sequence} refused (${exc.status} ${exc.code}); dropped`);
          session.dropped.add(part.sequence);
          this.error = `part ${part.sequence} was refused: ${exc.message}`;
          continue;
        }
        this.log(`part ${part.sequence}: ${this.describe(exc)}; retrying`);
        this.error = `upload: ${this.describe(exc)}`;
        return;
      }
      const bytes = statSafe(path);
      rmSync(path, { force: true });
      session.uploaded++;
      this.error = undefined;
      this.log(`part ${part.sequence} accepted (${bytes} bytes)`);
    }
  }

  /**
   * Parts an earlier shell left behind (it died mid-session): they belong to their own session, which
   * the server has ended as abandoned; uploading them now reopens its Note (late batches). Runs after a
   * start, in the background, and never touches the running session's directory.
   */
  private async recoverLeftovers(api: DesktopApi, current: string): Promise<void> {
    if (!existsSync(this.options.directory)) return;
    for (const name of readdirSync(this.options.directory)) {
      if (name === current || !/^[0-9a-f-]{36}$/.test(name)) continue;
      const directory = join(this.options.directory, name);
      const parts = this.partsOnDisk(directory);
      if (!parts.length) { rmSync(directory, { recursive: true, force: true }); continue; }
      const leftover: Session = { id: name, streamId: randomUUID(), startedAt: 0, plannedEndAt: 0, directory, batchIds: new Map(), uploaded: 0, dropped: new Set() };
      this.log(`uploading ${parts.length} leftover parts of session ${name}`);
      await this.upload(api, leftover).catch(exc => this.log(`leftovers: ${this.describe(exc)}`));
      if (!this.partsOnDisk(directory).some(part => !leftover.dropped.has(part.sequence))) rmSync(directory, { recursive: true, force: true });
    }
  }

  private clock(at: number) {
    return new Date(at).toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' });
  }

  private describe(exc: unknown): string {
    if (exc instanceof ApiError) {
      if (exc.code === 'subscription_required') return 'Rewinds longer than 1 hour are part of Impo Pro. Choose 1 hour, or subscribe on your iPhone.';
      return exc.message;
    }
    return String((exc as Error)?.message ?? exc);
  }
}

function statSafe(path: string): number {
  try { return statSync(path).size; } catch { return 0; }
}
