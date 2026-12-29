import * as Sentry from "@sentry/react";
import { init as initDesktopRenderer } from "@sentry/electron/renderer";
import { useEffect } from "react";
import type { RootOptions } from "react-dom/client";
import { expectedError, redactEvent } from "./error-reporting-filter";

declare const __IMPO_WEB_BUILD__: string;
declare global {
  interface Window {
    /** Set by the Sentry preload that the Desktop main process injects only when it reports errors. */
    __SENTRY_IPC__?: unknown;
  }
}

/**
 * Errors only: no tracing, replay, profiling or usage sessions, no error message text
 * (`redactEvent`) and no personal data beyond the account id set after sign-in. Sentry 11's
 * `dataCollection` replaces `sendDefaultPii` and collects everything by default, so every category
 * is off except the User-Agent, which names the browser and operating system.
 */
function options(desktop: boolean): Sentry.BrowserOptions {
  return {
    dataCollection: {
      userInfo: false,
      cookies: false,
      httpHeaders: { request: { allow: ["User-Agent"] }, response: false },
      httpBodies: [],
      urlQueryParams: false,
      graphQL: { document: false, variables: false },
      genAI: { inputs: false, outputs: false },
      databaseQueryData: false,
      queues: false,
      stackFrameVariables: false,
    },
    // The SDK would otherwise rewrite "Failed to fetch" in the app's own errors.
    enhanceFetchErrorMessages: false,
    integrations: (defaults) => [
      ...defaults.filter(
        (integration) =>
          !["BrowserSession", "Breadcrumbs", "Console"].includes(
            integration.name,
          ),
      ),
      // Navigation and request breadcrumbs, with query strings removed (`urlQueryParams`). No
      // console lines, clicked elements' text, or earlier events' messages.
      Sentry.breadcrumbsIntegration({
        dom: false,
        fetch: true,
        xhr: true,
        history: true,
        sentry: false,
      }),
    ],
    beforeSend(event, hint) {
      if (expectedError(hint.originalException, desktop)) return null;
      return redactEvent(event, hint.originalException);
    },
  };
}

let enabled = false;

/**
 * Starts Sentry before the first render and returns the root's React error handlers. The browser
 * reports to impo-web only from a production build that carries a DSN (`scripts/build-web.mjs`)
 * on impo.ai. Inside Desktop the same bundle reports through the main process to impo-desktop,
 * and only when that process started Sentry (`desktop/src/sentry.ts`), so dev servers, tests,
 * fixtures and unpackaged apps never report.
 */
export function startErrorReporting(): RootOptions {
  if (window.impoDesktop) {
    if (!window.__SENTRY_IPC__) return {};
    // The main process owns the DSN, release and environment.
    initDesktopRenderer(options(true), Sentry.init);
  } else {
    const dsn = import.meta.env.VITE_SENTRY_DSN;
    if (!import.meta.env.PROD || !dsn || location.hostname !== "impo.ai")
      return {};
    Sentry.init({
      ...options(false),
      dsn,
      release: `impo-web@${__IMPO_WEB_BUILD__}`,
      environment: "production",
    });
  }
  enabled = true;
  // These replace React's own console reporting, so each also logs the error.
  const log = (error: unknown) => console.error(error);
  const uncaught = Sentry.reactErrorHandler();
  return {
    onUncaughtError: (error, info) => {
      uncaught(error, info);
      log(error);
    },
    onCaughtError: Sentry.reactErrorHandler(log),
    onRecoverableError: Sentry.reactErrorHandler(log),
  };
}

/**
 * Names the signed-in account in reports by its internal Impo id (`Profile.accountId`) only, and
 * clears it when the account's screens unmount at sign-out.
 */
export function useErrorReportingAccount(accountId: string | undefined) {
  useEffect(() => {
    if (!enabled || !accountId) return;
    Sentry.setUser({ id: accountId });
    return () => Sentry.setUser(null);
  }, [accountId]);
}
