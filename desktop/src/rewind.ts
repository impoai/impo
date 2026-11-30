// Native capture and its durable device outbox have independent lifetimes. Recovery never
// opens a microphone, changes the owning account, or recreates a confirmed server session.
import type { DesktopRewindState } from '../../contracts/desktop';
import { ApiError, DesktopApi } from './api';
import { RewindStore, sameOwner, matchingReceipt, type RewindManifest, type RewindOwner } from './rewind-store';
import type { HelperAudioStatus, HelperStatus } from './native/mac-helper';
export { parsePartName } from './rewind-store';

export interface RewindHelper {
  ready(): Promise<boolean>;
  failure(): string;
  status(): Promise<HelperStatus>;
  request(what: 'screen' | 'accessibility' | 'microphone', pane?: boolean): Promise<HelperStatus>;
  audioStart(directory: string, partSeconds: number, microphone: boolean): Promise<HelperAudioStatus>;
  audioStatus(): Promise<HelperAudioStatus>;
  audioStop(): Promise<HelperAudioStatus>;
}
export interface RewindContext { owner: RewindOwner; api: DesktopApi; signal: AbortSignal }
function loginIdentity(token: string): string | undefined {
  try {
    const claims = JSON.parse(Buffer.from(token.split('.')[1], 'base64url').toString());
    if (typeof claims.sub === 'string' && typeof claims.sid === 'string') return `${claims.sub}\n${claims.sid}`;
  } catch { /* Development fixtures have no JWT claims; main still verifies their account. */ }
}
/** One verified login. Token renewal cannot retarget an already-created API to another account. */
export class RewindAccount implements RewindContext {
  readonly owner: RewindOwner;
  readonly api: DesktopApi;
  private readonly controller = new AbortController();
  private readonly login: string | undefined;
  get signal() { return this.controller.signal; }
  constructor(origin: string, account: string, private token: string, fetcher?: typeof fetch) {
    this.owner = Object.freeze({ origin: new URL(origin).origin, account });
    this.login = loginIdentity(token);
    this.api = new DesktopApi(this.owner.origin, () => { this.signal.throwIfAborted(); return this.token; }, fetcher);
  }
  acceptsRefresh(token: string) { return !this.signal.aborted && loginIdentity(token) === this.login; }
  refresh(token: string) {
    this.signal.throwIfAborted();
    if (!this.acceptsRefresh(token)) throw new Error('Rewind login session changed');
    this.token = token;
  }
  dispose() { this.controller.abort(); this.token = ''; }
}
export interface RewindOptions {
  helper: RewindHelper | undefined;
  account: () => RewindContext | undefined;
  directory: string;
  log?: (line: string) => void;
  now?: () => number;
  partSeconds?: number;
  microphoneWaitMs?: number;
  timeZone?: () => string;
  sleep?: (ms: number) => Promise<void>;
  ended?: (alert: { title: string; body: string }) => void;
  /** Pure file-store seam for crash and failed-write tests. */
  store?: RewindStore;
}
type Operation = { context: RewindContext; epoch: number; signal: AbortSignal };
const issues: Record<string, string> = {
  session_missing: 'This Rewind is no longer on the server. Its remaining audio is saved on this Mac and will not be registered again.',
  conflict: 'A saved Rewind could not be matched to its server record. Its audio is still on this Mac.',
  receipt_mismatch: 'The upload receipt did not match this Rewind. Its audio is still on this Mac.',
  part_invalid: 'A saved audio part could not be uploaded. Its original file is still on this Mac.',
  unknown_output: 'An interrupted audio file needs recovery. Its original file is still on this Mac.',
  storage_error: 'Some saved Rewind files could not be read or saved. Their original files have been retained.',
  upload_failed: 'Your Rewind is saved on this Mac. Retry sync when a connection is available.',
  owner_unavailable: 'This Rewind belongs to a group you can no longer use. Its audio is saved on this Mac and is not uploaded.',
};
/** The server refused the recording's pinned Family; it is never re-routed to Personal. */
const ownerUnavailable = (failure: unknown) => failure instanceof ApiError && failure.status === 403 && failure.code === 'owner_unavailable';
const sleep = (ms: number) => new Promise<void>(resolve => setTimeout(resolve, ms));

