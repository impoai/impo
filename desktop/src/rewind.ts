import { desktopLanguage, t } from "./language";
import type { DesktopLocalRewind, DesktopRewindScope, DesktopRewindState } from '../../contracts/desktop';
import { ApiError, DesktopApi } from './api';
import { RewindStore, digest, sameOwner, type RewindOwner, type RewindPartFile, type RewindSession } from './rewind-store';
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
export interface RewindContext { readonly offline?: boolean; owner: RewindOwner; api: DesktopApi; signal: AbortSignal }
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
  get offline() { return !this.token; }
  get binding() { return this.login ? digest(this.owner.origin + '\n' + this.login) : undefined; }
  constructor(origin: string, account: string, private token: string, fetcher?: typeof fetch, sessionId?: string) {
    this.owner = Object.freeze({ origin: new URL(origin).origin, account });
    this.login = sessionId ? account + "\n" + sessionId : loginIdentity(token);
    this.api = new DesktopApi(this.owner.origin, () => {
      this.signal.throwIfAborted();
      if (this.offline) throw new Error(t('client.couldNotReachImpoCheck'));
      return this.token;
    }, fetcher);
  }
  acceptsRefresh(token: string) { return !this.signal.aborted && loginIdentity(token) === this.login; }
  refresh(token: string) {
    this.signal.throwIfAborted();
    if (!this.acceptsRefresh(token)) throw new Error(t("desktop.rewind.rewindLoginSessionChanged"));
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
  stopUploadMs?: number;
  timeZone?: () => string;
  sleep?: (ms: number) => Promise<void>;
  ended?: (alert: { title: string; body: string }) => void;
  /** Pure file-store seam for crash and failed-write tests. */
  store?: RewindStore;
}
type Operation = { context: RewindContext; epoch: number; signal: AbortSignal };
export const rewindCopy = {
  get planLimit() { return t("desktop.rewind.impoFreeRecords1Hour"); },
  get consent() { return t("desktop.rewind.allowAiProcessingImpoUse"); },
  get offline() { return t("desktop.rewind.rewindNeedsConnectionStart"); },
  get waiting() { return t("desktop.rewind.noConnectionSyncsLater"); },
  get refused() { return t("desktop.rewind.someAudioRefused"); },
  get microphoneLost() { return t("desktop.rewind.microphoneLost"); },
  get macSoundLost() { return t("desktop.rewind.macSoundLost"); },
  get nothingRecorded() { return t("desktop.rewind.nothingRecorded"); },
  get stoppedAlone() { return t("desktop.rewind.recordingStoppedItsOwnWhat"); },
  dropped: (ms: number) => t("desktop.rewind.someAudioDidnTReach", { minutes: Math.round(ms / 60_000) }),
} as const;
const uploadInterrupted = () => rewindCopy.waiting;
const partRefused = () => rewindCopy.refused;
const duration = (parts: RewindPartFile[]) => parts.reduce((ms, part) => ms + Date.parse(part.endedAt) - Date.parse(part.startedAt), 0);
const registrationInterrupted = () => t("desktop.rewind.waitingToRegister");
const deferredRegistration = () => t("desktop.rewind.waitingToSync");
const audioKept = () => t("desktop.rewind.audioKept");
const microphoneAlertMs = 5000;
const partRetryMs = 10_000, endRetryMs = 60_000, endRequestMs = 10_000, endForgetMs = 86_400_000;
const refused = (failure: unknown) => failure instanceof ApiError && failure.status >= 400 && failure.status < 500 && ![401, 408, 429].includes(failure.status);
const closedByServer = (failure: unknown) => failure instanceof ApiError && failure.status === 410 && ['batch_deleted', 'session_closed'].includes(failure.code);
const sleep = (ms: number) => new Promise<void>(resolve => setTimeout(resolve, ms));
const blockedReason = (failure: unknown): NonNullable<RewindSession['blocked']> =>
  failure instanceof ApiError && failure.status === 402 ? 'plan' :
    failure instanceof ApiError && failure.status === 403 ? 'consent' : 'closed';

