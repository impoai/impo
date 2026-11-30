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

/** Process exits that are reported, as an event without a minidump. */
export const crashReasons = ['crashed', 'oom', 'abnormal-exit', 'launch-failed', 'integrity-failure'];
/** The one message text a report may carry: Electron's process type and exit reason, and the exit code. */
export const processGoneMessage = (process: string, reason: string, exitCode: number) => `${process} process ${reason} (exit code ${exitCode})`;
const processGone = /^[A-Za-z -]{1,40} process [a-z-]{1,30} \(exit code -?\d{1,10}\)$/;

/**
 * Error text can quote what a person typed, a transcript, a file path or Health data, so no
 * message leaves this computer. Keeps each exception's type, mechanism and stack frames, a
 * `processGoneMessage`, and only the account id. Filters run first, on the original error.
 */
export function redactEvent(event: ErrorEvent): ErrorEvent {
  for (const exception of event.exception?.values ?? []) if (exception.value !== undefined) exception.value = '[redacted]';
  if (typeof event.message !== 'string' || !processGone.test(event.message)) delete event.message;
  delete event.logentry;
  event.user = event.user?.id ? { id: event.user.id } : undefined;
  return event;
}
