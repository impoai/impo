import { languageChoice, type InterfaceLanguage } from "./i18n/languages";
import type { KeptSpaces } from "./spaces";
import type { Gadget } from "./api/types";
import { spaceSettingsRoute } from "./wide-navigation";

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
  gadgets: readonly Pick<Gadget, "pairingId" | "conversation">[] = [],
  receivedInvite = false,
): string {
  const id = encodeURIComponent(target.targetId);
  switch (target.category) {
    case "chat":
      return "/";
    case "tasks":
    case "scheduledTasks": {
      const gadget = gadgets.find(({ conversation }) => conversation && same(conversation.taskId, target.targetId));
      return gadget ? `/gadgets/${encodeURIComponent(gadget.pairingId)}` : "/";
    }
    case "reminders":
      return `/triggers?reminder=${id}`;
    case "brief":
      return `/feed?post=${id}`;
    case "gadgets": {
      const gadget = gadgets.find(({ pairingId }) => same(pairingId, target.targetId));
      return gadget ? `/gadgets/${encodeURIComponent(gadget.pairingId)}` : "/gadgets";
    }
    case "family":
      return spaceSettingsRoute("family", receivedInvite ? { received: "1", invite: target.targetId } : undefined);
  }
}

export type AlertSpace =
  | { kind: "open"; space: string | undefined }
  | { kind: "wait" }
  | { kind: "drop" };

type AlertSpaceInput = {
  owner: string | undefined;
  gate: boolean | undefined;
  contexts: readonly { ownerId: string; kind: string }[] | undefined;
  keptFamilies?: KeptSpaces["families"];
  account?: string;
  familyOnly?: boolean;
};

export function alertSpace(
  ownerId: string,
  input: AlertSpaceInput,
): AlertSpace {
  if (input.owner && same(input.owner, ownerId))
    return { kind: "open", space: input.owner };
  if (input.gate === false)
    return input.owner ? { kind: "wait" } : { kind: "open", space: undefined };
  if (input.gate === true && input.contexts) {
    const listed = input.contexts.find((context) => same(context.ownerId, ownerId));
    if (!listed) return { kind: "drop" };
    return { kind: "open", space: listed.kind === "family" ? listed.ownerId : undefined };
  }
  const keptId = ownerId.toLowerCase();
  if (input.keptFamilies && Object.hasOwn(input.keptFamilies, keptId))
    return { kind: "open", space: keptId };
  return { kind: "wait" };
}

export type OpenAlertTarget = Pick<AlertTarget, "ownerId" | "category" | "targetId">;

export function consumeAlert(pending: OpenAlertTarget | undefined, input: AlertSpaceInput): {
  pending?: OpenAlertTarget;
  open?: { target: OpenAlertTarget; space: string | undefined; receivedInvite?: boolean };
} {
  if (!pending) return { pending };
  if (pending.category === "family" && input.account && same(pending.ownerId, input.account)) {
    return { pending: undefined, open: { target: pending, space: input.familyOnly ? input.owner : undefined, receivedInvite: true } };
  }
  const decision = alertSpace(pending.ownerId, input);
  if (decision.kind === "wait") return { pending };
  const open = decision.kind === "open" ? { target: pending, space: decision.space } : undefined;
  return { pending: undefined, open };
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
  language?: InterfaceLanguage;
  registeredAt?: number;
}

const registrationFreshMs = 7 * 86_400_000;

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
  const language = languageChoice(kept.language);
  return {
    account,
    ...(language !== "system" ? { language } : {}),
    registrationId: kept.registrationId,
    enabled: kept.enabled === true,
    ...(typeof kept.tokenDigest === "string"
      ? { tokenDigest: kept.tokenDigest }
      : {}),
    ...(Number.isFinite(kept.registeredAt)
      ? { registeredAt: kept.registeredAt }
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
  language?: InterfaceLanguage;
  now: number;
}): PushSyncStep {
  const { registration, permission, tokenDigest } = input;
  if (!registration?.enabled) return { kind: "none" };
  if (permission !== "granted") return { kind: "disable" };
  const age = input.now - (registration.registeredAt ?? 0);
  if (!tokenDigest || (tokenDigest === registration.tokenDigest && input.language === registration.language &&
      age >= 0 && age < registrationFreshMs))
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
