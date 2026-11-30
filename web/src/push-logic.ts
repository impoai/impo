export const alertCategories = [
  "chat",
  "scheduledTasks",
  "tasks",
  "reminders",
  "brief",
  "gadgets",
  "family",
] as const;
export type AlertCategory = (typeof alertCategories)[number];

export interface AlertTarget {
  ownerId: string;
  category: AlertCategory;
  targetId: string;
  sessionId?: string;
  registrationId?: string;
}

const identifier = (value: unknown): value is string =>
  typeof value === "string" && /^[0-9A-Za-z_-]{1,128}$/.test(value);
const uuid = (value: unknown): value is string =>
  typeof value === "string" &&
  /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(
    value,
  );
const same = (a: string, b: string) => a.toLowerCase() === b.toLowerCase();

export function parseAlertTarget(value: unknown): AlertTarget | undefined {
  if (!value || typeof value !== "object") return undefined;
  const v = value as Record<string, unknown>;
  const category = alertCategories.find((name) => name === v.category);
  if (!category || !identifier(v.ownerId) || !identifier(v.targetId))
    return undefined;
  return {
    ownerId: v.ownerId,
    category,
    targetId: v.targetId,
    ...(identifier(v.sessionId) ? { sessionId: v.sessionId } : {}),
    ...(uuid(v.registrationId) ? { registrationId: v.registrationId } : {}),
  };
}

export function alertPath(
  target: Pick<AlertTarget, "category" | "targetId">,
  gadgetPairings: readonly string[] = [],
): string {
  switch (target.category) {
    case "chat":
      return "/";
    case "tasks":
    case "scheduledTasks":
      return `/tasks/${encodeURIComponent(target.targetId)}`;
    case "reminders":
      return "/triggers";
    case "brief":
      return "/feed";
    case "gadgets": {
      const pairing = gadgetPairings.find((id) => same(id, target.targetId));
      return pairing ? `/gadgets/${encodeURIComponent(pairing)}` : "/gadgets";
    }
    case "family":
      return "/settings#family";
  }
}

export function alertSpace(
  ownerId: string,
  families: Iterable<string>,
): string | undefined {
  for (const family of families) if (same(family, ownerId)) return family;
  return undefined;
}

export const PUSH_LAUNCH_PARAMETER = "push";

export function launchTarget(search: string): AlertTarget | undefined {
  const raw = new URLSearchParams(search).get(PUSH_LAUNCH_PARAMETER);
  if (!raw || raw.length > 2048) return undefined;
  try {
    return parseAlertTarget(JSON.parse(raw));
  } catch {
    return undefined;
  }
}

export function withoutLaunchTarget(search: string): string {
  const query = new URLSearchParams(search);
  query.delete(PUSH_LAUNCH_PARAMETER);
  const rest = query.toString();
  return rest ? `?${rest}` : "";
}

export type WorkerMessage =
  | { kind: "open"; target: AlertTarget }
  | { kind: "alert"; appBadge?: number };

const badge = (value: unknown) => {
  const count =
    typeof value === "number"
      ? value
      : typeof value === "string" && /^\d{1,6}$/.test(value)
        ? Number(value)
        : undefined;
  return count !== undefined && Number.isSafeInteger(count) && count >= 0
    ? count
    : undefined;
};

export function parseWorkerMessage(value: unknown): WorkerMessage | undefined {
  if (!value || typeof value !== "object") return undefined;
  const v = value as Record<string, unknown>;
  if (v.type === "impo:open-notification") {
    const target = parseAlertTarget(v.target);
    return target ? { kind: "open", target } : undefined;
  }
  if (v.type !== "impo:push") return undefined;
  const appBadge = badge(v.appBadge);
  return appBadge === undefined ? { kind: "alert" } : { kind: "alert", appBadge };
}

export const SESSION_LIST_LIMIT = 200;

export function readNotifications<T extends { data?: unknown }>(
  shown: readonly T[],
  unread: readonly { sessionId: string }[],
): T[] {
  if (unread.length >= SESSION_LIST_LIMIT) return [];
  const listed = new Set(unread.map((row) => row.sessionId.toLowerCase()));
  return shown.filter((notification) => {
    const sessionId = parseAlertTarget(notification.data)?.sessionId;
    return !!sessionId && !listed.has(sessionId.toLowerCase());
  });
}

export interface PushInstallation {
  id: string;
  secret: string;
  revision: number;
}

export interface PushRegistration {
  account: string;
  registrationId: string;
  enabled: boolean;
  tokenDigest?: string;
}

