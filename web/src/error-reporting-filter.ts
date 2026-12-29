import type { ErrorEvent } from "@sentry/react";
import { ApiError } from "./api/client";

/**
 * Errors that are not bugs in Impo, so they never become Sentry reports. Each match is narrow: an
 * unexpected error that happens to look similar must still be reported.
 *
 * `desktop` is true in the Electron renderer, which loads its assets from the app bundle; there a
 * failed chunk load is a packaging bug, not a stale page.
 */
export function expectedError(error: unknown, desktop: boolean) {
  if (!(error instanceof Error)) return false;
  // Sign-out, navigation and request deadlines abort fetches on purpose.
  if (error.name === "AbortError" || error.name === "TimeoutError") return true;
  if (error instanceof ApiError) {
    // An expired sign-in session: the app asks the person to sign in again.
    if (error.status === 401) return true;
    // The client's own label for a request that never reached the server (status 0).
    if (error.status === 0 && error.code === "network_error") return true;
    return false;
  }
  // fetch() rejects with exactly these TypeErrors when the network drops (Chromium, Firefox, Safari).
  if (
    error instanceof TypeError &&
    [
      "Failed to fetch",
      "NetworkError when attempting to fetch resource.",
      "Load failed",
    ].includes(error.message)
  )
    return true;
  // After a Web deployment, an open tab can ask for a chunk the new build no longer names.
  if (
    !desktop &&
    /^(?:Failed to fetch dynamically imported module|error loading dynamically imported module|Importing a module script failed|Unable to preload CSS)/.test(
      error.message,
    )
  )
    return true;
  return false;
}

/**
 * Error text can quote what a person typed, a transcript or Health data, so no message leaves the
 * client. Keeps each exception's type, mechanism and stack frames, and only the account id.
 * Filters run first, on the original error.
 */
export function redactEvent(event: ErrorEvent, error?: unknown): ErrorEvent {
  for (const exception of event.exception?.values ?? [])
    if (exception.value !== undefined) exception.value = "[redacted]";
  delete event.message;
  delete event.logentry;
  event.user = event.user?.id ? { id: event.user.id } : undefined;
  if (error instanceof ApiError && error.status >= 100 && error.status <= 599)
    event.tags = { ...event.tags, "http.status_code": error.status };
  return event;
}