function rewindPartId(session: string, sequence: number, kind: string) {
  const hex = digest(`${session}/${sequence}/${kind}`);
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-5${hex.slice(13, 16)}-8${hex.slice(17, 20)}-${hex.slice(20, 32)}`;
}

export class DesktopRewind {
  private readonly store: RewindStore;
  private status: DesktopRewindState['status'] = 'idle';
  private session: RewindSession | undefined;
  private startingId: string | undefined;
  private delivery = new AbortController();
  private uploaded = 0;
  private waiting = 0;
  private droppedMs = 0;
  private retryAt = 0;
  private sources: DesktopRewindState['sources'];
  private microphoneHeard = false;
  private macSoundHeard = false;
  private microphoneLostAt: number | undefined;
  private level = 0;
  private error: string | (() => string) | undefined;
  private activity: (() => string) | undefined;
  private permissions = { screen: 'unknown', microphone: 'unknown' };
  private timer: NodeJS.Timeout | undefined;
  private endTimer: NodeJS.Timeout | undefined;
  private epoch = 0;
  private controller = new AbortController();
  private healthWork: Promise<void> | undefined;
  private uploadWork: Promise<void> | undefined;
  private finishing: Promise<void> | undefined;
  private endWork: Promise<void> | undefined;
  private readonly recovering = new Map<string, Promise<boolean>>();
  private recoveryNoticeId: string | undefined;
  private captureWork: Promise<unknown> = Promise.resolve();
  private registrationWork: Promise<unknown> = Promise.resolve();

  constructor(private readonly options: RewindOptions) { this.store = options.store ?? new RewindStore(options.directory); }

  async localBytes() {
    const account = this.options.account();
    if (!account) return 0;
    const bytes = await this.store.localBytes(account.owner);
    return this.options.account() === account ? bytes : 0;
  }
  localRecordings(scope: DesktopRewindScope): DesktopLocalRewind[] {
    const account = this.options.account();
    if (!account || account.signal.aborted || scope?.account !== account.owner.account) return [];
    const rows: DesktopLocalRewind[] = [];
    for (const id of this.store.ids(account.owner)) {
      const recording = this.localRecording(account.owner, scope, id);
      if (recording) rows.push(recording.row);
    }
    return rows.sort((a, b) => b.startedAt - a.startedAt);
  }
  private localRecording(owner: RewindOwner, scope: DesktopRewindScope, id: string) {
    if (scope?.account !== owner.account || this.session?.id === id || this.startingId === id) return;
    try {
      const session = this.store.read(owner, id);
      if (session.ownerId !== scope.ownerId) return;
      const parts = this.store.parts(session);
      if (!parts.length) return;
      const endedAt = session.ended?.at ?? Math.max(session.heardUntil ?? session.startedAt, ...parts.map(part => Date.parse(part.endedAt)));
      const row = { id, startedAt: session.startedAt, endedAt, blocked: !!session.blocked, syncing: this.recovering.has(id) };
      return { session, row };
    } catch { return; }
  }
  async retryLocal(scope: DesktopRewindScope & { id: string }) {
    const operation = this.operation();
    const item = this.localRecording(operation.context.owner, scope, scope?.id);
    if (!item) throw new Error(t("rewind.localMissing"));
    if (!await this.recoverRecording(operation, this.store.retry(item.session))) {
      this.retryEndsLater();
      throw new Error(t("rewind.localRetryFailed"));
    }
  }
  deleteLocal(scope: DesktopRewindScope & { id: string }) {
    const operation = this.operation();
    if (scope?.account !== operation.context.owner.account) throw new Error(t("rewind.localMissing"));
    const item = this.localRecording(operation.context.owner, scope, scope.id);
    if (!item) return;
    if (this.recovering.has(scope.id)) throw new Error(t("rewind.localSyncing"));
    this.store.remove(item.session.owner, item.session.id);
    this.clearRecoveryNotice(item.session.id);
  }
  private clearRecoveryNotice(id: string) {
    if (this.recoveryNoticeId !== id) return;
    this.recoveryNoticeId = undefined;
    this.error = undefined;
  }
  private now() { return this.options.now?.() ?? Date.now(); }
  private operation(): Operation {
    const context = this.options.account();
    if (!context) throw new Error(t("desktop.main.signFirst"));
    context.signal.throwIfAborted();
    if (new URL(context.api.origin).origin !== context.owner.origin) throw new Error('Rewind account origin does not match its API');
    return { context, epoch: this.epoch, signal: AbortSignal.any([context.signal, this.controller.signal]) };
  }
  private check(operation: Operation) {
    operation.signal.throwIfAborted();
    if (operation.epoch !== this.epoch || this.options.account() !== operation.context) throw new Error(t("desktop.rewind.rewindAccountChanged"));
  }
  /** Every request of a recording carries the owner pinned in its manifest. */
  private async request<T>(operation: Operation, session: RewindSession, path: string, body: unknown, signal = operation.signal, method?: string): Promise<T> {
    this.check(operation);
    let result: T;
    try { result = await operation.context.api.request<T>(path, body, signal, session.ownerId, method); }
    catch (failure) {
      this.check(operation);
      throw failure instanceof ApiError ? failure : new ApiError(503, t("desktop.rewind.impoCouldNotBeReached"), 'unreachable');
    }
    this.check(operation); return result;
  }
  private capture<T>(action: () => Promise<T>): Promise<T> {
    const next = this.captureWork.catch(() => undefined).then(action);
    this.captureWork = next; return next;
  }
  private recording(session: RewindSession) { return this.status === 'recording' && this.session?.id === session.id; }
  private captureProblem() {
    if (this.status !== 'recording' || !this.sources) return;
    if (this.sources.microphone === 'on') return this.macSoundHeard && this.sources.systemAudio !== 'on' ? rewindCopy.macSoundLost : undefined;
    if (!this.sources.microphone.startsWith('error')) return;
    return this.sources.systemAudio === 'on' ? rewindCopy.microphoneLost : rewindCopy.nothingRecorded;
  }
  private watchMicrophone() {
    if (this.sources?.microphone === 'on') { this.microphoneHeard = true; this.microphoneLostAt = undefined; return; }
    const problem = this.captureProblem();
    if (!problem || !this.microphoneHeard) return;
    this.microphoneLostAt ??= this.now();
    if (this.now() - this.microphoneLostAt < microphoneAlertMs) return;
    this.microphoneHeard = false;
    this.options.ended?.({ title: t("app.rewind"), body: problem });
  }
  state(): DesktopRewindState {
    const account = this.options.account(), session = this.session;
    const owns = account && session && sameOwner(account.owner, session.owner) && !account.signal.aborted;
    const problem = owns ? this.captureProblem() : undefined;
    const error = [problem, typeof this.error === "function" ? this.error() : this.error].filter(Boolean).join(" ");
    return {
      status: owns || this.status === 'starting' ? this.status : 'idle', available: !!this.options.helper,
      ...(owns && session.registrationPending ? { registrationPending: true } : {}),
      ...(owns ? { sessionId: session.id, startedAt: new Date(session.startedAt).toISOString(), plannedEndAt: new Date(session.plannedEndAt).toISOString() } : {}),
      ...(owns && this.sources ? { sources: this.sources } : {}), uploaded: owns ? this.uploaded : 0, pending: owns ? this.waiting : 0,
      level: owns ? this.level : 0, permissions: { ...this.permissions },
      activity: problem && this.sources?.systemAudio !== 'on' && this.sources?.microphone !== 'on' ? t("desktop.rewind.notRecording") : this.activity?.() ?? "",
      ...(error ? { error } : {}),
    };
  }
  async refresh(): Promise<DesktopRewindState> {
    const helper = this.options.helper;
    if (helper && this.status === 'idle') {
      try { if (await helper.ready()) { const status = await helper.status(); this.permissions = { screen: status.screen, microphone: status.microphone }; } } catch { /* Preserve the last permission observation. */ }
    }
    return this.state();
  }
  async start(hours: number, audioChoice?: 'keep' | 'delete'): Promise<DesktopRewindState> {
    const helper = this.options.helper;
    if (!helper) throw new Error(t("desktop.rewind.rewindThisComputerNeedsMacos"));
    if (![1, 2, 3, 8].includes(hours)) throw new Error(t("desktop.main.choose123Or"));
    if (this.status !== 'idle') throw new Error(t("desktop.rewind.rewindAlreadyRunningThisMac"));
    const operation = this.operation();
    this.status = 'starting'; this.error = undefined; this.recoveryNoticeId = undefined; this.activity = () => t("desktop.rewind.starting");
    let session: RewindSession | undefined;
    try {
      await this.captureWork.catch(() => undefined); this.check(operation);
      if (!await helper.ready()) throw new Error(helper.failure() || t("desktop.rewind.helperDidNotStart"));
      this.check(operation); let permissions = await helper.status(); this.check(operation);
      if (permissions.microphone === 'unknown') {
        this.activity = () => t("desktop.rewind.allowMicrophoneRecordYourOwn");
        await helper.request('microphone'); this.check(operation);
        const deadline = this.now() + (this.options.microphoneWaitMs ?? 120_000);
        while (permissions.microphone === 'unknown' && this.now() < deadline) {
          await (this.options.sleep ?? sleep)(500); this.check(operation);
          permissions = await helper.status(); this.check(operation);
        }
      }
      this.permissions = { screen: permissions.screen, microphone: permissions.microphone };
      if (permissions.screen !== 'granted' && permissions.microphone !== 'granted') throw new Error(t("desktop.rewind.screenRecordingOffImpoComputer"));
      const at = this.now();
      session = this.store.create(operation.context.owner, at, at + hours * 3_600_000, this.options.timeZone?.() ?? 'UTC', { audioChoice });
      this.startingId = session.id;
      const directory = this.store.path(session.owner, session.id);
      const audio = await this.capture(async () => {
        this.check(operation);
        const result = await helper.audioStart(directory, this.options.partSeconds ?? 30, permissions.microphone === 'granted');
        try { this.check(operation); } catch (error) { await helper.audioStop().catch(() => undefined); throw error; }
        return result;
      });
      this.check(operation);
      this.session = session; this.startingId = undefined; this.delivery = new AbortController();
      this.uploaded = 0; this.waiting = 0; this.droppedMs = 0; this.retryAt = 0;
      this.sources = { systemAudio: audio.system_audio, microphone: audio.microphone };
      this.microphoneHeard = audio.microphone === 'on'; this.microphoneLostAt = undefined;
      this.macSoundHeard = audio.system_audio === 'on';
      const plannedEndAt = session.plannedEndAt;
      this.status = 'recording'; this.activity = () => t("desktop.rewind.recordingEndsAtValue", { value: this.clock(plannedEndAt) });
      this.timer = setInterval(() => void this.tick(), 2000); this.timer.unref?.();
      void this.deliver();
      void this.resume(); return this.state();
    } catch (failure) {
      const message = this.describe(failure);
      if (session) {
        try { this.store.remove(session.owner, session.id); }
        catch { this.options.log?.('rewind: a start that failed left files behind'); }
      }
      this.startingId = undefined;
      if (operation.epoch === this.epoch && this.options.account() === operation.context) {
        this.status = 'idle'; this.activity = undefined; this.error = message; void this.resume();
      }
      throw new Error(message);
    }
  }
  async stop(reason: 'manual' | 'duration' = 'manual'): Promise<DesktopRewindState> {
    if (this.finishing) await this.finishing;
    else if (this.status === 'recording') await this.finish(this.operation(), reason);
    return this.state();
  }
  private finish(operation: Operation, reason: 'manual' | 'duration'): Promise<void> {
    if (this.finishing) return this.finishing;
    const session = this.session;
    if (!session) return Promise.resolve();
    const work = (async () => {
      const endedAt = reason === 'duration' ? session.plannedEndAt : Math.min(this.now(), session.plannedEndAt);
      this.status = 'ending'; this.activity = () => t("desktop.rewind.uploadingLastPart");
      if (this.timer) clearInterval(this.timer); this.timer = undefined;
      let lostMs: number | undefined, closed = false, deferred = !!session.registrationPending;
      try {
        await this.capture(() => this.options.helper!.audioStop()).catch(() => undefined);
        this.check(operation);
        const ended = this.store.end(session, endedAt, reason);
        if (deferred || ended.registrationPending) {
          deferred = true;
          this.store.defer(ended);
          return;
        }
        const delivery = this.delivery;
        const expired = new Promise<void>(resolve => delivery.signal.addEventListener('abort', () => resolve(), { once: true }));
        const limit = setTimeout(() => delivery.abort(), this.options.stopUploadMs ?? 20_000);
        const last = (async () => { await this.uploadWork; await this.sendParts(operation, ended); })().catch(() => undefined);
        await Promise.race([last, expired]);
        clearTimeout(limit); delivery.abort();
        this.check(operation);
        if (this.store.parts(ended).length) {
          deferred = true;
          this.store.defer(ended);
          return;
        }
        lostMs = this.droppedMs;
        closed = await this.sendEnd(operation, ended);
      } catch { this.options.log?.('rewind: the stop did not complete; the end is sent later'); }
      finally {
        if (operation.epoch === this.epoch && this.session?.id === session.id) {
          const pending = this.uploadWork;
          this.delivery.abort(); this.uploadWork = undefined;
          if (!deferred) {
            try {
              if (this.store.parts(session).length) { this.store.defer(session); deferred = true; }
              else { lostMs ??= this.droppedMs; this.store.dropAudio(session); }
            } catch { this.options.log?.('rewind: the files of an ended Rewind could not be settled'); }
          }
          this.session = undefined; this.sources = undefined; this.level = 0;
          this.uploaded = 0; this.waiting = 0; this.activity = undefined;
          this.error = deferred ? deferredRegistration : lostMs ? () => rewindCopy.dropped(lostMs!) : undefined; this.status = 'idle';
          this.recoveryNoticeId = deferred ? session.id : undefined;
          if (deferred) void (pending ?? Promise.resolve()).then(() => this.resume());
          else if (!closed) this.retryEndsLater();
        }
      }
    })().finally(() => { if (this.finishing === work) this.finishing = undefined; });
    this.finishing = work; return work;
  }
  /** Invalidate first: an old request completion can no longer delete files or send another part. */
  async abandon(): Promise<void> {
    this.controller.abort(); this.controller = new AbortController(); this.epoch++;
    this.delivery.abort(); this.uploadWork = undefined; this.finishing = undefined; this.endWork = undefined;
    const session = this.session; this.session = undefined; this.startingId = undefined;
    if (this.timer) clearInterval(this.timer); this.timer = undefined;
    if (this.endTimer) clearTimeout(this.endTimer); this.endTimer = undefined;
    this.uploaded = 0; this.waiting = 0; this.droppedMs = 0;
    this.sources = undefined; this.level = 0; this.status = 'idle'; this.activity = undefined; this.error = undefined;
    this.recoveryNoticeId = undefined;
    await this.capture(async () => { await this.options.helper?.audioStop(); }).catch(() => undefined);
    if (session) {
      try {
        const ended = this.store.end(session, Math.min(this.now(), session.plannedEndAt), 'manual');
        if (session.registrationPending) this.store.defer(ended);
        else this.store.dropAudio(session);
      }
      catch { this.options.log?.('rewind: an abandoned Rewind left files behind'); }
    }
  }
  async tick(): Promise<void> {
    // Health/deadline checks do not wait behind a slow network request.
    if (!this.healthWork) this.healthWork = this.health().catch(() => undefined).finally(() => { this.healthWork = undefined; });
    await this.healthWork; await this.deliver();
  }
  private async health() {
    if (this.status !== 'recording' || !this.session || !this.options.helper) return;
    const operation = this.operation(), session = this.session;
    if (this.now() >= session.plannedEndAt) {
      const hours = Math.round((session.plannedEndAt - session.startedAt) / 3_600_000);
      await this.finish(operation, 'duration');
      if (operation.epoch !== this.epoch) return;
      const { error } = this.state(), body = t("desktop.rewind.endedAfterDuration", { hours });
      this.options.ended?.(error ? { title: t("desktop.rewind.rewindStopped"), body: `${body} ${error}` } : { title: t("desktop.rewind.rewindSaved"), body });
      return;
    }
    let audio: HelperAudioStatus | undefined;
    try { audio = await this.options.helper.audioStatus(); } catch { this.check(operation); }
    this.check(operation);
    if (!this.recording(session)) return;
    if (audio?.recording) {
      this.level = audio.level;
      this.sources = { systemAudio: audio.system_audio, microphone: audio.microphone };
      this.watchMicrophone();
      return;
    }
    await this.finish(operation, 'manual');
    if (operation.epoch !== this.epoch || this.state().status !== 'idle') return;
    this.error ??= () => rewindCopy.stoppedAlone;
    this.options.ended?.({ title: t("desktop.rewind.rewindStopped"), body: this.state().error ?? rewindCopy.stoppedAlone });
  }
  private deliver(): Promise<void> {
    if (this.uploadWork) return this.uploadWork;
    const session = this.session;
    if (!session || this.status !== 'recording' || this.now() < this.retryAt) return Promise.resolve();
    let operation: Operation;
    try { operation = this.operation(); } catch { return Promise.resolve(); }
    const work = this.sendParts(operation, session).catch(async (failure) => {
      if (!this.recording(session) || operation.signal.aborted) return;
      if (!refused(failure)) {
        this.error = registrationInterrupted;
        this.retryAt = this.now() + partRetryMs;
        return;
      }
      this.status = 'ending';
      if (this.timer) clearInterval(this.timer);
      this.timer = undefined;
      await this.capture(() => this.options.helper!.audioStop()).catch(() => undefined);
      if (operation.signal.aborted || this.session?.id !== session.id) return;
      try {
        const ended = this.store.end(session, Math.min(this.now(), session.plannedEndAt), 'manual');
        this.store.block(ended, blockedReason(failure));
      } catch { this.options.log?.('rewind: refused recording status could not be saved'); }
      this.session = undefined;
      this.sources = undefined;
      this.level = this.waiting = 0;
      this.activity = undefined;
      this.error = () => `${this.describe(failure)} ${audioKept()}`;
      this.recoveryNoticeId = session.id;
      this.status = 'idle';
      this.options.ended?.({ title: t("desktop.rewind.rewindStopped"), body: this.error() });
    }).catch(() => undefined).finally(() => { if (this.uploadWork === work) this.uploadWork = undefined; });
    this.uploadWork = work; return work;
  }
  private register(operation: Operation, session: RewindSession, signal: AbortSignal) {
    const registration = this.registrationWork.catch(() => undefined).then(async () => {
      signal.throwIfAborted();
      const kept = this.store.read(session.owner, session.id);
      if (!kept.registrationPending) return kept;
      const requestSignal = () => AbortSignal.any([signal, AbortSignal.timeout(endRequestMs)]);

      signal.throwIfAborted();
      const result = await this.request<{ session: { status: string } }>(operation, session, '/listening/sessions', {
        sessionId: session.id,
        startedAt: new Date(session.startedAt).toISOString(),
        plannedEndAt: new Date(session.plannedEndAt).toISOString(),
        timeZone: session.timeZone,
        source: 'desktop',
      }, requestSignal());
      signal.throwIfAborted();
      if (result.session.status !== 'recording')
        throw new ApiError(410, t("desktop.rewind.rewindCouldNotStart"), 'session_closed');
      return this.store.markRegistered(session);
    });
    this.registrationWork = registration;
    return registration;
  }
  private async sendParts(operation: Operation, session: RewindSession, delivery = this.delivery.signal) {
    const signal = AbortSignal.any([operation.signal, delivery]);
    const current = () => this.session?.id === session.id;
    if (session.registrationPending) {
      if (current()) this.waiting = this.store.parts(session).length;
      session = await this.register(operation, session, signal);
      if (current()) {
        this.session = session;
        if (this.error === registrationInterrupted) this.error = undefined;
      }
    }
    const parts = this.store.parts(session);
    const heard = Math.max(0, ...parts.map(part => Date.parse(part.endedAt)));
    if (heard > (session.heardUntil ?? session.startedAt)) {
      try { session = this.store.heard(session, heard); if (this.session?.id === session.id) this.session = session; }
      catch { this.options.log?.('rewind: the recording progress could not be saved'); }
    }
    for (const [index, part] of parts.entries()) {
      this.check(operation);
      if (signal.aborted) return;
      if (current()) this.waiting = parts.length - index;
      const identity = {
        batchId: rewindPartId(session.id, part.sequence, 'batch'),
        segmentId: rewindPartId(session.id, part.sequence, 'segment'),
      };
      try {
        const audio = this.store.audio(session, part).toString('base64');
        await this.request(operation, session, '/listening/batches', { batchId: identity.batchId, streamId: session.streamId, sequence: part.sequence, sessionId: session.id,
          items: [{ segmentId: identity.segmentId, startedAt: part.startedAt, endedAt: part.endedAt, mimeType: 'audio/mp4', audio }] }, signal);
        if (current()) this.uploaded++;
        if (this.recording(session) && this.error === uploadInterrupted) this.error = undefined;
      } catch (failure) {
        this.check(operation);
        if (refused(failure) && (session.deferredStart || (session.ended && closedByServer(failure)))) throw failure;
        const retry = failure instanceof ApiError && !refused(failure);
        if (this.recording(session)) this.error = retry ? uploadInterrupted : partRefused;
        if (retry) { if (current()) this.retryAt = this.now() + partRetryMs; return; }
        if (!current()) throw failure;
        if (current()) this.droppedMs += duration([part]);
      }
      this.store.removePart(session, part);
    }
    if (current()) this.waiting = 0;
  }
  private async sendEnd(operation: Operation, session: RewindSession): Promise<boolean> {
    if (!session.ended) return false;
    try {
      await this.request(operation, session, `/listening/sessions/${session.id}/end`, { endedAt: new Date(session.ended.at).toISOString(), reason: session.ended.reason },
        AbortSignal.any([operation.signal, AbortSignal.timeout(endRequestMs)]));
    } catch (failure) {
      this.check(operation);
      if (!refused(failure)) return false;
    }
    this.store.remove(session.owner, session.id); return true;
  }
  private retryEndsLater() {
    if (this.endTimer) return;
    this.endTimer = setTimeout(() => { this.endTimer = undefined; void this.resume(); }, endRetryMs);
    this.endTimer.unref?.();
  }
  private recoverRecording(operation: Operation, session: RewindSession): Promise<boolean> {
    const existing = this.recovering.get(session.id);
    if (existing) return existing;
    const id = session.id;
    const work: Promise<boolean> = (async () => {
      this.check(operation);
      if (!session.ended) {
        const heard = Math.max(session.heardUntil ?? session.startedAt, ...this.store.parts(session).map(part => Date.parse(part.endedAt)));
        session = this.store.end(session, heard, 'manual');
      }
      if (!session.deferredStart) session = this.store.defer(session);
      try {
        await this.sendParts(operation, session, AbortSignal.timeout(20_000));
        if (this.store.parts(session).length || !await this.sendEnd(operation, session)) return false;
        this.clearRecoveryNotice(id);
        return true;
      } catch (failure) {
        this.check(operation);
        if (!refused(failure)) return false;
        if (closedByServer(failure)) {
          const rest = await this.splitUnsent(operation, session);
          if (!rest) return false;
          if (rest !== session) {
            this.clearRecoveryNotice(id);
            return await this.recoverRecording(operation, rest);
          }
        }
        this.store.block(session, blockedReason(failure));
        if (!this.session) {
          this.error = () => `${this.describe(failure)} ${audioKept()}`;
          this.recoveryNoticeId = id;
        }
        throw new Error(this.describe(failure));
      }
    })().finally(() => {
      if (this.recovering.get(id) === work) this.recovering.delete(id);
    });
    this.recovering.set(id, work);
    return work;
  }
  private async splitUnsent(operation: Operation, session: RewindSession): Promise<RewindSession | undefined> {
    let answer: { session: { endReason: string | null; audioRetention?: string | null } };
    try { answer = await this.request(operation, session, `/listening/sessions/${session.id}`, undefined, AbortSignal.any([operation.signal, AbortSignal.timeout(endRequestMs)])); }
    catch (failure) { this.check(operation); return refused(failure) ? session : undefined; }
    if (answer.session.endReason !== 'abandoned') return session;
    return this.store.splitUnsent(session, answer.session.audioRetention === 'delete' ? 'delete' : undefined, this.now()) ?? session;
  }
  resume(): Promise<void> {
    if (this.endWork) return this.endWork;
    let operation: Operation;
    try { operation = this.operation(); } catch { return Promise.resolve(); }
    const owner = operation.context.owner;
    const work = (async () => {
      let unsent = false;
      for (const id of this.store.ids(owner)) {
        this.check(operation);
        if (id === this.session?.id || id === this.startingId) continue;
        try {
          let session: RewindSession;
          try { session = this.store.read(owner, id); } catch { continue; }
          if (this.store.parts(session).length) continue;
          if (session.blocked) {
            if (!this.session && !this.error) {
              this.error = audioKept;
              this.recoveryNoticeId = id;
            }
            continue;
          }
          if (session.registrationPending) continue;
          if (session.recordFirst && (session.deferredStart || !session.ended)) {
            if (session.ownerId) continue;
            try {
              if (!await this.recoverRecording(operation, session)) unsent = true;
            } catch {
              this.check(operation);
              if (!this.store.read(owner, id).blocked) unsent = true;
            }
            continue;
          }
          this.store.dropAudio(session);
          if (!session.ended) session = this.store.end(session, session.heardUntil ?? session.startedAt, 'manual');
          if (session.endAccepted || this.now() > session.plannedEndAt + endForgetMs) this.store.remove(owner, id);
          else if (!await this.sendEnd(operation, session)) unsent = true;
        } catch { this.check(operation); unsent = true; }
      }
      if (unsent) this.retryEndsLater();
    })().catch(() => this.options.log?.('rewind: earlier Rewinds could not be closed now')).finally(() => { if (this.endWork === work) this.endWork = undefined; });
    this.endWork = work; return work;
  }
  private clock(at: number) { return new Date(at).toLocaleTimeString(desktopLanguage().language, { hour: '2-digit', minute: '2-digit' }); }
  private describe(error: unknown) {
    if (error instanceof ApiError) {
      if (error.status === 402) return rewindCopy.planLimit;
      if (error.status === 403) return rewindCopy.consent;
      if (error.code === 'unreachable' || error.status >= 500 || error.status === 408 || error.status === 429) return rewindCopy.offline;
    }
    return error instanceof Error ? error.message : t("desktop.rewind.rewindCouldNotStart");
  }
}
