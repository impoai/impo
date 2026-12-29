import { t } from "./language";
import type { DesktopState } from '../../contracts/desktop';
import { HELPER_NAME, type MacHelper } from './native/mac-helper';

type Helper = Pick<MacHelper, 'ready' | 'restart' | 'status' | 'running' | 'busy' | 'failure' | 'failedToStart'>;

/** One explicit trip to System Settings, retained only for five minutes in memory. */
export class PermissionSettingsVisit {
  private visit: { expiresAt: number; left: boolean; returned: boolean; pending: number; restart: boolean } | undefined;

  constructor(private readonly check: (restart: boolean) => Promise<void>, private readonly now = Date.now) {}

  begin(kind: 'screen' | 'accessibility' | 'microphone'): () => Promise<void> {
    const visit = this.current() ?? { expiresAt: 0, left: false, returned: false, pending: 0, restart: false };
    visit.expiresAt = this.now() + 5 * 60_000;
    visit.left = false; visit.returned = false; visit.pending++;
    visit.restart ||= kind === 'screen';
    this.visit = visit;
    let finished = false;
    return async () => {
      if (finished) return;
      finished = true; visit.pending--;
      if (this.current() === visit) await this.checkReturned();
    };
  }

  blur() { const visit = this.current(); if (visit) { visit.left = true; visit.returned = false; } }
  focus(): Promise<void> {
    const visit = this.current();
    if (visit?.left) visit.returned = true;
    return this.checkReturned();
  }
  clear() { this.visit = undefined; }

  private current() {
    if (this.visit && this.now() >= this.visit.expiresAt) this.clear();
    return this.visit;
  }
  private async checkReturned() {
    const visit = this.current();
    if (!visit?.returned || visit.pending) return;
    this.clear();
    await this.check(visit.restart);
  }
}

/** Reads the helper's own grants without requesting permission or enabling device tools. */
export class ComputerUseLifecycle {
  private recovery: Promise<void> | undefined;
  private permissionRequest: Promise<void> | undefined;
  private session = 0;

  constructor(private readonly helper: Helper, private readonly recordingActive: () => boolean) {}

  recovering() { return this.recovery !== undefined; }
  cancelPending() { this.session++; }

  state(): DesktopState['helper'] {
    const helper = this.helper;
    if (this.recovering() || helper.busy()) return { name: HELPER_NAME, status: 'starting' };
    if (helper.running()) return { name: HELPER_NAME, status: 'ready' };
    if (helper.failedToStart()) return { name: HELPER_NAME, status: 'error', error: helper.failure() };
    return { name: HELPER_NAME, status: 'not-started' };
  }

  async ensure(): Promise<void> {
    if (this.recovery) return this.recovery;
    if (!await this.helper.ready()) throw new Error(t("desktop.computerUseLifecycle.helperNameCouldNotStart", { HELPER_NAME, otherValue: this.helper.failure() }));
    await this.helper.status();
  }

  /** A request may show macOS UI. Never kill its helper underneath that request. */
  requestPermission(request: () => Promise<void>): Promise<void> {
    const previous = this.permissionRequest, recovery = this.recovery, session = this.session;
    const operation = (async () => {
      await previous?.catch(() => undefined);
      await recovery;
      if (session !== this.session) throw new Error(t("desktop.computerUseLifecycle.computerSessionChanged"));
      await request();
    })();
    const pending = operation.finally(() => { if (this.permissionRequest === pending) this.permissionRequest = undefined; });
    this.permissionRequest = pending;
    return pending;
  }

  /** Reading the live helper is safe during Rewind; starting a new process is not. */
  async refreshStatus(): Promise<void> {
    if (this.recovery) return this.recovery;
    if (this.helper.running()) await this.helper.status();
  }

  /** A fresh process sees updated Screen Recording grants. Never interrupt a Rewind. */
  recover(): Promise<void> {
    if (this.recovery) return this.recovery;
    if (this.recordingActive()) return Promise.reject(new Error(t("desktop.computerUseLifecycle.finishCurrentRewindBeforeRestarting")));
    const request = this.permissionRequest, session = this.session;
    const recovery = (async () => {
      if (request) await request.catch(() => undefined);
      if (session !== this.session) throw new Error(t("desktop.computerUseLifecycle.computerSessionChanged"));
      if (this.recordingActive()) throw new Error(t("desktop.computerUseLifecycle.finishCurrentRewindBeforeRestarting"));
      if (!await this.helper.restart()) throw new Error(t("desktop.computerUseLifecycle.helperNameCouldNotRestart", { HELPER_NAME, otherValue: this.helper.failure() }));
      await this.helper.status();
    })();
    this.recovery = recovery.finally(() => { this.recovery = undefined; });
    return this.recovery;
  }
}
