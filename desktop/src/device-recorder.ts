import { setTimeout as wait } from 'node:timers/promises';
import { desktopRewindHours, type DesktopRewindScope, type DesktopRewindState, type DeviceAction, type DeviceKey } from '../../contracts/desktop';
import { t, desktopLanguage } from './language';
import { DeviceLibrary, ensure, snapshot, validLocale, type Recording } from './device-library';
import { DeviceSync } from './device-sync';
import { NoteSync } from './note-sync';
import type { NoteAction } from '../../web/src/device-notes';
import { MacHelperError, type HelperAudioStatus, type MacHelper } from './native/mac-helper';
import { DesktopRewind, rewindCopy, type RewindContext, type RewindOptions } from './rewind';

interface Login { context: RewindContext; library: DeviceLibrary; sync: DeviceSync; notes: NoteSync }
type Options = Omit<RewindOptions, 'helper'> & { helper?: MacHelper };
const idle = (): DesktopRewindState => ({ device: true, status: 'idle', available: false, uploaded: 0, pending: 0, level: 0,
  activity: '', permissions: { microphone: 'unknown', screen: 'unknown' } });

export class DeviceRecorder {
  readonly legacy: DesktopRewind;
  private login?: Login;
  private active?: Recording;
  private timer?: NodeJS.Timeout;
  private pending?: Promise<void>;
  private until?: number;
  private closing = false;
  private ui = idle();
  private transcribing?: Login;
  private lostAt?: number;
  private heard = { microphone: false, system: false };

  constructor(private readonly options: Options) {
    this.legacy = new DesktopRewind({ ...options, helper: undefined });
  }

  resume() {
    const context = this.options.account();
    if (!context?.offline) void this.legacy.resume();
    if (!context || !this.options.helper) return;
    try {
      const library = new DeviceLibrary(this.options.directory, context.owner);
      const login = { context, library, sync: new DeviceSync(library, context), notes: new NoteSync(library, context) };
      this.login = login;
      if (library.damaged) this.ui.error = t('desktop.rewindStore.rewindFilesThisMacAre');
      login.sync.wake();
      login.notes.wake();
      void this.recover(login);
    } catch { this.ui.error = t('desktop.rewindStore.rewindFilesThisMacAre'); }
  }

  online() {
    void this.legacy.resume();
    this.login?.sync.wake();
    this.login?.notes.wake();
  }

  private async recover(login: Login) {
    for (const r of login.library.items.values()) {
      if (!this.current(login)) return;
      if (r.deleting || r === this.active || r.endedAt) continue;
      try { await this.seal(login, r, 'interrupted'); }
      catch { if (this.current(login)) this.ui.error = t('localRewind.recovery'); }
    }
    this.process(login);
  }

  private current(login: Login) {
    return this.login === login && this.options.account() === login.context && !login.context.signal.aborted;
  }

  private check(login: Login) {
    if (!this.current(login)) throw new Error(t('desktop.rewind.rewindAccountChanged'));
  }

  private scope(scope: DesktopRewindScope) {
    const login = this.login;
    if (!login) throw new Error(t('desktop.rewindStore.rewindFilesThisMacAre'));
    if (scope?.ownerId !== undefined || scope?.account !== login.context.owner.account)
      throw new Error(t('desktop.main.rewindRecordsOnlyYourOwn'));
    this.check(login);
    return login;
  }

  async localBytes() {
    const login = this.login;
    const legacy = await this.legacy.localBytes();
    return legacy + (login && this.current(login) ? login.library.bytesUsed() : 0);
  }

  history(input: DesktopRewindScope) {
    const login = this.scope(input);
    return Array.from(login.library.items.values()).filter(r => r === this.active || r.endedAt || r.issue)
      .sort((a, b) => b.startedAt - a.startedAt).map(snapshot);
  }

  read(input: DeviceKey & { offset: number }) {
    const { library, notes } = this.scope(input);
    const r = library.get(input.id);
    ensure(r === this.active || !!r.endedAt);
    notes.view(r);
    return library.page(r, input.offset);
  }

