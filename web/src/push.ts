import { t } from "./i18n/runtime";
import { interfaceLanguage } from "./i18n/runtime";
import { ApiError, personalClient, type ImpoClient } from "./api/client";
import type { PushRevocation } from "./clerk-session";
import {
  PUSH_SCOPE,
  PUSH_WORKER_URL,
  closePushNotifications,
} from "./push-notifications";
import {
  firebaseWebConfig,
  nextRevision,
  pushSwitch,
  pushSyncStep,
  readInstallation,
  readRegistration,
  workerState,
  writeRegistration,
  type PushRegistration,
  type PushSwitch,
  type WorkerState,
} from "./push-logic";

export const PUSH_STATE_STORE = "impo-push";
export const PUSH_STATE_URL = "/app/push-state.json";

let pending: Promise<unknown> = Promise.resolve();
function serialize<T>(work: () => Promise<T>): Promise<T> {
  const result = pending.then(work);
  pending = result.catch(() => undefined);
  return result;
}

const config = () => firebaseWebConfig(import.meta.env ?? {});

function storage(): Storage | undefined {
  try {
    return window.localStorage;
  } catch {
    return undefined;
  }
}

const permission = () =>
  typeof Notification === "undefined" ? undefined : Notification.permission;

export function pushSupported(): boolean {
  return (
    typeof window !== "undefined" &&
    !window.impoDesktop &&
    "serviceWorker" in navigator &&
    "PushManager" in window &&
    "Notification" in window &&
    "caches" in window &&
    !!config()
  );
}

export function pushState(account: string): PushSwitch {
  return pushSwitch({
    supported: pushSupported(),
    permission: permission(),
    enabled: readRegistration(storage(), account)?.enabled === true,
  });
}

export function currentRegistrationId(account: string): string | undefined {
  const kept = readRegistration(storage(), account);
  return kept?.enabled ? kept.registrationId : undefined;
}

async function digest(token: string): Promise<string> {
  const bytes = await crypto.subtle.digest(
    "SHA-256",
    new TextEncoder().encode(token),
  );
  return [...new Uint8Array(bytes)]
    .map((byte) => byte.toString(16).padStart(2, "0"))
    .join("");
}

async function writeWorkerState(state: WorkerState | null) {
  try {
    const cache = await caches.open(PUSH_STATE_STORE);
    if (!state) await cache.delete(PUSH_STATE_URL);
    else
      await cache.put(
        PUSH_STATE_URL,
        new Response(JSON.stringify(state), {
          headers: { "content-type": "application/json" },
        }),
      );
  } catch {
    return;
  }
}

async function worker(): Promise<ServiceWorkerRegistration> {
  await navigator.serviceWorker.register(PUSH_WORKER_URL, { scope: PUSH_SCOPE });
  return navigator.serviceWorker.ready;
}

async function token(): Promise<string | undefined> {
  const firebase = config();
  if (!firebase) return undefined;
  const { messagingToken } = await import("./firebase-messaging");
  return messagingToken(firebase, await worker());
}

async function forgetToken() {
  const firebase = config();
  if (!firebase) return;
  try {
    const { deleteMessagingToken } = await import("./firebase-messaging");
    await deleteMessagingToken(firebase);
  } catch {
    return;
  }
}

async function put(
  api: ImpoClient,
  registrationId: string,
  body: { token: string | null; enabled: boolean },
) {
  const store = storage();
  const installation = readInstallation(store);
  const next = installation && nextRevision(store, installation);
  if (!next)
    throw new Error(t("push.thisBrowserCannotKeepIts"));
  const language = interfaceLanguage();
  const answer = await personalClient(api).mutate<{ registrationId?: string }>(
    `/notifications/installations/${next.id}`,
    {
      installationSecret: next.secret,
      revision: next.revision,
      registrationId,
      platform: "web",
      language,
      token: body.token,
      enabled: body.enabled,
    },
    "PUT",
  );
  return {
    registrationId: typeof answer.registrationId === "string" ? answer.registrationId : registrationId,
    language,
    registeredAt: Date.now(),
  };
}