export type PushStorage = Pick<Storage, "getItem" | "setItem" | "removeItem">;

const installationKey = "impo:push:installation";
const registrationKey = "impo:push:registration";

function stored(storage: PushStorage | undefined, key: string): unknown {
  try {
    const raw = storage?.getItem(key);
    return raw ? JSON.parse(raw) : undefined;
  } catch {
    return undefined;
  }
}

function store(storage: PushStorage | undefined, key: string, value: unknown) {
  try {
    if (value === undefined) storage?.removeItem(key);
    else storage?.setItem(key, JSON.stringify(value));
    return true;
  } catch {
    return false;
  }
}

export function readInstallation(
  storage: PushStorage | undefined,
  random: () => string = () => crypto.randomUUID(),
): PushInstallation | undefined {
  const kept = stored(storage, installationKey) as
    | Partial<PushInstallation>
    | undefined;
  if (
    kept &&
    uuid(kept.id) &&
    uuid(kept.secret) &&
    Number.isSafeInteger(kept.revision) &&
    (kept.revision as number) >= 0
  )
    return { id: kept.id, secret: kept.secret, revision: kept.revision as number };
  const created = { id: random(), secret: random(), revision: 0 };
  return store(storage, installationKey, created) ? created : undefined;
}

export function nextRevision(
  storage: PushStorage | undefined,
  installation: PushInstallation,
): PushInstallation | undefined {
  const next = { ...installation, revision: installation.revision + 1 };
  return store(storage, installationKey, next) ? next : undefined;
}

export function readRegistration(
  storage: PushStorage | undefined,
  account: string,
): PushRegistration | undefined {
  const kept = stored(storage, registrationKey) as
    | Partial<PushRegistration>
    | undefined;
  if (!kept || kept.account !== account || !uuid(kept.registrationId))
    return undefined;
  return {
    account,
    registrationId: kept.registrationId,
    enabled: kept.enabled === true,
    ...(typeof kept.tokenDigest === "string"
      ? { tokenDigest: kept.tokenDigest }
      : {}),
  };
}

export function writeRegistration(
  storage: PushStorage | undefined,
  registration: PushRegistration | undefined,
) {
  return store(storage, registrationKey, registration);
}

export type PushSwitch = "unsupported" | "blocked" | "off" | "on";

export function pushSwitch(input: {
  supported: boolean;
  permission: NotificationPermission | undefined;
  enabled: boolean;
}): PushSwitch {
  if (!input.supported || !input.permission) return "unsupported";
  if (input.permission === "denied") return "blocked";
  return input.enabled && input.permission === "granted" ? "on" : "off";
}

export type PushSyncStep =
  | { kind: "none" }
  | { kind: "register"; tokenDigest: string }
  | { kind: "disable" };

export function pushSyncStep(input: {
  registration: PushRegistration | undefined;
  permission: NotificationPermission | undefined;
  tokenDigest: string | undefined;
}): PushSyncStep {
  const { registration, permission, tokenDigest } = input;
  if (!registration?.enabled) return { kind: "none" };
  if (permission !== "granted") return { kind: "disable" };
  if (!tokenDigest || tokenDigest === registration.tokenDigest)
    return { kind: "none" };
  return { kind: "register", tokenDigest };
}

export interface FirebaseWebConfig {
  apiKey: string;
  projectId: string;
  messagingSenderId: string;
  appId: string;
  vapidKey: string;
}

export function firebaseWebConfig(
  env: Record<string, unknown>,
): FirebaseWebConfig | undefined {
  const text = (name: string) => {
    const value = env[name];
    return typeof value === "string" && value.trim() ? value.trim() : undefined;
  };
  const apiKey = text("VITE_FIREBASE_API_KEY");
  const projectId = text("VITE_FIREBASE_PROJECT_ID");
  const messagingSenderId = text("VITE_FIREBASE_MESSAGING_SENDER_ID");
  const appId = text("VITE_FIREBASE_APP_ID");
  const vapidKey = text("VITE_FIREBASE_VAPID_KEY");
  if (!apiKey || !projectId || !messagingSenderId || !appId || !vapidKey)
    return undefined;
  return { apiKey, projectId, messagingSenderId, appId, vapidKey };
}

export interface WorkerState {
  registrationId: string;
}

export function workerState(
  registration: PushRegistration | undefined,
): WorkerState | null {
  return registration?.enabled
    ? { registrationId: registration.registrationId }
    : null;
}