  notes(input: NoteAction) { return this.scope(input).notes.action(input); }

  removed(input: DeviceKey) {
    const { sync } = this.scope(input);
    sync.audioRemoved(input.id);
  }

  timeline(input: DeviceKey) {
    const { library } = this.scope(input);
    const r = library.get(input.id);
    ensure(!r.deleting && r !== this.active && !!r.endedAt);
    return library.parts(r).map(({ startedAt, endedAt }) => ({ startedAt, endedAt }));
  }

  play(input: DeviceKey & { index: number }) {
    const { library } = this.scope(input);
    const r = library.get(input.id);
    ensure(r !== this.active && !!r.endedAt);
    return new Uint8Array(library.bytes(r, input.index));
  }

  async languages(input: DesktopRewindScope & { install?: string }) {
    const login = this.scope(input);
    const helper = this.options.helper!;
    if (!await helper.ready()) throw new Error(t('desktop.rewind.helperDidNotStart'));
    this.check(login);
    if (input.install !== undefined) {
      ensure(validLocale(input.install));
      const result = await helper.speech('install', input.install);
      this.check(login);
      if (result.state !== 'ready') throw new Error(t('localRewind.installFailed'));
    }
    const { state, languages } = await helper.speech('languages');
    this.check(login);
    return { state, languages };
  }

  async change(input: DeviceKey & { action: DeviceAction; locale?: string }) {
    const login = this.scope(input);
    const { sync, library } = login;
    const r = library.get(input.id);
    ensure(r !== this.active && (!r.deleting || input.action === 'resume'));
    switch (input.action) {
      case 'retry': {
        ensure(r.speech !== 'working' && !r.summary && validLocale(input.locale));
        if (r.issue === 'recovery') {
          await this.seal(login, r, 'interrupted');
          if (r.issue === 'recovery') throw new Error(t('localRewind.recovery'));
        }
        this.check(login);
        ensure(r.count > 0 && library.items.get(r.id) === r && !r.deleting);
        if (r.completed === r.count && !r.failed?.length) { login.notes.wake(); return; }
        library.restart(r, input.locale);
        this.process(login);
        return;
      }
      case 'resume':
        for (const job of [r.audio, r.summary]) if (job) job.next = undefined;
        sync.wake();
        return;
      case 'audio': return sync.authorize(r, input.action);
      case 'cancelSummary': return sync.remove(r, 'summary');
      case 'cancelAudio': return sync.remove(r, 'audio');
      case 'delete':
        if (r.note && r.note.status !== 'deleted') login.notes.action({ ...input, action: 'delete' });
        return sync.remove(r, 'delete');
      default: throw new Error(t('rewind.localMissing'));
    }
  }

  private process(login: Login) {
    if (this.transcribing === login || !this.current(login)) return;
    this.transcribing = login;
    const run = async () => {
      while (this.current(login)) {
        const ready = (item: Recording) => (item === this.active || item.endedAt) && !item.deleting &&
          item.speech === 'working' && (item.completed < item.count || !!item.repairing?.length) && item.issue !== 'recovery';
        const r = this.active && ready(this.active) ? this.active : Array.from(login.library.items.values()).find(ready);
        if (!r) return;
        const valid = () => this.current(login) && !r.deleting && login.library.items.get(r.id) === r;
        try {
          const helper = this.options.helper!;
          if (login.library.recoverLines(r)) { login.notes.wake(); continue; }
          if (!await helper.ready()) throw new Error();
          if (!valid()) continue;
          const index = r.repairing?.[0] ?? r.completed;
          const transcribe = () => helper.speech('transcribe', r.locale, login.library.file(r, index));
          let result = await transcribe();
          if (!valid()) continue;
          if (r.incremental && result.state === 'failed' && !r.repairing?.length) result = await transcribe();
          if (!valid()) continue;
          if (result.state === 'ready' && result.lines) login.library.storeLines(r, result.lines);
          else if (r.incremental && result.state === 'failed' && !r.repairing?.length) login.library.skipFailedPart(r);
          else login.library.speechFailure(r, result.state === 'ready' ? 'failed' : result.state);
          login.notes.wake();
        } catch {
          if (!valid()) continue;
          try { login.library.speechFailure(r, 'failed'); } catch { this.ui.error = t('localRewind.storage'); }
        }
      }
    };
    void run().finally(() => { if (this.transcribing === login) this.transcribing = undefined; });
  }