export class DesktopRewind {
  private readonly store: RewindStore;
  private status: DesktopRewindState['status'] = 'idle';
  private session: RewindManifest | undefined;
  private sources: DesktopRewindState['sources'];
  private level = 0;
  private error: string | undefined;
  private activity = '';
  private permissions = { screen: 'unknown', microphone: 'unknown' };
  private timer: NodeJS.Timeout | undefined;
  private epoch = 0;
  private controller = new AbortController();
  private healthWork: Promise<void> | undefined;
  private uploadWork: { epoch: number; promise: Promise<void>; again: boolean; retry: boolean } | undefined;
  private captureWork: Promise<unknown> = Promise.resolve();
  private recovery: DesktopRewindState['recovery'];
  private recoveryOwner: RewindOwner | undefined;

  constructor(private readonly options: RewindOptions) { this.store = options.store ?? new RewindStore(options.directory); }
  private now() { return this.options.now?.() ?? Date.now(); }
  private operation(): Operation {
    const context = this.options.account();
    if (!context) throw new Error('Sign in first');
    context.signal.throwIfAborted();
    if (new URL(context.api.origin).origin !== context.owner.origin) throw new Error('Rewind account origin does not match its API');
    return { context, epoch: this.epoch, signal: AbortSignal.any([context.signal, this.controller.signal]) };
  }
  private check(operation: Operation) {
    operation.signal.throwIfAborted();
    if (operation.epoch !== this.epoch || this.options.account() !== operation.context) throw new Error('Rewind account changed');
  }
  /** Every request of a recording carries the owner pinned in its manifest. */
  private async request<T>(operation: Operation, manifest: RewindManifest, path: string, body?: unknown): Promise<T> {
    this.check(operation);
    let result: T;
    try { result = await operation.context.api.request<T>(path, body, operation.signal, manifest.ownerId); }
    catch (failure) {
      this.check(operation);
      if (failure instanceof ApiError) throw failure;
      throw new ApiError(503, 'The upload response is uncertain; saved files will be retried.', 'upload_unavailable');
    }
    this.check(operation); return result;
  }
  private capture<T>(action: () => Promise<T>): Promise<T> {
    const next = this.captureWork.catch(() => undefined).then(action);
    this.captureWork = next; return next;
  }
  state(): DesktopRewindState {
    const account = this.options.account(), session = this.session;
    const owns = account && session && sameOwner(account.owner, session.owner) && !account.signal.aborted;
    return {
      status: owns || this.status === 'starting' ? this.status : 'idle', available: !!this.options.helper,
      ...(owns ? { sessionId: session.id, startedAt: new Date(session.startedAt).toISOString(), plannedEndAt: new Date(session.plannedEndAt).toISOString() } : {}),
      ...(owns && this.sources ? { sources: this.sources } : {}), uploaded: owns ? session.parts.filter(p => p.receipt).length : 0,
      pending: owns ? session.parts.filter(p => !p.receipt && !p.deleted).length : 0,
      level: owns ? this.level : 0, permissions: { ...this.permissions }, activity: this.activity,
      ...(this.error ? { error: this.error } : {}),
      ...(account && this.recoveryOwner && sameOwner(account.owner, this.recoveryOwner) ? { recovery: this.recovery } : {}),
    };
  }
  private inventory() {
    const account = this.options.account(); if (!account || account.signal.aborted) return;
    this.recoveryOwner = account.owner;
    try {
      const { sessions, unreadable } = this.store.list(account.owner);
      const pending = sessions.filter(m => m.id !== this.session?.id);
      const issue = pending.find(m => m.issue)?.issue;
      this.recovery = { pendingSessions: pending.length, pendingParts: pending.reduce((sum, m) => sum + m.parts.filter(p => !p.receipt && !p.deleted).length, 0),
        blockedSessions: pending.filter(m => m.issue && m.issue !== 'upload_failed').length + unreadable,
        legacySessions: this.store.legacyCount(), ...(unreadable ? { message: issues.storage_error } : issue ? { message: issues[issue] ?? issues.storage_error } : {}) };
    } catch { this.recovery = { pendingSessions: 0, pendingParts: 0, blockedSessions: 1, legacySessions: 0, message: issues.storage_error }; }
  }
  async refresh(): Promise<DesktopRewindState> {
    const helper = this.options.helper;
    if (helper && this.status === 'idle') {
      try { if (await helper.ready()) { const status = await helper.status(); this.permissions = { screen: status.screen, microphone: status.microphone }; } } catch { /* Preserve the last permission observation. */ }
    }
    this.inventory(); return this.state();
  }
  async start(hours: number, ownerId?: string): Promise<DesktopRewindState> {
    const helper = this.options.helper;
    if (!helper) throw new Error('Rewind on this computer needs the macOS helper, which this build does not carry');
    if (![1, 2, 3, 8].includes(hours)) throw new Error('Choose 1, 2, 3 or 8 hours');
    if (this.status !== 'idle') throw new Error('A Rewind is already running on this Mac');
    const operation = this.operation();
    this.status = 'starting'; this.error = undefined; this.activity = 'Starting…';
    let manifest: RewindManifest | undefined;
    try {
      await this.captureWork.catch(() => undefined); this.check(operation);
      if (!await helper.ready()) throw new Error(helper.failure() || 'The helper did not start');
      this.check(operation); let permissions = await helper.status(); this.check(operation);
      if (permissions.microphone === 'unknown') {
        this.activity = 'Allow the microphone to record your own voice…';
        await helper.request('microphone'); this.check(operation);
        const deadline = this.now() + (this.options.microphoneWaitMs ?? 120_000);
        while (permissions.microphone === 'unknown' && this.now() < deadline) {
          await (this.options.sleep ?? sleep)(500); this.check(operation);
          permissions = await helper.status(); this.check(operation);
        }
      }
      this.permissions = { screen: permissions.screen, microphone: permissions.microphone };
      if (permissions.screen !== 'granted' && permissions.microphone !== 'granted') throw new Error('Screen Recording is off for Impo Computer Use. Allow Screen Recording or Microphone in System Settings.');
      const at = this.now();
      manifest = this.store.create(operation.context.owner, at, at + hours * 3_600_000, this.options.timeZone?.() ?? 'UTC', ownerId);
      await this.registerInitial(operation, manifest);
      const audio = await this.capture(async () => {
        this.check(operation);
        const result = await helper.audioStart(this.store.path(manifest!.owner, manifest!.id), this.options.partSeconds ?? 30, permissions.microphone === 'granted');
        try { this.check(operation); } catch (error) { await helper.audioStop().catch(() => undefined); throw error; }
        return result;
      });
      this.check(operation);
      this.session = this.store.read(manifest.owner, manifest.id); this.sources = { systemAudio: audio.system_audio, microphone: audio.microphone };
      this.status = 'recording'; this.activity = `Recording · ends at ${this.clock(manifest.plannedEndAt)}`;
      this.timer = setInterval(() => void this.tick(), 2000); this.timer.unref?.();
      this.inventory(); return this.state();
    } catch (failure) {
      if (operation.epoch === this.epoch && this.options.account() === operation.context) {
        if (manifest) {
          try { this.store.close(manifest.owner, manifest.id, this.now()); } catch { /* Preserve all output for recovery. */ }
        }
        this.status = 'idle'; this.activity = ''; this.error = this.describe(failure); this.inventory();
      }
      throw new Error(this.describe(failure));
    }
  }
  /** Stop capture now. Delivery can continue while the recorder is idle. */
  async stop(reason: 'manual' | 'duration' = 'manual'): Promise<DesktopRewindState> {
    if (this.status !== 'recording') return this.state();
    const operation = this.operation();
    await this.finishCapture(operation, reason);
    await this.sync(false); return this.state();
  }
  private async finishCapture(operation: Operation, reason: 'manual' | 'duration') {
    const manifest = this.session; if (!manifest) return;
    const endedAt = reason === 'duration' ? manifest.plannedEndAt : Math.min(this.now(), manifest.plannedEndAt);
    this.status = 'ending'; this.activity = 'Finishing the last part…';
    try { await this.capture(() => this.options.helper!.audioStop()); } catch { /* Retain unfinished helper files. */ }
    this.check(operation);
    try { this.store.close(manifest.owner, manifest.id, endedAt, reason); }
    catch { this.error = issues.storage_error; }
    if (this.timer) clearInterval(this.timer); this.timer = undefined;
    this.session = undefined; this.sources = undefined; this.level = 0; this.status = 'idle';
    this.activity = 'Recording stopped. Saved audio will sync when a connection is available.';
    this.inventory();
  }
  /** Invalidate first: an old request completion can no longer delete files or send another part. */
  async abandon(): Promise<void> {
    this.controller.abort(); this.controller = new AbortController(); this.epoch++;
    const manifest = this.session; this.session = undefined;
    if (this.timer) clearInterval(this.timer); this.timer = undefined;
    this.sources = undefined; this.level = 0; this.status = 'idle'; this.activity = ''; this.error = undefined;
    this.recovery = undefined; this.recoveryOwner = undefined;
    await this.capture(async () => { await this.options.helper?.audioStop(); }).catch(() => undefined);
    if (manifest) { try { this.store.close(manifest.owner, manifest.id, Math.min(this.now(), manifest.plannedEndAt)); } catch { /* Keep original files. */ } }
  }
  async tick(): Promise<void> {
    // Health/deadline checks do not wait behind a slow network request.
    if (!this.healthWork) this.healthWork = this.health().catch(() => undefined).finally(() => { this.healthWork = undefined; });
    await this.healthWork; await this.sync(false);
  }
  private async health() {
    if (this.status !== 'recording' || !this.session || !this.options.helper) return;
    const operation = this.operation(), manifest = this.session;
    if (this.now() >= manifest.plannedEndAt) {
      await this.finishCapture(operation, 'duration');
      const hours = Math.round((manifest.plannedEndAt - manifest.startedAt) / 3_600_000);
      this.options.ended?.({ title: 'Rewind saved', body: `It stopped after the ${hours === 1 ? '1 hour' : `${hours} hours`} you chose.` }); return;
    }
    let audio: HelperAudioStatus;
    try { audio = await this.options.helper.audioStatus(); }
    catch { this.check(operation); await this.finishCapture(operation, 'manual'); this.options.ended?.({ title: 'Rewind stopped', body: 'The recording stopped on its own. What it recorded is saved.' }); return; }
    this.check(operation);
    if (this.status !== 'recording' || this.session?.id !== manifest.id) return;
    this.level = audio.level; this.sources = { systemAudio: audio.system_audio, microphone: audio.microphone };
    if (!audio.recording) { await this.finishCapture(operation, 'manual'); this.options.ended?.({ title: 'Rewind stopped', body: 'The recording stopped on its own. What it recorded is saved.' }); }
  }
  async retryUploads(): Promise<DesktopRewindState> { await this.sync(true); return this.state(); }
  private async sync(explicit: boolean) {
    if (!this.options.account()) return;
    const operation = this.operation();
    if (this.uploadWork?.epoch === operation.epoch) {
      this.uploadWork.again = true; this.uploadWork.retry ||= explicit; return this.uploadWork.promise;
    }
    const previous = this.uploadWork?.promise;
    const promise = (async () => {
      await previous?.catch(() => undefined); this.check(operation);
      do {
      const retryBlocked = this.uploadWork?.retry === true;
      if (this.uploadWork) { this.uploadWork.again = false; this.uploadWork.retry = false; }
      const { sessions } = this.store.list(operation.context.owner);
      for (const saved of sessions) {
        this.check(operation);
        if (this.status === 'starting') break;
        try {
          let manifest = this.store.seal(saved.owner, saved.id);
          if (saved.id !== this.session?.id && !manifest.ended) manifest = this.store.close(saved.owner, saved.id);
          this.store.cleanup(manifest);
          if (manifest.endAccepted) { this.store.prune(manifest); continue; }
          if (manifest.issue === 'session_missing' || (manifest.issue && manifest.issue !== 'upload_failed' && !retryBlocked)) continue;
          await this.upload(operation, manifest);
        } catch (failure) {
          this.check(operation);
          const issue = ownerUnavailable(failure) ? 'owner_unavailable' : failure instanceof ApiError
            ? failure.code === 'session_unknown' || failure.code === 'session_deleted' || failure.status === 404 ? 'session_missing'
              : failure.status === 409 ? 'conflict' : failure.status >= 400 && failure.status < 500 && ![401, 408, 429].includes(failure.status) ? 'part_invalid' : 'upload_failed'
            : failure instanceof Error && failure.message === 'receipt_mismatch' ? 'receipt_mismatch' : failure instanceof Error && failure.message === 'part_invalid' ? 'part_invalid' : 'storage_error';
          this.store.update(saved.owner, saved.id, value => { value.issue = issue; });
          if (saved.id === this.session?.id) this.error = issues[issue];
          if (failure instanceof ApiError && failure.status === 401) break;
        }
      }
      } while (this.uploadWork?.again && operation.epoch === this.epoch);
    })().catch(failure => {
      if (operation.epoch === this.epoch && this.options.account() === operation.context && !operation.signal.aborted) {
        this.error = issues.storage_error; this.options.log?.('rewind: recovery deferred; saved files retained');
      }
    }).finally(() => {
      if (this.uploadWork?.promise === promise) this.uploadWork = undefined;
      if (operation.epoch === this.epoch && this.options.account() === operation.context) {
        if (this.session) { try { this.session = this.store.read(this.session.owner, this.session.id); } catch { this.error = issues.storage_error; } }
        this.inventory();
      }
    });
    this.uploadWork = { epoch: operation.epoch, promise, again: false, retry: explicit }; return promise;
  }
  private registration(manifest: RewindManifest) {
    return { sessionId: manifest.id, startedAt: new Date(manifest.startedAt).toISOString(), plannedEndAt: new Date(manifest.plannedEndAt).toISOString(), timeZone: manifest.timeZone, source: 'desktop' };
  }
  private async registerInitial(operation: Operation, manifest: RewindManifest) {
    if (manifest.registered) return;
    await this.request(operation, manifest, '/listening/sessions', this.registration(manifest));
    this.store.update(manifest.owner, manifest.id, value => { value.registered = true; });
  }
  private async upload(operation: Operation, manifest: RewindManifest) {
    await this.registerInitial(operation, manifest);
    if (manifest.batchIds && !manifest.manifestAccepted) {
      await this.request(operation, manifest, '/listening/sessions', { ...this.registration(manifest), batchIds: manifest.batchIds, existingOnly: true });
      manifest = this.store.update(manifest.owner, manifest.id, value => { value.manifestAccepted = true; });
    }
    for (const part of manifest.parts.filter(p => !p.receipt && !p.deleted)) {
      this.check(operation);
      const audio = this.store.audio(manifest, part).toString('base64');
      if (!audio.length || audio.length > 1_048_576) throw new Error('part_invalid');
      let receipt: unknown, deleted = false;
      try {
        receipt = await this.request(operation, manifest, '/listening/batches', { batchId: part.batchId, streamId: manifest.streamId, sequence: part.sequence, sessionId: manifest.id,
          items: [{ segmentId: part.segmentId, startedAt: part.startedAt, endedAt: part.endedAt, mimeType: 'audio/mp4', audio }] });
      } catch (failure) {
        this.check(operation);
        if (failure instanceof ApiError && failure.status === 410 && failure.code === 'batch_deleted') deleted = true;
        else throw failure;
      }
      this.check(operation);
      if (!deleted && !matchingReceipt(receipt, manifest, part)) throw new Error('receipt_mismatch');
      this.store.acknowledge(manifest, part, receipt, deleted);
    }
    this.check(operation);
    manifest = this.store.update(manifest.owner, manifest.id, value => { delete value.issue; });
    if (manifest.ended) {
      if (!manifest.batchIds || this.store.hasUnknown(manifest)) { this.store.update(manifest.owner, manifest.id, value => { value.issue = 'unknown_output'; }); return; }
      if (manifest.parts.some(part => !part.receipt && !part.deleted) || !manifest.manifestAccepted) return;
      await this.request(operation, manifest, `/listening/sessions/${manifest.id}/end`, { endedAt: new Date(manifest.ended.at).toISOString(), reason: manifest.ended.reason });
      manifest = this.store.update(manifest.owner, manifest.id, value => { value.endAccepted = true; });
      this.store.prune(manifest);
    }
    if (manifest.id === this.session?.id) this.error = undefined;
  }
  private clock(at: number) { return new Date(at).toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' }); }
  private describe(error: unknown) {
    if (ownerUnavailable(error)) return 'This group is no longer available. Switch to Personal to start a Rewind.';
    if (error instanceof ApiError && error.code === 'subscription_required') return 'Rewinds longer than 1 hour are part of Impo Pro. Choose 1 hour, or subscribe on your iPhone.';
    return error instanceof Error ? error.message : 'Rewind could not start. Saved files have been retained.';
  }
}
