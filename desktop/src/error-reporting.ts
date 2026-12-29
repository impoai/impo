// Pure Sentry decisions for the main process, kept apart from the SDK so unit tests can load them.
import type { ErrorEvent } from '@sentry/electron/main';
import { ApiError } from './api';

/**
 * Only a packaged app whose release build wrote a DSN into its package.json reports errors
 * (`scripts/release-mac.mjs` sets `impoSentryDsn` through electron-builder's extraMetadata).
 * Development runs, tests and local packages have none.
 */
export function errorReportingConfig(packaged: boolean, metadata: unknown, version: string) {
  const dsn = metadata && typeof metadata === 'object' ? (metadata as { impoSentryDsn?: unknown }).impoSentryDsn : undefined;
  if (!packaged || typeof dsn !== 'string' || !/^https:\/\/[0-9a-f]+@[^/]+\/\d+$/.test(dsn)) return undefined;
  return { dsn, release: `impo-desktop@${version}`, environment: 'production' };
}

/** Errors that are not bugs in Impo. Each match is narrow so a similar-looking bug is still reported. */
export function expectedMainError(error: unknown) {
  if (!(error instanceof Error)) return false;
  // Sign-out, pausing and the API client's 20-second deadline abort requests on purpose.
  if (error.name === 'AbortError' || error.name === 'TimeoutError') return true;
  // An expired sign-in; the page signs in again and reconnects this computer.
  if (error instanceof ApiError) return error.status === 401;
  // Node's fetch rejects with exactly this TypeError when the network drops.
  return error instanceof TypeError && error.message === 'fetch failed';
}

export const crashReasons = ['crashed', 'oom', 'abnormal-exit', 'launch-failed', 'integrity-failure'];
/** The one message text a report may carry: Electron's process type and exit reason, and the exit code. */
export const processGoneMessage = (process: string, reason: string, exitCode: number) => `${process} process ${reason} (exit code ${exitCode})`;
const processGone = /^[A-Za-z -]{1,40} process [a-z-]{1,30} \(exit code -?\d{1,10}\)$/;

export type WindowKind = 'main' | 'file-viewer';
export const windowHangMessage = (kind: WindowKind, state: 'unresponsive' | 'responsive') => `${kind} window ${state}`;
const windowHang = /^(?:main|file-viewer) window (?:unresponsive|responsive)$/;

export type HangReport = {
  message: string;
  level: 'warning' | 'info';
  tags: Record<string, string>;
  contexts?: Record<string, Record<string, unknown>>;
  fingerprint: string[];
};

export const hangBucket = (seconds: number) => seconds < 5 ? '0-5' : seconds < 30 ? '5-30' : seconds < 120 ? '30-120' : '120+';

export function windowHangTracker(kind: WindowKind, now: () => number = Date.now) {
  let since: number | undefined;
  return {
    unresponsive(): HangReport | undefined {
      if (since !== undefined) return undefined;
      since = now();
      return { message: windowHangMessage(kind, 'unresponsive'), level: 'warning', tags: { 'window.kind': kind }, fingerprint: ['window-unresponsive', kind] };
    },
    responsive(): HangReport | undefined {
      if (since === undefined) return undefined;
      const seconds = Math.max(0, Math.round((now() - since) / 1000));
      since = undefined;
      return {
        message: windowHangMessage(kind, 'responsive'), level: 'info',
        tags: { 'window.kind': kind, 'hang.seconds': hangBucket(seconds) }, contexts: { hang: { seconds } },
        fingerprint: ['window-responsive', kind],
      };
    },
  };
}

const crashpadKept = new Set(['process_type', 'ptype', 'prod', 'ver', 'plat', 'osarch', 'electron.v8-oom.is_heap_oom', 'electron.v8-fatal.location']
  .map(key => `crashpad.${key}`));

function origin(value: string) {
  try {
    const url = new URL(value);
    return url.origin === 'null' ? url.protocol : url.origin;
  } catch { return 'unknown'; }
}

/**
 * Error text can quote what a person typed, a transcript, a file path or Health data, so no
 * message leaves this computer. Keeps each exception's type, mechanism and stack frames, a
 * `processGoneMessage`, and only the account id. Filters run first, on the original error.
 */
export function redactEvent(event: ErrorEvent, error?: unknown): ErrorEvent {
  for (const exception of event.exception?.values ?? []) if (exception.value !== undefined) exception.value = '[redacted]';
  if (typeof event.message !== 'string' || !(processGone.test(event.message) || windowHang.test(event.message))) delete event.message;
  delete event.logentry;
  const electron = event.contexts?.electron;
  if (electron) {
    for (const key of Object.keys(electron)) if (key.startsWith('crashpad.') && !crashpadKept.has(key)) delete electron[key];
    if (typeof electron.crashed_url === 'string') electron.crashed_url = origin(electron.crashed_url);
  }
  event.user = event.user?.id ? { id: event.user.id } : undefined;
  if (error instanceof ApiError && error.status >= 100 && error.status <= 599)
    event.tags = { ...event.tags, 'http.status_code': error.status };
  return event;
}