  state() { return { ...this.ui, available: !!this.options.helper, noteAccess: this.login?.notes.state() }; }

  async refresh() {
    const helper = this.options.helper;
    if (helper && this.ui.status === 'idle') {
      try {
        if (await helper.ready()) {
          const { microphone, screen } = await helper.status();
          this.ui.permissions = { microphone, screen };
        }
      } catch { this.ui.error = t('desktop.rewind.helperDidNotStart'); }
    }
    return this.state();
  }

  async start(input: DesktopRewindScope & { hours: number; locale: string }) {
    const login = this.scope(input);
    const helper = this.options.helper!;
    const { hours, locale } = input;
    const grant = login.notes.grant;
    ensure(validLocale(locale) && desktopRewindHours.some(value => value === hours));
    if (this.ui.status !== 'idle' || this.closing) throw new Error(t('desktop.rewind.rewindAlreadyRunningThisMac'));
    if (!login.library.space()) throw new Error(t('localRewind.storage'));
    this.ui = { ...idle(), status: 'starting', activity: t('desktop.rewind.starting') };
    const check = () => { this.check(login); ensure(!this.closing); };
    const begin = async () => {
      try {
        if (!await helper.ready()) throw new Error(t('desktop.rewind.helperDidNotStart'));
        check();
        let permissions = await helper.status();
        check();
        if (permissions.microphone === 'unknown') {
          this.ui.activity = t('desktop.rewind.allowMicrophoneRecordYourOwn');
          permissions = await helper.request('microphone');
          const deadline = Date.now() + 120_000;
          while (permissions.microphone === 'unknown' && Date.now() < deadline) {
            check();
            await wait(500);
            check();
            permissions = await helper.status();
          }
        }
        check();
        this.ui.permissions = { screen: permissions.screen, microphone: permissions.microphone };
        if (permissions.screen !== 'granted' && permissions.microphone !== 'granted')
          throw new Error(t('desktop.rewind.screenRecordingOffImpoComputer'));
        const r = login.library.create(locale, grant === login.notes.grant ? grant : undefined);
        this.active = r;
        const started = await helper.audioStart(login.library.path(r.id), 30, permissions.microphone === 'granted');
        check();
        ensure(started.recording);
        this.until = hours ? r.startedAt + hours * 3_600_000 : undefined;
        this.heard = { microphone: false, system: false };
        this.lostAt = undefined;
        this.ui = { ...this.ui, status: 'recording', sessionId: r.id, startedAt: new Date(r.startedAt).toISOString(),
          plannedEndAt: this.until ? new Date(this.until).toISOString() : undefined,
          activity: this.until ? t('desktop.rewind.recordingEndsAtValue', {
            value: new Date(this.until).toLocaleTimeString(desktopLanguage().language, { hour: '2-digit', minute: '2-digit' }),
          }) : t('localRewind.recording') };
        this.observe(started);
        this.tick(login, r);
      } catch (failure) {
        if (this.active) {
          await helper.audioStop().catch(() => undefined);
          await this.seal(login, this.active, 'interrupted').catch(() => undefined);
          this.process(login);
          this.active = undefined;
        }
        this.ui = idle();
        if (failure instanceof MacHelperError) throw new Error(t('desktop.rewind.rewindCouldNotStart'));
        throw failure;
      }
    };
    const work = begin();
    this.pending = work;
    try { await work; return this.state(); }
    finally { if (this.pending === work) this.pending = undefined; }
  }

