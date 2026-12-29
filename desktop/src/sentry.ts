// Errors and crashes from the main process, and from the renderer through the SDK's injected preload.
import { app, type BrowserWindow } from 'electron';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import * as Sentry from '@sentry/electron/main';
import { crashReasons, errorReportingConfig, expectedMainError, processGoneMessage, redactEvent, windowHangTracker, type HangReport, type WindowKind } from './error-reporting';

let enabled = false;

export function startErrorReporting() {
  let metadata: unknown;
  try { metadata = JSON.parse(readFileSync(join(app.getAppPath(), 'package.json'), 'utf8')); } catch { /* No metadata means no reporting. */ }
  const config = errorReportingConfig(app.isPackaged, metadata, app.getVersion());
  if (!config) return;
  Sentry.init({
    ...config,
    dataCollection: {
      userInfo: false, cookies: false, httpHeaders: false, httpBodies: [], urlQueryParams: false, graphQL: { document: false, variables: false },
      genAI: { inputs: false, outputs: false }, databaseQueryData: false, queues: false, stackFrameVariables: false,
    },
    attachScreenshot: false,
    // IPC through the injected preload only, which Electron runs in top-level frames, not iframes.
    // The default also registers a privileged sentry-ipc:// scheme that any page could reach.
    ipcMode: Sentry.IPCMode.Classic,
    integrations: defaults => [
      // Console lines and request breadcrumbs can carry account content, file paths or signed upload URLs.
      ...defaults.filter(integration => !['MainProcessSession', 'Console', 'ElectronNet', 'NodeFetch', 'LocalVariablesAsync', 'ChildProcess'].includes(integration.name)),
      // Process exits stay breadcrumbs; the crash events below carry the exit code too.
      Sentry.childProcessIntegration({ events: [] }),
    ],
    beforeSend(event, hint) {
      if (expectedMainError(hint.originalException)) return null;
      return redactEvent(event, hint.originalException);
    },
  });
  enabled = true;
  // A renderer or helper process that crashes becomes an event with its type, reason and exit code.
  const gone = (process: string, reason: string, exitCode: number) => {
    if (!crashReasons.includes(reason)) return;
    Sentry.captureMessage(processGoneMessage(process, reason, exitCode), {
      level: reason === 'abnormal-exit' ? 'warning' : 'fatal',
      tags: { 'event.process': process, 'process.exit_reason': reason },
      fingerprint: ['process-gone', process, reason],
    });
  };
  app.on('render-process-gone', (_event, _contents, details) => gone('renderer', details.reason, details.exitCode));
  app.on('child-process-gone', (_event, details) => gone(details.type, details.reason, details.exitCode));
}

export function reportWindowHangs(window: BrowserWindow, kind: WindowKind) {
  if (!enabled) return;
  const hangs = windowHangTracker(kind);
  const send = (report: HangReport | undefined) => {
    if (report) Sentry.captureMessage(report.message, { level: report.level, tags: report.tags, contexts: report.contexts, fingerprint: report.fingerprint });
  };
  window.on('unresponsive', () => send(hangs.unresponsive()));
  window.on('responsive', () => send(hangs.responsive()));
}

/** The connected account's internal Impo id (`accountId` from `/profile`); undefined after sign-out. */
export function setErrorReportingAccount(accountId: string | undefined) {
  if (enabled) Sentry.setUser(accountId ? { id: accountId } : null);
}