export function enablePush(api: ImpoClient): Promise<PushSwitch> {
  return serialize(() => turnOn(api));
}

async function turnOn(api: ImpoClient): Promise<PushSwitch> {
  if (!pushSupported()) return "unsupported";
  const granted = await Notification.requestPermission();
  if (granted !== "granted") return pushState(api.account);
  const value = await token();
  if (!value)
    throw new Error(t("push.notificationsAreNotAvailableThis"));
  const store = storage();
  const kept = readRegistration(store, api.account);
  const registration = await put(
    api,
    kept?.registrationId ?? crypto.randomUUID(),
    { token: value, enabled: true },
  );
  api.controller.signal.throwIfAborted();
  const saved: PushRegistration = {
    account: api.account,
    ...registration,
    enabled: true,
    tokenDigest: await digest(value),
  };
  if (!writeRegistration(store, saved))
    throw new Error(t("push.thisBrowserCannotKeepIts"));
  await writeWorkerState(workerState(saved));
  return pushState(api.account);
}

async function turnOff(api: ImpoClient, kept: PushRegistration) {
  await put(api, kept.registrationId, { token: null, enabled: false });
  writeRegistration(storage(), {
    account: kept.account,
    registrationId: kept.registrationId,
    enabled: false,
  });
  await writeWorkerState(null);
}

export function disablePush(api: ImpoClient): Promise<PushSwitch> {
  return serialize(() => disableRegistration(api));
}

async function disableRegistration(api: ImpoClient): Promise<PushSwitch> {
  const kept = readRegistration(storage(), api.account);
  if (kept?.enabled) {
    await turnOff(api, kept);
    await closePushNotifications();
    await forgetToken();
  }
  return pushState(api.account);
}

export function syncPush(api: ImpoClient): Promise<void> {
  return serialize(() => syncRegistration(api));
}

async function syncRegistration(api: ImpoClient): Promise<void> {
  if (!pushSupported()) return;
  const store = storage();
  const kept = readRegistration(store, api.account);
  if (!kept?.enabled) return;
  const allowed = permission();
  const value = allowed === "granted" ? await token() : undefined;
  const step = pushSyncStep({
    registration: kept,
    permission: allowed,
    tokenDigest: value ? await digest(value) : undefined,
    language: interfaceLanguage(),
    now: Date.now(),
  });
  if (step.kind === "disable") return turnOff(api, kept);
  let registration = kept;
  if (step.kind === "register" && value) {
    const fresh = await put(api, kept.registrationId, {
      token: value,
      enabled: true,
    });
    api.controller.signal.throwIfAborted();
    registration = { ...kept, ...fresh, tokenDigest: step.tokenDigest };
    writeRegistration(store, registration);
  }
  api.controller.signal.throwIfAborted();
  await writeWorkerState(workerState(registration));
}

export function pendingPushRevocation(account: string): PushRevocation | undefined {
  if (typeof window === "undefined" || window.impoDesktop) return;
  const store = storage();
  const kept = readRegistration(store, account);
  const installation = kept && readInstallation(store);
  if (kept && installation) return { installationId: installation.id, registrationId: kept.registrationId };
}

export function clearLocalPush(account: string) {
  const store = storage();
  if (!readRegistration(store, account)) return;
  writeRegistration(store, undefined);
  void writeWorkerState(null);
  void closePushNotifications().catch(() => undefined);
}

export function revokePush(api: ImpoClient, work: PushRevocation): Promise<void> {
  return serialize(async () => {
    const store = storage();
    const installation = readInstallation(store);
    if (installation?.id !== work.installationId) return;
    const next = nextRevision(store, installation);
    if (!next) throw new Error(t("push.thisBrowserCannotKeepIts"));
    try {
      await api.mutate(`/notifications/installations/${next.id}`, {
        installationSecret: next.secret,
        revision: next.revision,
        registrationId: work.registrationId,
      }, "DELETE", AbortSignal.timeout(10000));
    } catch (error) {
      if (!(error instanceof ApiError && ([404, 409].includes(error.status) || error.code === "account_deleted"))) throw error;
    }
  });
}