  private observe(status: HelperAudioStatus) {
    const source = (s: string) => s === 'on' || s === 'off' ? s : 'error';
    this.ui.sources = { microphone: source(status.microphone), systemAudio: source(status.system_audio) };
    this.ui.level = status.level;
    const mic = status.microphone === 'on', system = status.system_audio === 'on';
    this.ui.error = !mic && !system ? rewindCopy.nothingRecorded :
      !mic && status.microphone !== 'off' ? rewindCopy.microphoneLost : !system && this.heard.system ? rewindCopy.macSoundLost : undefined;
    if (mic) this.heard.microphone = true;
    if (!this.ui.error) this.lostAt = undefined;
    if (system) this.heard.system = true;
    if ((!mic && this.heard.microphone) || (!system && this.heard.system)) {
      this.lostAt ??= Date.now();
      if (Date.now() - this.lostAt > 5000 && this.ui.error) {
        this.options.ended?.({ title: t('app.rewind'), body: this.ui.error });
        this.lostAt = Infinity;
      }
    }
  }

  private tick(login: Login, r: Recording) {
    const live = () => this.current(login) && this.active === r && this.ui.status === 'recording';
    this.timer = setTimeout(async () => {
      if (!live()) return;
      try {
        if (this.until && Date.now() >= this.until) return void await this.stop('duration');
        if (!login.library.space()) return void await this.stop('manual', 'storage');
        const audio = await this.options.helper!.audioStatus();
        if (!live()) return;
        if (!audio.recording) return void await this.stop('manual', audio.error === 'low_space' ? 'storage' : 'interrupted');
        this.observe(audio);
        if ((audio.sealed_count ?? audio.sequence - 1) > r.count) {
          login.library.publish(r);
          this.process(login);
        }
        this.tick(login, r);
      } catch { if (live()) await this.stop('manual', 'interrupted'); }
    }, 1500);
    this.timer.unref();
  }

  private async seal(login: Login, r: Recording, issue?: Recording['issue']) {
    const { library } = login;
    try {
      const helper = this.options.helper!;
      if (!await helper.ready()) throw new Error();
      await helper.audioRecover(library.path(r.id));
      this.check(login);
      library.seal(r, issue);
    } catch {
      this.check(login);
      r.issue = 'recovery';
      r.speech = 'failed';
      library.seal(r, 'recovery');
    }
    login.notes.wake();
  }

  async stop(reason: 'manual' | 'duration' = 'manual', issue?: Recording['issue']) {
    if (this.pending) {
      if (this.ui.status === 'starting') this.closing = true;
      await this.pending.catch(() => undefined);
      this.closing = false;
    }
    const r = this.active, login = this.login;
    if (!login || !r || this.ui.status !== 'recording') return this.state();
    clearTimeout(this.timer);
    this.ui.status = 'ending';
    this.ui.activity = t('localRewind.saving');
    const finish = async () => {
      const status = await this.options.helper!.audioStop().catch(() => undefined);
      r.reason = reason;
      try {
        await this.seal(login, r, issue ?? (status && !status.error ? undefined : 'interrupted'));
        this.process(login);
      } catch { r.issue = 'recovery'; }
      this.active = undefined;
      this.ui = idle();
      this.ui.error = r.issue === 'storage' ? t('localRewind.storage') : r.issue === 'recovery' ? t('localRewind.recovery') :
        !r.count ? t('localRewind.empty') : r.issue ? t('localRewind.interrupted') : undefined;
      if ((reason === 'duration' || this.ui.error) && this.current(login)) {
        this.options.ended?.({ title: t('desktop.rewind.rewindStopped'), body: this.ui.error ?? t('localRewind.saved') });
      }
    };
    const work = finish();
    this.pending = work;
    try { await work; return this.state(); }
    finally { if (this.pending === work) this.pending = undefined; }
  }

  async erase(context: RewindContext) {
    await this.stop('manual');
    ensure(this.options.account() === context);
    await this.abandon();
    ensure(this.options.account() === context);
    DeviceLibrary.erase(this.options.directory, context.owner);
  }

  suspendDelivery() {
    this.login?.sync.stop();
    this.login?.notes.stop();
  }

  async abandon() {
    this.suspendDelivery();
    clearTimeout(this.timer);
    this.login = undefined;
    this.ui = idle();
    this.active = undefined;
    await this.legacy.abandon();
  }
}
